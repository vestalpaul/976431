package com.schwabquant.app.presentation.sentinel

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.security.BiometricAuthResult
import com.schwabquant.app.core.security.BiometricGate
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.core.security.DeepLinkIntentSanitizer
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.PortfolioDataSource
import com.schwabquant.app.domain.model.PreTradeRiskAssessment
import com.schwabquant.app.domain.model.ReplaceOrderOutcome
import com.schwabquant.app.domain.model.SchwabOrderStatuses
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.model.WalkUpState
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.EvaluatePreTradeRisksUseCase
import com.schwabquant.app.domain.usecase.MidPriceWalkUpController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode
import javax.inject.Inject

data class OrderTicketUiState(
    val isVisible: Boolean = false,
    val executionMode: ExecutionMode = ExecutionMode.SHADOW,
    val strategyCategory: OrderStrategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
    val underlyingSymbol: String = "GOOG",
    val orderType: OrderType = OrderType.LIMIT,
    val session: TradingSession = TradingSession.SEAMLESS,
    val duration: OrderDuration = OrderDuration.DAY,
    val limitPriceInput: String = "269.50",
    val stopPriceInput: String = "",
    val ocoTakeProfitInput: String = "",
    val ocoStopPriceInput: String = "",
    val legs: List<OrderLeg> = emptyList(),
    val quantityInput: String = "1",
    val quoteBid: Double? = null,
    val quoteMid: Double? = null,
    val quoteAsk: Double? = null,
    val estimatedBpr: Double? = null,
    val sourceLabel: String = "Manual Order",
    val simulateImmediateMidFill: Boolean = true,
    val walkUpEnabled: Boolean = false,
    val walkUpAutoStep: Boolean = true,
    val walkUpCeilingInput: String = "",
    val walkUpIntervalSeconds: Int = 60,
    val walkUpState: WalkUpState = WalkUpState(),
    val replacePriorOrderId: String? = null,
    val isEscalatedReprice: Boolean = false,
    val sentinelRuleId: Long? = null,
    val pendingRiskAssessment: PreTradeRiskAssessment? = null,
    val readyForBiometricSwipe: Boolean = false,
    val overriddenRiskCodes: List<String> = emptyList(),
    val swipeResetCounter: Int = 0,
    val isSubmitting: Boolean = false,
    val globalMessage: String? = null
)

@HiltViewModel
class OrderTicketViewModel @Inject constructor(
    private val stagedOrderHolder: StagedOrderHolder,
    private val preferences: AppPreferencesDataStore,
    private val portfolioRepository: PortfolioRepository,
    private val marketDataRepository: MarketDataRepository,
    private val evaluatePreTradeRisksUseCase: EvaluatePreTradeRisksUseCase,
    private val orderRepository: OrderRepository,
    private val biometricGate: BiometricGate,
    private val credentialVault: CredentialVault,
    private val walkUpController: MidPriceWalkUpController,
    private val sentinelRepository: SentinelRepository
) : ViewModel() {

    private val editState = MutableStateFlow(OrderTicketUiState())
    private var currentActiveDraftMeta: OrderDraft? = null
    private var quoteRefreshJob: Job? = null
    private var draftRevision: Long = 0L
    private var pendingReviewDraft: OrderDraft? = null
    private var pendingReviewRevision: Long = -1L
    private var pendingReviewExecutionMode: ExecutionMode? = null
    private var lastReviewedDraft: OrderDraft? = null
    private var lastReviewedRevision: Long = -1L
    private var lastReviewedExecutionMode: ExecutionMode? = null

    private fun invalidateReviewedDraft() {
        draftRevision++
        pendingReviewDraft = null
        pendingReviewRevision = -1L
        pendingReviewExecutionMode = null
        lastReviewedDraft = null
        lastReviewedRevision = -1L
        lastReviewedExecutionMode = null
    }

    val uiState: StateFlow<OrderTicketUiState> = combine(
        editState,
        preferences.executionMode,
        walkUpController.state
    ) { form, mode, walkUp ->
        form.copy(
            executionMode = mode,
            walkUpState = walkUp
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = OrderTicketUiState()
    )

    init {
        viewModelScope.launch {
            var previousMode: ExecutionMode? = null
            preferences.executionMode.collect { mode ->
                if (previousMode != null && previousMode != mode) {
                    quoteRefreshJob?.cancel()
                    quoteRefreshJob = null
                    walkUpController.cancelWalkUp(
                        cancelWorkingOrder = previousMode == ExecutionMode.SHADOW
                    )
                    invalidateReviewedDraft()
                    editState.update {
                        it.copy(
                            pendingRiskAssessment = null,
                            overriddenRiskCodes = emptyList(),
                            readyForBiometricSwipe = false,
                            isSubmitting = false,
                            swipeResetCounter = it.swipeResetCounter + 1
                        )
                    }
                }
                previousMode = mode
            }
        }
        viewModelScope.launch {
            stagedOrderHolder.activeOrderDraft.collect { draft ->
                if (draft != null) {
                    hydrateFromDraft(draft)
                } else if (!walkUpController.state.value.isActive) {
                    invalidateReviewedDraft()
                    editState.value = editState.value.copy(
                        isVisible = false,
                        replacePriorOrderId = null,
                        isEscalatedReprice = false,
                        sentinelRuleId = null,
                        pendingRiskAssessment = null,
                        readyForBiometricSwipe = false
                    )
                }
            }
        }
    }

    private fun hydrateFromDraft(draft: OrderDraft) {
        quoteRefreshJob?.cancel()
        quoteRefreshJob = null
        invalidateReviewedDraft()
        currentActiveDraftMeta = draft
        val baseQty = draft.legs.minOfOrNull { it.quantity }?.coerceAtLeast(1) ?: 1
        val limitStr = draft.limitPrice?.setScale(2, RoundingMode.HALF_UP)?.toPlainString().orEmpty()
        val stopStr = draft.stopPrice?.setScale(2, RoundingMode.HALF_UP)?.toPlainString().orEmpty()
        val refPx = draft.limitPrice?.toDouble()
            ?: draft.estimatedMid
            ?: draft.legs.firstOrNull()?.estimatedUnitPrice?.toDouble()
        val ocoTpStr = draft.ocoTakeProfitPrice?.setScale(2, RoundingMode.HALF_UP)?.toPlainString()
            ?: refPx?.takeIf { it > 0.0 }?.let {
                BigDecimal.valueOf(it * 1.05).setScale(2, RoundingMode.HALF_UP).toPlainString()
            }.orEmpty()
        val ocoSlStr = draft.ocoStopPrice?.setScale(2, RoundingMode.HALF_UP)?.toPlainString()
            ?: refPx?.takeIf { it > 0.0 }?.let {
                BigDecimal.valueOf((it * 0.95).coerceAtLeast(0.01)).setScale(2, RoundingMode.HALF_UP).toPlainString()
            }.orEmpty()
        val defaultCeiling = draft.limitPrice?.let { px ->
            val isCredit = draft.orderType == OrderType.NET_CREDIT ||
                (draft.legs.size == 1 && draft.legs.first().side.name.startsWith("SELL"))
            val offset = BigDecimal("0.20")
            val c = if (isCredit) (px - offset).max(BigDecimal("0.05")) else px + offset
            c.setScale(2, RoundingMode.HALF_UP).toPlainString()
        }.orEmpty()
        val cleanPriorReplaceId = draft.replacePriorOrderId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanDuration = if (draft.orderType == OrderType.MARKET || draft.session != TradingSession.NORMAL) {
            OrderDuration.DAY
        } else {
            draft.duration
        }

        editState.value = editState.value.copy(
            isVisible = true,
            strategyCategory = draft.strategyCategory,
            underlyingSymbol = draft.underlyingSymbol.trim().uppercase(),
            orderType = draft.orderType,
            session = draft.session,
            duration = cleanDuration,
            limitPriceInput = limitStr,
            stopPriceInput = stopStr,
            ocoTakeProfitInput = ocoTpStr,
            ocoStopPriceInput = ocoSlStr,
            legs = draft.legs,
            quantityInput = baseQty.toString(),
            quoteBid = draft.estimatedBid,
            quoteMid = draft.estimatedMid,
            quoteAsk = draft.estimatedAsk,
            estimatedBpr = draft.estimatedBpr,
            sourceLabel = draft.sourceLabel,
            simulateImmediateMidFill = draft.simulateImmediateMidFill,
            walkUpEnabled = false,
            walkUpCeilingInput = defaultCeiling,
            replacePriorOrderId = cleanPriorReplaceId,
            isEscalatedReprice = draft.isEscalatedReprice,
            sentinelRuleId = draft.sentinelRuleId,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false,
            overriddenRiskCodes = emptyList(),
            isSubmitting = false
        )

        refreshQuoteContext(draft.underlyingSymbol, draft.legs)
    }

    private fun refreshQuoteContext(underlying: String, legs: List<OrderLeg>) {
        quoteRefreshJob?.cancel()
        quoteRefreshJob = null
        if (!credentialVault.getAccessToken().isNullOrBlank()) {
            val startRevision = draftRevision
            val startSymbol = underlying.trim().uppercase()
            val startLegKeys = legs.map { Triple(it.symbol, it.category, it.side) }
            quoteRefreshJob = viewModelScope.launch {
                val symbols = (listOf(startSymbol) + legs.map { it.symbol }).distinct()
                marketDataRepository.getQuotes(symbols, forceRefresh = false).onSuccess { map ->
                    val snap = editState.value
                    val currentLegKeys = snap.legs.map { Triple(it.symbol, it.category, it.side) }
                    if (draftRevision != startRevision ||
                        snap.underlyingSymbol.trim().uppercase() != startSymbol ||
                        currentLegKeys != startLegKeys
                    ) {
                        return@onSuccess
                    }
                    if (snap.legs.size == 1) {
                        val q = map[snap.legs.first().symbol]?.quote ?: map[startSymbol]?.quote
                        val bid = q?.bidPrice?.takeIf { it > 0.0 }
                        val ask = q?.askPrice?.takeIf { it > 0.0 }
                        val mid = q?.mark?.takeIf { it > 0.0 }
                            ?: if (bid != null && ask != null) (bid + ask) * 0.5 else q?.lastPrice
                        if (bid != null || mid != null || ask != null) {
                            val midChanged = mid != null && mid != snap.quoteMid
                            if (midChanged) {
                                invalidateReviewedDraft()
                            }
                            editState.update { current ->
                                current.copy(
                                    quoteBid = bid ?: current.quoteBid,
                                    quoteMid = mid ?: current.quoteMid,
                                    quoteAsk = ask ?: current.quoteAsk,
                                    pendingRiskAssessment = if (midChanged) null else current.pendingRiskAssessment,
                                    overriddenRiskCodes = if (midChanged) emptyList() else current.overriddenRiskCodes,
                                    readyForBiometricSwipe = if (midChanged) false else current.readyForBiometricSwipe
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    fun selectStrategyCategory(category: OrderStrategyCategory) {
        val current = editState.value
        val cleanSym = current.underlyingSymbol.trim().uppercase().ifEmpty { "GOOG" }
        val updatedOrderType = when (category) {
            OrderStrategyCategory.DIAGONAL,
            OrderStrategyCategory.CALENDAR ->
                if (current.orderType == OrderType.NET_CREDIT || current.orderType == OrderType.NET_DEBIT) {
                    current.orderType
                } else {
                    OrderType.NET_DEBIT
                }
            OrderStrategyCategory.VERTICAL,
            OrderStrategyCategory.IRON_CONDOR ->
                if (current.orderType == OrderType.NET_CREDIT || current.orderType == OrderType.NET_DEBIT) {
                    current.orderType
                } else {
                    OrderType.NET_CREDIT
                }
            OrderStrategyCategory.SINGLE_EQUITY,
            OrderStrategyCategory.SINGLE_OPTION,
            OrderStrategyCategory.OCO_BRACKET -> OrderType.LIMIT
        }
        val parsedLimitForLeg = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(current.limitPriceInput)
        val updatedSession = if (category == OrderStrategyCategory.SINGLE_EQUITY) {
            current.session
        } else {
            TradingSession.NORMAL
        }
        val updatedDuration = when {
            category == OrderStrategyCategory.OCO_BRACKET -> OrderDuration.GOOD_TILL_CANCEL
            category == OrderStrategyCategory.SINGLE_OPTION ||
                category == OrderStrategyCategory.DIAGONAL ||
                category == OrderStrategyCategory.VERTICAL ||
                category == OrderStrategyCategory.CALENDAR ||
                category == OrderStrategyCategory.IRON_CONDOR -> OrderDuration.DAY
            current.strategyCategory == OrderStrategyCategory.OCO_BRACKET -> OrderDuration.DAY
            updatedSession != TradingSession.NORMAL -> OrderDuration.DAY
            updatedOrderType == OrderType.MARKET -> OrderDuration.DAY
            else -> current.duration
        }
        val qty = current.quantityInput.toIntOrNull()?.coerceAtLeast(1) ?: 1

        // H-2 + Guard 5 + H-6: Bidirectional conversion between EQUITY (incl. BUY_TO_COVER) and OPTION legs
        val updatedLegs = when (category) {
            OrderStrategyCategory.SINGLE_EQUITY,
            OrderStrategyCategory.OCO_BRACKET -> {
                val priorSide = current.legs.firstOrNull()?.side
                val equitySide = when {
                    category == OrderStrategyCategory.OCO_BRACKET -> OrderSide.SELL
                    priorSide == OrderSide.BUY_TO_COVER -> OrderSide.BUY_TO_COVER
                    priorSide == OrderSide.SELL ||
                        priorSide == OrderSide.SELL_TO_OPEN ||
                        priorSide == OrderSide.SELL_TO_CLOSE -> OrderSide.SELL
                    else -> OrderSide.BUY
                }
                listOf(
                    OrderLeg(
                        symbol = cleanSym,
                        category = AssetCategory.EQUITY,
                        side = equitySide,
                        quantity = qty,
                        underlyingSymbol = cleanSym,
                        estimatedUnitPrice = parsedLimitForLeg
                    )
                )
            }

            OrderStrategyCategory.SINGLE_OPTION -> {
                val first = current.legs.firstOrNull()
                if (first != null && first.category == AssetCategory.OPTION) {
                    val optSide = if (first.side in OPTION_SIDES) first.side else OrderSide.BUY_TO_OPEN
                    listOf(first.copy(category = AssetCategory.OPTION, side = optSide, quantity = qty))
                } else {
                    val mappedOptSide = when (first?.side) {
                        OrderSide.SELL, OrderSide.SELL_TO_OPEN, OrderSide.SELL_TO_CLOSE -> OrderSide.SELL_TO_OPEN
                        else -> OrderSide.BUY_TO_OPEN
                    }
                    listOf(
                        OrderLeg(
                            symbol = "",
                            category = AssetCategory.OPTION,
                            side = mappedOptSide,
                            quantity = qty,
                            underlyingSymbol = cleanSym,
                            estimatedUnitPrice = parsedLimitForLeg
                        )
                    )
                }
            }

            else -> current.legs.ifEmpty {
                listOf(
                    OrderLeg(
                        symbol = cleanSym,
                        category = AssetCategory.OPTION,
                        side = OrderSide.BUY_TO_OPEN,
                        quantity = qty,
                        underlyingSymbol = cleanSym
                    )
                )
            }
        }

        val domainChanged = isOptionCategory(current.strategyCategory) != isOptionCategory(category)
        val nextBid = if (domainChanged) null else current.quoteBid
        val nextMid = if (domainChanged) null else current.quoteMid
        val nextAsk = if (domainChanged) null else current.quoteAsk
        val nextBpr = if (domainChanged) null else current.estimatedBpr

        val refPx = nextMid
            ?: parsedLimitForLeg?.toDouble()
            ?: nextBid
            ?: nextAsk
        val derivedOcoTp = if (category == OrderStrategyCategory.OCO_BRACKET && current.ocoTakeProfitInput.isBlank() && refPx != null && refPx > 0.0) {
            BigDecimal.valueOf(refPx * 1.05).setScale(2, RoundingMode.HALF_UP).toPlainString()
        } else {
            current.ocoTakeProfitInput
        }
        val derivedOcoSl = if (category == OrderStrategyCategory.OCO_BRACKET && current.ocoStopPriceInput.isBlank() && refPx != null && refPx > 0.0) {
            BigDecimal.valueOf((refPx * 0.95).coerceAtLeast(0.01)).setScale(2, RoundingMode.HALF_UP).toPlainString()
        } else {
            current.ocoStopPriceInput
        }
        val nextLimitInput = if (category == OrderStrategyCategory.OCO_BRACKET) "" else current.limitPriceInput
        val nextOcoTp = if (category == OrderStrategyCategory.OCO_BRACKET) derivedOcoTp else ""
        val nextOcoSl = if (category == OrderStrategyCategory.OCO_BRACKET) derivedOcoSl else ""
        val walkUpAllowed = isWalkUpAllowed(category, updatedOrderType, null, false)
        invalidateReviewedDraft()

        editState.value = current.copy(
            strategyCategory = category,
            orderType = updatedOrderType,
            session = updatedSession,
            duration = updatedDuration,
            limitPriceInput = nextLimitInput,
            stopPriceInput = "",
            ocoTakeProfitInput = nextOcoTp,
            ocoStopPriceInput = nextOcoSl,
            legs = updatedLegs,
            quoteBid = nextBid,
            quoteMid = nextMid,
            quoteAsk = nextAsk,
            estimatedBpr = nextBpr,
            walkUpEnabled = if (walkUpAllowed) current.walkUpEnabled else false,
            replacePriorOrderId = null,
            isEscalatedReprice = false,
            sentinelRuleId = null,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
        if (domainChanged) {
            refreshQuoteContext(cleanSym, updatedLegs)
        }
    }

    private fun isOptionCategory(category: OrderStrategyCategory): Boolean =
        category != OrderStrategyCategory.SINGLE_EQUITY && category != OrderStrategyCategory.OCO_BRACKET

    fun updateUnderlyingSymbol(sym: String) {
        val clean = sym.trim().uppercase()
        val s = editState.value
        val updatedLegs = if (s.legs.size == 1 && s.legs.first().category == AssetCategory.EQUITY) {
            listOf(s.legs.first().copy(symbol = clean, underlyingSymbol = clean))
        } else {
            s.legs
        }
        val walkUpAllowed = isWalkUpAllowed(s.strategyCategory, s.orderType, null, false)
        invalidateReviewedDraft()
        editState.value = s.copy(
            underlyingSymbol = clean,
            ocoTakeProfitInput = "",
            ocoStopPriceInput = "",
            legs = updatedLegs,
            quoteBid = null,
            quoteMid = null,
            quoteAsk = null,
            estimatedBpr = null,
            walkUpEnabled = if (walkUpAllowed) s.walkUpEnabled else false,
            replacePriorOrderId = null,
            isEscalatedReprice = false,
            sentinelRuleId = null,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun selectSingleLegSide(side: OrderSide) {
        val s = editState.value
        val updatedLegs = if (s.legs.isNotEmpty()) {
            listOf(s.legs.first().copy(side = side)) + s.legs.drop(1)
        } else {
            s.legs
        }
        val walkUpAllowed = isWalkUpAllowed(s.strategyCategory, s.orderType, null, false)
        invalidateReviewedDraft()
        editState.value = s.copy(
            legs = updatedLegs,
            walkUpEnabled = if (walkUpAllowed) s.walkUpEnabled else false,
            replacePriorOrderId = null,
            isEscalatedReprice = false,
            sentinelRuleId = null,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateSingleOptionOccSymbol(occ: String) {
        val s = editState.value
        val cleanSym = s.underlyingSymbol.trim().uppercase().ifEmpty { "GOOG" }
        val qty = s.quantityInput.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val existing = s.legs.firstOrNull()
        val validSide = existing?.side?.takeIf { it in OPTION_SIDES } ?: OrderSide.BUY_TO_OPEN
        val updatedFirst = existing?.copy(
            symbol = occ.uppercase(),
            category = AssetCategory.OPTION,
            side = validSide,
            underlyingSymbol = cleanSym
        ) ?: OrderLeg(
            symbol = occ.uppercase(),
            category = AssetCategory.OPTION,
            side = validSide,
            quantity = qty,
            underlyingSymbol = cleanSym
        )
        val walkUpAllowed = isWalkUpAllowed(s.strategyCategory, s.orderType, null, false)
        invalidateReviewedDraft()
        editState.value = s.copy(
            legs = listOf(updatedFirst) + s.legs.drop(1),
            walkUpEnabled = if (walkUpAllowed) s.walkUpEnabled else false,
            replacePriorOrderId = null,
            isEscalatedReprice = false,
            sentinelRuleId = null,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateOrderType(orderType: OrderType) {
        val s = editState.value
        val validSession = if (orderType != OrderType.LIMIT) TradingSession.NORMAL else s.session
        val validDuration = if (orderType == OrderType.MARKET || validSession != TradingSession.NORMAL) {
            OrderDuration.DAY
        } else {
            s.duration
        }
        val nextLimitInput = when (orderType) {
            OrderType.MARKET,
            OrderType.STOP -> ""
            OrderType.LIMIT,
            OrderType.NET_DEBIT,
            OrderType.NET_CREDIT,
            OrderType.STOP_LIMIT -> s.limitPriceInput
        }
        val nextStopInput = when (orderType) {
            OrderType.STOP,
            OrderType.STOP_LIMIT -> s.stopPriceInput
            else -> ""
        }
        val walkUpAllowed = isWalkUpAllowed(s.strategyCategory, orderType, s.replacePriorOrderId, s.isEscalatedReprice)
        invalidateReviewedDraft()
        editState.value = s.copy(
            orderType = orderType,
            session = validSession,
            duration = validDuration,
            limitPriceInput = nextLimitInput,
            stopPriceInput = nextStopInput,
            ocoTakeProfitInput = "",
            ocoStopPriceInput = "",
            walkUpEnabled = if (walkUpAllowed) s.walkUpEnabled else false,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateSession(session: TradingSession) {
        val s = editState.value
        // Schwab Section 4A: Extended-hours (AM/PM/SEAMLESS) must enforce LIMIT + DAY
        val effectiveType = if (session != TradingSession.NORMAL) OrderType.LIMIT else s.orderType
        val effectiveDuration = if (session != TradingSession.NORMAL || effectiveType == OrderType.MARKET) {
            OrderDuration.DAY
        } else {
            s.duration
        }
        invalidateReviewedDraft()
        editState.value = s.copy(
            session = session,
            orderType = effectiveType,
            duration = effectiveDuration,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateDuration(duration: OrderDuration) {
        val s = editState.value
        val effectiveDuration = if (s.session != TradingSession.NORMAL || s.orderType == OrderType.MARKET) {
            OrderDuration.DAY
        } else {
            duration
        }
        invalidateReviewedDraft()
        editState.value = s.copy(
            duration = effectiveDuration,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateQuantity(qty: String) {
        val clean = qty.filter { it.isDigit() }
        val intQty = clean.toIntOrNull()?.coerceAtLeast(1) ?: 1
        invalidateReviewedDraft()
        editState.value = editState.value.copy(
            quantityInput = clean,
            legs = editState.value.legs.map { it.copy(quantity = intQty) },
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateLimitPrice(px: String) {
        invalidateReviewedDraft()
        editState.value = editState.value.copy(
            limitPriceInput = px,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateStopPrice(px: String) {
        invalidateReviewedDraft()
        editState.value = editState.value.copy(
            stopPriceInput = px,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateOcoTakeProfit(px: String) {
        invalidateReviewedDraft()
        editState.value = editState.value.copy(
            ocoTakeProfitInput = px,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateOcoStopPrice(px: String) {
        invalidateReviewedDraft()
        editState.value = editState.value.copy(
            ocoStopPriceInput = px,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun setImmediateMidFill(enabled: Boolean) {
        invalidateReviewedDraft()
        editState.value = editState.value.copy(
            simulateImmediateMidFill = enabled,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun setWalkUpEnabled(enabled: Boolean) {
        val s = editState.value
        val walkUpAllowed = isWalkUpAllowed(s.strategyCategory, s.orderType, s.replacePriorOrderId, s.isEscalatedReprice)
        val effectiveEnabled = enabled && walkUpAllowed
        invalidateReviewedDraft()
        editState.value = s.copy(
            walkUpEnabled = effectiveEnabled,
            simulateImmediateMidFill = if (effectiveEnabled) false else s.simulateImmediateMidFill,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun setWalkUpAutoStep(auto: Boolean) {
        invalidateReviewedDraft()
        editState.value = editState.value.copy(
            walkUpAutoStep = auto,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun updateWalkUpCeiling(px: String) {
        invalidateReviewedDraft()
        editState.value = editState.value.copy(
            walkUpCeilingInput = px,
            pendingRiskAssessment = null,
            readyForBiometricSwipe = false
        )
    }

    fun reviewAndSubmit() {
        val currentForm = editState.value
        val validationError = validateOrderPrices(currentForm)
        if (validationError != null) {
            editState.value = currentForm.copy(
                pendingRiskAssessment = null,
                readyForBiometricSwipe = false,
                globalMessage = validationError
            )
            return
        }

        val revisionAtStart = draftRevision
        val draft = buildCurrentDraft()
        viewModelScope.launch {
            val isLiveAtStart = preferences.isLiveMode.first()
            val modeAtStart = if (isLiveAtStart) ExecutionMode.LIVE else ExecutionMode.SHADOW
            val source = if (isLiveAtStart) {
                PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
            } else {
                PortfolioDataSource.SHADOW_PAPER_LEDGER
            }
            var snapshot = portfolioRepository.observePortfolioSnapshot(source).first()
            // M-4 Safeguard: Auto-fetch live portfolio telemetry before claiming 0 risk warnings
            if (isLiveAtStart && snapshot == null) {
                snapshot = portfolioRepository.refreshLivePortfolio().getOrNull()
            }
            val assessment = evaluatePreTradeRisksUseCase(
                draft = draft,
                snapshot = snapshot,
                requirePortfolioTelemetry = isLiveAtStart
            )
            val currentModeNow = if (preferences.isLiveMode.first()) ExecutionMode.LIVE else ExecutionMode.SHADOW
            // MEDIUM-2 Safeguard: Discard stale risk assessment if any form field or execution mode mutated in flight
            if (draftRevision != revisionAtStart || currentModeNow != modeAtStart) {
                invalidateReviewedDraft()
                editState.update {
                    it.copy(
                        pendingRiskAssessment = null,
                        overriddenRiskCodes = emptyList(),
                        readyForBiometricSwipe = false
                    )
                }
                return@launch
            }
            if (assessment.hasWarnings) {
                lastReviewedDraft = null
                lastReviewedRevision = -1L
                lastReviewedExecutionMode = null
                pendingReviewDraft = draft
                pendingReviewRevision = revisionAtStart
                pendingReviewExecutionMode = modeAtStart
                editState.update {
                    it.copy(
                        pendingRiskAssessment = assessment,
                        overriddenRiskCodes = emptyList(),
                        readyForBiometricSwipe = false
                    )
                }
            } else {
                pendingReviewDraft = null
                pendingReviewRevision = -1L
                pendingReviewExecutionMode = null
                lastReviewedDraft = draft
                lastReviewedRevision = revisionAtStart
                lastReviewedExecutionMode = modeAtStart
                editState.update {
                    it.copy(
                        pendingRiskAssessment = null,
                        overriddenRiskCodes = emptyList(),
                        readyForBiometricSwipe = true
                    )
                }
            }
        }
    }

    fun dismissRiskDialog() {
        pendingReviewDraft = null
        pendingReviewRevision = -1L
        pendingReviewExecutionMode = null
        lastReviewedDraft = null
        lastReviewedRevision = -1L
        lastReviewedExecutionMode = null
        editState.update {
            it.copy(
                pendingRiskAssessment = null,
                overriddenRiskCodes = emptyList(),
                readyForBiometricSwipe = false
            )
        }
    }

    fun acknowledgeRisksAndContinue() {
        val currentForm = editState.value
        val pendingAssessment = currentForm.pendingRiskAssessment
        val pendingDraft = pendingReviewDraft
        val pendingMode = pendingReviewExecutionMode
        val pendingRevision = pendingReviewRevision
        if (pendingAssessment == null ||
            pendingDraft == null ||
            pendingMode == null ||
            draftRevision != pendingRevision
        ) {
            pendingReviewDraft = null
            pendingReviewRevision = -1L
            pendingReviewExecutionMode = null
            lastReviewedDraft = null
            lastReviewedRevision = -1L
            lastReviewedExecutionMode = null
            editState.update {
                it.copy(
                    pendingRiskAssessment = null,
                    overriddenRiskCodes = emptyList(),
                    readyForBiometricSwipe = false,
                    globalMessage = "Order ticket changed after review; tap Review & Submit again."
                )
            }
            return
        }
        lastReviewedDraft = pendingDraft
        lastReviewedRevision = pendingRevision
        lastReviewedExecutionMode = pendingMode
        pendingReviewDraft = null
        pendingReviewRevision = -1L
        pendingReviewExecutionMode = null
        val codes = pendingAssessment.overriddenCodes
        editState.update {
            it.copy(
                pendingRiskAssessment = null,
                overriddenRiskCodes = codes,
                readyForBiometricSwipe = true
            )
        }
    }

    fun onBiometricSwipeCompleted(activity: FragmentActivity?) {
        val current = editState.value
        if (current.isSubmitting) return

        val expectedRevision = lastReviewedRevision
        val reviewedDraft = lastReviewedDraft
        val reviewedMode = lastReviewedExecutionMode
        if (!current.readyForBiometricSwipe ||
            current.pendingRiskAssessment != null ||
            reviewedDraft == null ||
            reviewedMode == null ||
            draftRevision != expectedRevision
        ) {
            editState.update {
                it.copy(
                    pendingRiskAssessment = null,
                    overriddenRiskCodes = emptyList(),
                    readyForBiometricSwipe = false,
                    swipeResetCounter = it.swipeResetCounter + 1,
                    globalMessage = "Order ticket modified or risks unacknowledged; tap Review & Submit again."
                )
            }
            return
        }

        // Set isSubmitting synchronously BEFORE launching coroutine to prevent rapid double-swipe races
        editState.value = current.copy(isSubmitting = true)

        viewModelScope.launch {
            val isLiveBeforeAuth = preferences.isLiveMode.first()
            val modeBeforeAuth = if (isLiveBeforeAuth) ExecutionMode.LIVE else ExecutionMode.SHADOW
            if (modeBeforeAuth != reviewedMode || draftRevision != expectedRevision) {
                invalidateReviewedDraft()
                editState.value = editState.value.copy(
                    isSubmitting = false,
                    pendingRiskAssessment = null,
                    overriddenRiskCodes = emptyList(),
                    readyForBiometricSwipe = false,
                    swipeResetCounter = editState.value.swipeResetCounter + 1,
                    globalMessage = "Execution mode or ticket changed after review; tap Review & Submit again."
                )
                return@launch
            }

            val authPassed = if (biometricGate.canAuthenticate()) {
                if (activity == null) {
                    editState.value = editState.value.copy(
                        isSubmitting = false,
                        swipeResetCounter = editState.value.swipeResetCounter + 1,
                        globalMessage = "Unable to resolve FragmentActivity for BiometricPrompt."
                    )
                    return@launch
                }
                val promptTitle = if (isLiveBeforeAuth) "Authorize LIVE Schwab Order" else "Authorize SHADOW Paper Order"
                val promptSubtitle = "${current.underlyingSymbol} ${current.strategyCategory.displayName}"
                when (val result = biometricGate.authenticate(activity, promptTitle, promptSubtitle)) {
                    is BiometricAuthResult.Succeeded -> true
                    is BiometricAuthResult.Cancelled -> {
                        editState.value = editState.value.copy(
                            isSubmitting = false,
                            swipeResetCounter = editState.value.swipeResetCounter + 1,
                            globalMessage = "Biometric confirmation canceled; swipe reset."
                        )
                        false
                    }
                    is BiometricAuthResult.Failed -> {
                        editState.value = editState.value.copy(
                            isSubmitting = false,
                            swipeResetCounter = editState.value.swipeResetCounter + 1,
                            globalMessage = "Biometric verification failed: ${result.message}"
                        )
                        false
                    }
                }
            } else if (isLiveBeforeAuth) {
                // Never bypass Biometric verification for Live orders
                editState.value = editState.value.copy(
                    isSubmitting = false,
                    swipeResetCounter = editState.value.swipeResetCounter + 1,
                    globalMessage = "Live Mode blocked: enroll device biometrics or screen lock in Android Settings."
                )
                false
            } else {
                // Shadow Mode only: explicit fallback when device/emulator has no enrolled biometrics
                true
            }

            if (!authPassed) return@launch

            val isLive = preferences.isLiveMode.first()
            val modeAfterAuth = if (isLive) ExecutionMode.LIVE else ExecutionMode.SHADOW
            if (draftRevision != expectedRevision || modeAfterAuth != reviewedMode) {
                invalidateReviewedDraft()
                editState.value = editState.value.copy(
                    isSubmitting = false,
                    pendingRiskAssessment = null,
                    overriddenRiskCodes = emptyList(),
                    readyForBiometricSwipe = false,
                    swipeResetCounter = editState.value.swipeResetCounter + 1,
                    globalMessage = "Order ticket or execution mode changed during biometric confirmation; review again."
                )
                return@launch
            }

            val draft = reviewedDraft
            val mode = reviewedMode
            // Guard 1: Never pass "SHADOW_PAPER" onto a Live ticket
            val accountHash = if (isLive) {
                credentialVault.getPrimaryAccountHash()
                    ?.trim()
                    ?.takeUnless { it.equals("SHADOW_PAPER", ignoreCase = true) }
                    .orEmpty()
            } else {
                "SHADOW_PAPER"
            }

            val ticket = runCatching {
                draft.toOrderTicket(accountHash = accountHash, executionMode = mode)
            }.getOrElse { err ->
                editState.value = editState.value.copy(
                    isSubmitting = false,
                    swipeResetCounter = editState.value.swipeResetCounter + 1,
                    globalMessage = err.message ?: "Invalid order parameters."
                )
                return@launch
            }

            // C-4 Safeguard: ALWAYS execute replaceOrder FIRST when replacePriorOrderId is set (never bypass to Walk-Up or bare submitOrder)
            val priorOrderId = ticket.replacePriorOrderId?.trim()?.takeIf { it.isNotEmpty() }
            if (priorOrderId != null) {
                orderRepository.replaceOrder(
                    accountHash = accountHash,
                    oldOrderId = priorOrderId,
                    replacementTicket = ticket,
                    risksAcknowledged = true,
                    overriddenRiskCodes = current.overriddenRiskCodes,
                    allowTerminalOrPartialReprice = current.isEscalatedReprice
                ).onSuccess { outcome ->
                    if (!isLive) {
                        portfolioRepository.refreshShadowPortfolio()
                    }
                    when (outcome) {
                        is ReplaceOrderOutcome.Replaced -> {
                            val ruleId = draft.sentinelRuleId
                            if (ruleId != null) {
                                val repOrderId = outcome.result.orderId.trim()
                                val isFilled = outcome.result.status.trim().equals("FILLED", ignoreCase = true)
                                withContext(NonCancellable) {
                                    if (isFilled) {
                                        sentinelRepository.updateRuleStatusWithNote(
                                            ruleId = ruleId,
                                            status = SentinelRuleStatus.TRIGGERED_FILLED,
                                            note = "Escalated exit FILLED ($repOrderId) via re-price of #$priorOrderId.",
                                            lastSubmittedOrderId = repOrderId.takeIf { it.isNotBlank() }
                                        )
                                    } else {
                                        val trackableId = repOrderId.takeIf {
                                            it.isNotBlank() && !outcome.result.status.equals("UNTRACKED", ignoreCase = true)
                                        }
                                        sentinelRepository.updateRuleStatusWithNote(
                                            ruleId = ruleId,
                                            status = SentinelRuleStatus.UNFILLED_ESCALATED,
                                            note = "Escalated exit re-priced: #$priorOrderId -> #${repOrderId.ifBlank { "UNTRACKED" }} (${outcome.result.status}).",
                                            lastSubmittedOrderId = trackableId
                                        )
                                    }
                                }
                            }
                            stagedOrderHolder.clear()
                            editState.value = editState.value.copy(
                                isVisible = false,
                                isSubmitting = false,
                                replacePriorOrderId = null,
                                isEscalatedReprice = false,
                                sentinelRuleId = null,
                                readyForBiometricSwipe = false,
                                swipeResetCounter = editState.value.swipeResetCounter + 1,
                                globalMessage = "Replaced #$priorOrderId -> ${outcome.result.orderId}: ${outcome.result.message}"
                            )
                        }
                        is ReplaceOrderOutcome.AbortedAlreadyFilled -> {
                            val ruleId = draft.sentinelRuleId
                            if (ruleId != null && outcome.remainingQuantity <= 0.0) {
                                withContext(NonCancellable) {
                                    sentinelRepository.updateRuleStatusWithNote(
                                        ruleId = ruleId,
                                        status = SentinelRuleStatus.TRIGGERED_FILLED,
                                        note = "Prior order #$priorOrderId already ${outcome.priorStatus} — rule marked TRIGGERED_FILLED.",
                                        lastSubmittedOrderId = priorOrderId
                                    )
                                }
                            }
                            stagedOrderHolder.clear()
                            editState.value = editState.value.copy(
                                isVisible = false,
                                isSubmitting = false,
                                replacePriorOrderId = null,
                                isEscalatedReprice = false,
                                sentinelRuleId = null,
                                readyForBiometricSwipe = false,
                                swipeResetCounter = editState.value.swipeResetCounter + 1,
                                globalMessage = "Re-price aborted (double-sell prevented): prior order #$priorOrderId reported ${outcome.priorStatus}."
                            )
                        }
                        is ReplaceOrderOutcome.AbortedNotCanceled -> {
                            editState.value = editState.value.copy(
                                isSubmitting = false,
                                swipeResetCounter = editState.value.swipeResetCounter + 1,
                                globalMessage = "Re-price aborted: prior order #$priorOrderId remained '${outcome.priorStatus}' after cancel."
                            )
                        }
                    }
                }.onFailure { err ->
                    editState.value = editState.value.copy(
                        isSubmitting = false,
                        swipeResetCounter = editState.value.swipeResetCounter + 1,
                        globalMessage = err.message ?: "Cancel-and-replace failed."
                    )
                }
                return@launch
            }

            // HIGH-1 Safeguard: Escalated re-price with missing replacePriorOrderId (UNTRACKED / PRE_SUBMIT_ABORT)
            // must query Schwab working orders fail-closed in LIVE mode before allowing bare submitOrder().
            if (draft.isEscalatedReprice && isLive) {
                val workingOrders = orderRepository.getWorkingOrders(forceRefresh = true).getOrElse { err ->
                    editState.value = editState.value.copy(
                        isSubmitting = false,
                        swipeResetCounter = editState.value.swipeResetCounter + 1,
                        globalMessage = "Escalated re-price blocked: unable to verify open working orders on Schwab (${err.message ?: "network error"}). Cancel any open working order first."
                    )
                    return@launch
                }
                val targetEquitySymbols = (ticket.legs + ticket.childOrders.flatMap { it.legs })
                    .filter { it.category == AssetCategory.EQUITY }
                    .map { SchwabSymbolNormalizer.toDisplaySymbol(it.symbol) }
                    .filter { it.isNotBlank() }
                    .toSet()
                val conflicting = if (targetEquitySymbols.isEmpty()) {
                    emptyList()
                } else {
                    workingOrders.filter { wo ->
                        val isEquityOrder = !wo.hasOptionLegs &&
                            wo.hasEquityLegs &&
                            (wo.assetType.equals(AssetCategory.EQUITY.name, ignoreCase = true) ||
                                wo.assetType.equals("OCO", ignoreCase = true)) &&
                            !(wo.symbol.length == 21 && (wo.symbol[12] == 'C' || wo.symbol[12] == 'P'))
                        val orderSymbols = wo.legSymbols.ifEmpty { setOf(wo.symbol) }
                        val symMatch = orderSymbols.any { sym ->
                            SchwabSymbolNormalizer.toDisplaySymbol(sym) in targetEquitySymbols
                        }
                        isEquityOrder && symMatch && wo.status.uppercase() in SchwabOrderStatuses.ACTIVE_WORKING_STATUSES
                    }
                }
                if (conflicting.isNotEmpty()) {
                    val conflictIds = conflicting.joinToString(", ") { it.orderId }
                    editState.value = editState.value.copy(
                        isSubmitting = false,
                        swipeResetCounter = editState.value.swipeResetCounter + 1,
                        globalMessage = "Escalated re-price blocked (double-sell prevented): active working equity order(s) $conflictIds open on ${targetEquitySymbols.joinToString(", ")}. Cancel the open working order first."
                    )
                    return@launch
                }
            }

            if (current.walkUpEnabled) {
                val validatedLimit = ticket.limitPrice?.setScale(2, RoundingMode.HALF_UP)
                    ?.takeIf { it > BigDecimal.ZERO }
                val ceiling = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(current.walkUpCeilingInput)
                    ?.setScale(2, RoundingMode.HALF_UP)
                if (validatedLimit == null || ceiling == null) {
                    editState.value = editState.value.copy(
                        isSubmitting = false,
                        readyForBiometricSwipe = false,
                        swipeResetCounter = editState.value.swipeResetCounter + 1,
                        globalMessage = "Walk-Up requires valid positive limit price and max ceiling."
                    )
                    return@launch
                }
                val isDebitWalkUp = MidPriceWalkUpController.isDebitOrder(ticket.orderType, ticket.legs)
                if (isDebitWalkUp && ceiling < validatedLimit) {
                    editState.value = editState.value.copy(
                        isSubmitting = false,
                        readyForBiometricSwipe = false,
                        swipeResetCounter = editState.value.swipeResetCounter + 1,
                        globalMessage = "Hard Max Walk-Up ceiling ($$ceiling) must be >= limit price ($$validatedLimit) for debit/buy orders."
                    )
                    return@launch
                }
                if (!isDebitWalkUp && ceiling > validatedLimit) {
                    editState.value = editState.value.copy(
                        isSubmitting = false,
                        readyForBiometricSwipe = false,
                        swipeResetCounter = editState.value.swipeResetCounter + 1,
                        globalMessage = "Hard Min Walk-Down floor ($$ceiling) must be <= limit price ($$validatedLimit) for credit/sell orders."
                    )
                    return@launch
                }
                walkUpController.startWalkUp(
                    scope = viewModelScope,
                    initialTicket = ticket,
                    hardMaxCeiling = ceiling,
                    intervalSeconds = current.walkUpIntervalSeconds,
                    autoStep = current.walkUpAutoStep,
                    overriddenRiskCodes = current.overriddenRiskCodes,
                    onTerminalEvent = { msg ->
                        viewModelScope.launch {
                            if (!isLive) portfolioRepository.refreshShadowPortfolio()
                            editState.update { it.copy(globalMessage = msg) }
                        }
                    }
                )
                invalidateReviewedDraft()
                editState.update {
                    it.copy(
                        isSubmitting = false,
                        pendingRiskAssessment = null,
                        overriddenRiskCodes = emptyList(),
                        readyForBiometricSwipe = false,
                        swipeResetCounter = it.swipeResetCounter + 1,
                        globalMessage = "Mid-Price Walk-Up armed ($${validatedLimit} -> ceiling $$ceiling)."
                    )
                }
                return@launch
            }

            orderRepository.submitOrder(
                ticket = ticket,
                risksAcknowledged = true,
                overriddenRiskCodes = current.overriddenRiskCodes,
                simulateImmediateMidFill = current.simulateImmediateMidFill
            ).onSuccess { result ->
                if (!isLive) {
                    portfolioRepository.refreshShadowPortfolio()
                }
                val ruleId = draft.sentinelRuleId
                if (ruleId != null && draft.isEscalatedReprice) {
                    val subOrderId = result.orderId.trim()
                    val isFilled = result.status.trim().equals("FILLED", ignoreCase = true)
                    withContext(NonCancellable) {
                        if (isFilled) {
                            sentinelRepository.updateRuleStatusWithNote(
                                ruleId = ruleId,
                                status = SentinelRuleStatus.TRIGGERED_FILLED,
                                note = "Escalated exit FILLED ($subOrderId).",
                                lastSubmittedOrderId = subOrderId.takeIf { it.isNotBlank() }
                            )
                        } else {
                            val trackableId = subOrderId.takeIf {
                                it.isNotBlank() && !result.status.equals("UNTRACKED", ignoreCase = true)
                            }
                            sentinelRepository.updateRuleStatusWithNote(
                                ruleId = ruleId,
                                status = SentinelRuleStatus.UNFILLED_ESCALATED,
                                note = "Escalated exit submitted (#${subOrderId.ifBlank { "UNTRACKED" }}, ${result.status}).",
                                lastSubmittedOrderId = trackableId
                            )
                        }
                    }
                }
                stagedOrderHolder.clear()
                editState.value = editState.value.copy(
                    isVisible = false,
                    isSubmitting = false,
                    replacePriorOrderId = null,
                    isEscalatedReprice = false,
                    sentinelRuleId = null,
                    readyForBiometricSwipe = false,
                    swipeResetCounter = editState.value.swipeResetCounter + 1,
                    globalMessage = "${result.executionMode.name} ${result.status}: ${result.message}"
                )
            }.onFailure { err ->
                editState.value = editState.value.copy(
                    isSubmitting = false,
                    swipeResetCounter = editState.value.swipeResetCounter + 1,
                    globalMessage = err.message ?: "Order submission failed."
                )
            }
        }
    }

    fun confirmManualWalkUpStep() {
        walkUpController.confirmNextManualStep()
    }

    fun cancelWalkUp() {
        walkUpController.cancelWalkUp()
    }

    fun dismissSheet() {
        quoteRefreshJob?.cancel()
        quoteRefreshJob = null
        walkUpController.cancelWalkUp()
        invalidateReviewedDraft()
        stagedOrderHolder.clear()
        editState.update {
            it.copy(
                isVisible = false,
                replacePriorOrderId = null,
                isEscalatedReprice = false,
                sentinelRuleId = null,
                pendingRiskAssessment = null,
                overriddenRiskCodes = emptyList(),
                readyForBiometricSwipe = false
            )
        }
    }

    private fun validateOrderPrices(form: OrderTicketUiState): String? {
        val qty = form.quantityInput.toIntOrNull()
        if (qty == null || qty <= 0) {
            return "Quantity must be a positive whole number."
        }
        if (form.strategyCategory == OrderStrategyCategory.OCO_BRACKET) {
            val tp = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(form.ocoTakeProfitInput)
            val sl = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(form.ocoStopPriceInput)
            if (tp == null) {
                return "Enter a valid positive OCO take-profit limit price."
            }
            if (sl == null) {
                return "Enter a valid positive OCO stop price."
            }
            val side = form.legs.firstOrNull()?.side ?: OrderSide.SELL
            val roundedTp = tp.setScale(2, RoundingMode.HALF_UP)
            val roundedSl = sl.setScale(2, RoundingMode.HALF_UP)
            if (side == OrderSide.SELL) {
                if (roundedTp <= roundedSl) {
                    return "OCO SELL take-profit limit ($roundedTp) must be strictly greater than stop price ($roundedSl)."
                }
            } else {
                if (roundedTp >= roundedSl) {
                    return "OCO ${side.name} take-profit limit ($roundedTp) must be strictly less than stop price ($roundedSl)."
                }
            }
            return null
        }
        val needsLimit = form.orderType in setOf(
            OrderType.LIMIT,
            OrderType.NET_DEBIT,
            OrderType.NET_CREDIT,
            OrderType.STOP_LIMIT
        )
        if (needsLimit) {
            val limit = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(form.limitPriceInput)
            if (limit == null) {
                return "Enter a valid positive limit price before reviewing risks."
            }
        }
        if (form.orderType == OrderType.STOP || form.orderType == OrderType.STOP_LIMIT) {
            val stop = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(form.stopPriceInput)
            if (stop == null) {
                return "Enter a valid positive stop price before reviewing risks."
            }
        }
        if (form.walkUpEnabled) {
            val ceiling = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(form.walkUpCeilingInput)
            if (ceiling == null) {
                return "Enter a valid positive Mid-Price Walk-Up ceiling."
            }
            val limit = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(form.limitPriceInput)
            if (limit != null) {
                val roundedLimit = limit.setScale(2, RoundingMode.HALF_UP)
                val roundedCeiling = ceiling.setScale(2, RoundingMode.HALF_UP)
                val isDebit = MidPriceWalkUpController.isDebitOrder(form.orderType, form.legs)
                if (isDebit && roundedCeiling < roundedLimit) {
                    return "Hard Max Walk-Up ceiling ($$roundedCeiling) must be >= limit price ($$roundedLimit) for debit/buy orders."
                }
                if (!isDebit && roundedCeiling > roundedLimit) {
                    return "Hard Min Walk-Down floor ($$roundedCeiling) must be <= limit price ($$roundedLimit) for credit/sell orders."
                }
            }
        }
        return null
    }

    fun consumeGlobalMessage() {
        editState.value = editState.value.copy(globalMessage = null)
    }

    private fun isWalkUpAllowed(
        category: OrderStrategyCategory,
        orderType: OrderType,
        replacePriorOrderId: String?,
        isEscalatedReprice: Boolean
    ): Boolean = replacePriorOrderId.isNullOrBlank() &&
        !isEscalatedReprice &&
        category != OrderStrategyCategory.OCO_BRACKET &&
        orderType in setOf(OrderType.LIMIT, OrderType.NET_DEBIT, OrderType.NET_CREDIT)

    internal fun buildCurrentDraft(): OrderDraft {
        val s = editState.value
        val base = currentActiveDraftMeta
        val qty = s.quantityInput.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val cleanUnderlying = s.underlyingSymbol.trim().uppercase().ifEmpty { "GOOG" }
        val legs = s.legs.map { leg ->
            val legSym = if (leg.category == AssetCategory.EQUITY) {
                leg.symbol.trim().uppercase().ifEmpty { cleanUnderlying }
            } else {
                leg.symbol
            }
            leg.copy(symbol = legSym, quantity = qty, underlyingSymbol = cleanUnderlying)
        }.ifEmpty {
            listOf(
                OrderLeg(
                    symbol = cleanUnderlying,
                    category = AssetCategory.EQUITY,
                    side = OrderSide.BUY,
                    quantity = qty,
                    underlyingSymbol = cleanUnderlying
                )
            )
        }
        val parsedLimit = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(s.limitPriceInput)
            ?.setScale(2, RoundingMode.HALF_UP)
        val parsedStop = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(s.stopPriceInput)
            ?.setScale(2, RoundingMode.HALF_UP)
        val parsedOcoTp = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(s.ocoTakeProfitInput)
            ?.setScale(2, RoundingMode.HALF_UP)
        val parsedOcoSl = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(s.ocoStopPriceInput)
            ?.setScale(2, RoundingMode.HALF_UP)

        val limitBd: BigDecimal?
        val stopBd: BigDecimal?
        val ocoTpBd: BigDecimal?
        val ocoSlBd: BigDecimal?

        if (s.strategyCategory == OrderStrategyCategory.OCO_BRACKET) {
            limitBd = null
            stopBd = null
            ocoTpBd = parsedOcoTp
            ocoSlBd = parsedOcoSl
        } else {
            ocoTpBd = null
            ocoSlBd = null
            when (s.orderType) {
                OrderType.MARKET -> {
                    limitBd = null
                    stopBd = null
                }
                OrderType.LIMIT,
                OrderType.NET_DEBIT,
                OrderType.NET_CREDIT -> {
                    limitBd = parsedLimit
                    stopBd = null
                }
                OrderType.STOP -> {
                    limitBd = null
                    stopBd = parsedStop
                }
                OrderType.STOP_LIMIT -> {
                    limitBd = parsedLimit
                    stopBd = parsedStop
                }
            }
        }

        val computedBpr = when {
            s.strategyCategory == OrderStrategyCategory.SINGLE_EQUITY -> {
                val px = limitBd?.toDouble()
                    ?: stopBd?.toDouble()
                    ?: s.quoteMid?.takeIf { it > 0.0 }
                px?.times(qty)
            }
            s.strategyCategory == OrderStrategyCategory.OCO_BRACKET -> s.estimatedBpr
            s.strategyCategory == OrderStrategyCategory.SINGLE_OPTION &&
                legs.singleOrNull()?.side == OrderSide.SELL_TO_OPEN -> s.estimatedBpr
            else -> s.estimatedBpr ?: limitBd?.toDouble()?.times(100.0 * qty)
        }

        val effectiveDuration = if (s.orderType == OrderType.MARKET || s.session != TradingSession.NORMAL) {
            OrderDuration.DAY
        } else {
            s.duration
        }

        return OrderDraft(
            strategyCategory = s.strategyCategory,
            underlyingSymbol = cleanUnderlying,
            orderType = s.orderType,
            session = s.session,
            duration = effectiveDuration,
            limitPrice = limitBd,
            stopPrice = stopBd,
            ocoTakeProfitPrice = ocoTpBd,
            ocoStopPrice = ocoSlBd,
            legs = legs,
            estimatedBid = s.quoteBid,
            estimatedMid = s.quoteMid,
            estimatedAsk = s.quoteAsk,
            estimatedBpr = computedBpr,
            knownEarningsDateIso = base?.knownEarningsDateIso,
            sourceLabel = s.sourceLabel,
            simulateImmediateMidFill = s.simulateImmediateMidFill,
            replacePriorOrderId = s.replacePriorOrderId,
            isEscalatedReprice = s.isEscalatedReprice,
            sentinelRuleId = s.sentinelRuleId
        )
    }

    companion object {
        private val OPTION_SIDES = setOf(
            OrderSide.BUY_TO_OPEN,
            OrderSide.SELL_TO_OPEN,
            OrderSide.BUY_TO_CLOSE,
            OrderSide.SELL_TO_CLOSE
        )
    }
}
