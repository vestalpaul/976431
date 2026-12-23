package com.schwabquant.app.presentation.sentinel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.ChandelierExitEngine
import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierTriggerMode
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.core.security.DeepLinkIntentSanitizer
import com.schwabquant.app.data.local.entity.AuditLogEntity
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.data.remote.streamer.StreamerConnectionState
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChandelierBarTimeframe
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.RuleRuntimeTelemetry
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.SentinelServiceStatus
import com.schwabquant.app.domain.model.SentinelTrailingMode
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.model.WorkingOrder
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.repository.ShortDteConfigRepository
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.domain.usecase.MarketSessionWindow
import com.schwabquant.app.domain.usecase.OvernightAlertBuilder
import com.schwabquant.app.service.SentinelChandelierCoordinator
import com.schwabquant.app.service.SentinelForegroundService
import com.schwabquant.app.service.SentinelRuntimeCoordinator
import com.schwabquant.app.service.ShadowReplaySimulator
import com.schwabquant.app.service.ShortDteArmingStatus
import com.schwabquant.app.service.ShortDteDaemonState
import com.schwabquant.app.service.ShortDteSentinelCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.floor

data class NewSentinelRuleInput(
    val symbol: String,
    val ruleType: SentinelRuleType,
    val triggerPrice: String,
    val quantity: String,
    val slippageCollarPct: String = "0.35",
    val holdSeconds: String = "15",
    val minConsecutiveTicks: String = "3",
    val maxSpreadPct: String = "1.5",
    val sweepBufferPct: String = "0.0",
    val antiKnifeLookbackMinutes: String = "10",
    val antiKnifeBouncePct: String = "0.25",
    val isShortPosition: Boolean = false,
    val trailingMode: SentinelTrailingMode = SentinelTrailingMode.NONE,
    val chandelierEntryPrice: String = "",
    val chandelierInitialStop: String = "",
    val chandelierTimeframe: ChandelierBarTimeframe = ChandelierBarTimeframe.D1,
    val chandelierAnchorMode: ChandelierAnchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
    val chandelierTriggerMode: ChandelierTriggerMode = ChandelierTriggerMode.BAR_CLOSE,
    val chandelierExtensionGuardEnabled: Boolean = false
)

data class SentinelUiState(
    val executionMode: ExecutionMode = ExecutionMode.SHADOW,
    val activeShortDteProfile: ShortDteStrategyProfile = ShortDtePresetCatalog.defaultSeededProfiles().first(),
    val shortDteArmingStatus: ShortDteArmingStatus = ShortDteArmingStatus.DISARMED,
    val serviceStatus: SentinelServiceStatus = SentinelServiceStatus(),
    val connectionState: StreamerConnectionState = StreamerConnectionState.DISCONNECTED,
    val activeSession: MarketSessionWindow = MarketSessionWindow.OVERNIGHT_EXTO,
    val heartbeatAgeSeconds: Long? = null,
    val liveQuotes: Map<String, LiveEquityQuote> = emptyMap(),
    val rules: List<SentinelRule> = emptyList(),
    val ruleTelemetry: Map<Long, RuleRuntimeTelemetry> = emptyMap(),
    val heldEquityPositions: List<Position> = emptyList(),
    val workingOrders: List<WorkingOrder> = emptyList(),
    val auditLogs: List<AuditLogEntity> = emptyList(),
    val lastFeedback: String? = null,
    val isErrorFeedback: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SentinelViewModel @Inject constructor(
    private val preferences: AppPreferencesDataStore,
    private val sentinelRepository: SentinelRepository,
    private val streamerClient: SchwabStreamerClient,
    private val runtimeCoordinator: SentinelRuntimeCoordinator,
    private val marketSessionResolver: MarketSessionResolver,
    private val alertBuilder: OvernightAlertBuilder,
    private val orderRepository: OrderRepository,
    private val portfolioRepository: PortfolioRepository,
    private val stagedOrderHolder: StagedOrderHolder,
    private val shadowReplaySimulator: ShadowReplaySimulator,
    private val shortDteConfigRepository: ShortDteConfigRepository,
    private val shortDteCoordinator: ShortDteSentinelCoordinator
) : ViewModel() {

    private val feedbackState = MutableStateFlow<Pair<String, Boolean>?>(null)

    private val clockTickFlow = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(1_000L)
        }
    }

    private val heldPositionsFlow = preferences.executionMode.flatMapLatest { mode ->
        portfolioRepository.observePositions(mode)
    }

    private val statusBundleFlow = combine(
        preferences.executionMode,
        runtimeCoordinator.serviceStatus,
        streamerClient.connectionState,
        streamerClient.lastHeartbeatEpochMs,
        clockTickFlow
    ) { mode, status, conn, heartbeatMs, nowMs ->
        val ageSec = if (heartbeatMs > 0L) ((nowMs - heartbeatMs) / 1_000L).coerceAtLeast(0L) else null
        StatusBundle(
            mode = mode,
            serviceStatus = status,
            connectionState = conn,
            activeSession = marketSessionResolver.resolve(),
            heartbeatAgeSeconds = ageSec
        )
    }

    private val shortDteBundleFlow = combine(
        shortDteConfigRepository.activeProfile,
        shortDteCoordinator.daemonState
    ) { profile, daemon ->
        profile to daemon
    }

    private val rulesAndQuotesFlow = combine(
        sentinelRepository.observeRules(),
        runtimeCoordinator.ruleTelemetry,
        streamerClient.liveQuotesSnapshot,
        heldPositionsFlow,
        shortDteBundleFlow
    ) { rules, telemetry, quotes, positions, (activeShortDteProfile, shortDteDaemon) ->
        RulesAndQuotesBundle(
            rules = rules,
            telemetry = telemetry,
            quotes = quotes,
            heldEquityPositions = positions.filter { it.category == AssetCategory.EQUITY },
            activeShortDteProfile = activeShortDteProfile,
            shortDteDaemonState = shortDteDaemon
        )
    }

    val uiState: StateFlow<SentinelUiState> = combine(
        statusBundleFlow,
        rulesAndQuotesFlow,
        orderRepository.observeWorkingOrders(),
        orderRepository.observeRecentAuditLogs(25),
        feedbackState
    ) { statusBundle, rqBundle, orders, logs, feedback ->
        SentinelUiState(
            executionMode = statusBundle.mode,
            activeShortDteProfile = rqBundle.activeShortDteProfile,
            shortDteArmingStatus = rqBundle.shortDteDaemonState.armingStatusForMode(statusBundle.mode),
            serviceStatus = statusBundle.serviceStatus,
            connectionState = statusBundle.connectionState,
            activeSession = statusBundle.activeSession,
            heartbeatAgeSeconds = statusBundle.heartbeatAgeSeconds,
            liveQuotes = rqBundle.quotes,
            rules = rqBundle.rules,
            ruleTelemetry = rqBundle.telemetry,
            heldEquityPositions = rqBundle.heldEquityPositions,
            workingOrders = orders,
            auditLogs = logs,
            lastFeedback = feedback?.first,
            isErrorFeedback = feedback?.second ?: false
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = SentinelUiState(activeSession = marketSessionResolver.resolve())
    )

    fun startSentinel(context: Context) {
        SentinelForegroundService.startSafely(context)
            .onSuccess {
                setFeedback("24/5 Sentinel Foreground Service started.", isError = false)
            }
            .onFailure { err ->
                setFeedback(err.message ?: "Failed to start Sentinel service.", isError = true)
            }
    }

    fun stopSentinel(context: Context) {
        val totalInFlight = runtimeCoordinator.activeExecutionCount.value +
            shortDteCoordinator.activeExecutionCount.value
        if (totalInFlight > 0) {
            SentinelForegroundService.requestStopSafely(context)
            setFeedback("Draining in-flight exit before stopping 24/5 Sentinel.", isError = false)
        } else {
            SentinelForegroundService.stopSafely(context)
            setFeedback("24/5 Sentinel stopped.", isError = false)
        }
    }

    fun disarmAllRules(context: Context) {
        viewModelScope.launch {
            try {
                val result = runtimeCoordinator.disarmAllActiveModeRules(
                    note = "Disarmed from Sentinel Command Center",
                    auditMessage = { mode ->
                        "Disarmed all active ${mode.name} Sentinel rules from Sentinel Command Center."
                    },
                    fallbackMode = uiState.value.executionMode
                )
                if (result.hasInFlightExecutions) {
                    SentinelForegroundService.requestStopSafely(context)
                    setFeedback(
                        "Armed ${result.executionMode.name} rules disarmed; draining in-flight exit before stop.",
                        isError = false
                    )
                } else {
                    SentinelForegroundService.stopSafely(context)
                    setFeedback("All armed ${result.executionMode.name} Sentinel rules disarmed.", isError = false)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                SentinelForegroundService.requestStopSafely(context)
                setFeedback("Disarm error — requested Sentinel stop.", isError = true)
            }
        }
    }

    fun addRule(input: NewSentinelRuleInput, context: Context): Boolean {
        val cleanSym = SchwabSymbolNormalizer.toDisplaySymbol(input.symbol)
        if (!DeepLinkIntentSanitizer.isValidEquitySymbol(cleanSym)) {
            setFeedback("Enter a valid equity symbol (e.g., GOOG, SPY, BRK.B).", isError = true)
            return false
        }
        val qty = input.quantity.trim().toIntOrNull()
        if (qty == null || qty <= 0) {
            setFeedback("Enter a valid share quantity (>= 1).", isError = true)
            return false
        }

        val effectiveTrailingMode = if (
            input.trailingMode == SentinelTrailingMode.CHANDELIER &&
            SentinelRuleFormHelper.supportsChandelierTrailing(input.ruleType)
        ) {
            SentinelTrailingMode.CHANDELIER
        } else {
            SentinelTrailingMode.NONE
        }

        val chandelierValid: SentinelRuleFormHelper.ChandelierValidationResult.Valid?
        val triggerBd = if (effectiveTrailingMode == SentinelTrailingMode.CHANDELIER) {
            val stopText = input.chandelierInitialStop.ifBlank { input.triggerPrice }
            when (
                val res = SentinelRuleFormHelper.validateChandelierInput(
                    ruleType = input.ruleType,
                    entryPriceText = input.chandelierEntryPrice,
                    initialStopText = stopText,
                    timeframe = input.chandelierTimeframe,
                    anchorMode = input.chandelierAnchorMode,
                    triggerMode = input.chandelierTriggerMode,
                    extensionGuardEnabled = input.chandelierExtensionGuardEnabled
                )
            ) {
                is SentinelRuleFormHelper.ChandelierValidationResult.Invalid -> {
                    setFeedback(res.message, isError = true)
                    return false
                }
                is SentinelRuleFormHelper.ChandelierValidationResult.Valid -> {
                    chandelierValid = res
                    res.normalizedInitialStopBd
                }
            }
        } else {
            chandelierValid = null
            DeepLinkIntentSanitizer.parseStrictPositiveDecimal(input.triggerPrice) ?: run {
                setFeedback("Enter a valid positive trigger price (>= 0.01).", isError = true)
                return false
            }
        }

        val usesDecoupledGuards = SentinelRuleFormHelper.usesDecoupledExecutionGuards(input.ruleType)
        val defaultHoldSec = if (usesDecoupledGuards) 0 else 15
        val defaultMinTicks = when (input.ruleType) {
            SentinelRuleType.TAKE_PROFIT -> 1
            SentinelRuleType.DIP_BUY_ANTI_KNIFE -> 2
            else -> 3
        }

        val collar = input.slippageCollarPct.trim().toDoubleOrNull()
            ?.takeIf { it.isFinite() }?.coerceIn(0.0, 10.0) ?: 0.35
        val holdSec = input.holdSeconds.trim().toIntOrNull()?.coerceIn(0, 300) ?: defaultHoldSec
        val minTicks = input.minConsecutiveTicks.trim().toIntOrNull()?.coerceIn(1, 20) ?: defaultMinTicks
        val maxSpread = input.maxSpreadPct.trim().toDoubleOrNull()
            ?.takeIf { it.isFinite() }?.coerceIn(0.1, 25.0) ?: 1.5
        val sweepBuf = if (usesDecoupledGuards) {
            0.0
        } else {
            input.sweepBufferPct.trim().toDoubleOrNull()
                ?.takeIf { it.isFinite() }?.coerceIn(0.0, 15.0) ?: 0.0
        }
        val lookback = input.antiKnifeLookbackMinutes.trim().toIntOrNull()?.coerceIn(1, 120) ?: 10
        val bounce = input.antiKnifeBouncePct.trim().toDoubleOrNull()
            ?.takeIf { it.isFinite() }?.coerceIn(0.05, 10.0) ?: 0.25

        viewModelScope.launch {
            runCatching {
                val activeMode = preferences.executionMode.first()
                val initialChandelierState = chandelierValid?.let { valid ->
                    ChandelierExitEngine.initialize(
                        config = valid.config,
                        entryPrice = valid.entryPrice,
                        initialStop = valid.initialStop,
                        entryEpochSeconds = System.currentTimeMillis() / 1_000L,
                        atrSeed = null
                    )
                }
                val rule = SentinelRule(
                    symbol = cleanSym,
                    category = AssetCategory.EQUITY,
                    ruleType = input.ruleType,
                    triggerPrice = triggerBd,
                    quantity = qty,
                    slippageCollarPct = collar,
                    holdSeconds = holdSec,
                    minConsecutiveTicks = minTicks,
                    maxSpreadPct = maxSpread,
                    sweepBufferPct = sweepBuf,
                    antiKnifeLookbackMinutes = lookback,
                    antiKnifeBouncePct = bounce,
                    isShortPosition = input.isShortPosition || input.ruleType == SentinelRuleType.SHORT_STOP_LOSS,
                    session = TradingSession.SEAMLESS,
                    status = SentinelRuleStatus.ARMED,
                    executionMode = activeMode,
                    trailingMode = effectiveTrailingMode,
                    chandelierTimeframe = chandelierValid?.timeframe,
                    chandelierState = initialChandelierState,
                    chandelierLastProcessedBarEpochSeconds = null,
                    chandelierLastSyncedTriggerPrice = initialChandelierState?.activeStop
                )
                val id = sentinelRepository.upsertRule(rule)
                sentinelRepository.recordAuditEvent(
                    category = "SENTINEL_RULE_ARMED",
                    severity = "INFO",
                    symbol = cleanSym,
                    executionMode = activeMode.name,
                    message = "Armed #${id} ${rule.ruleType.displayName} on $cleanSym x$qty @ $${rule.triggerPrice.toPlainString()} (collar ${collar}%, hold ${holdSec}s/${minTicks}t)."
                )
                if (!uiState.value.serviceStatus.isServiceRunning) {
                    SentinelForegroundService.startSafely(context)
                        .onSuccess {
                            setFeedback("Armed ${rule.ruleType.shortTag} on $cleanSym & started Sentinel.", isError = false)
                        }
                        .onFailure { err ->
                            setFeedback("Rule saved, but service launch blocked: ${err.message}", isError = true)
                        }
                } else {
                    setFeedback("Armed ${rule.ruleType.shortTag} on $cleanSym @ $${rule.triggerPrice.toPlainString()}.", isError = false)
                }
            }.onFailure { err ->
                if (err is CancellationException) throw err
                setFeedback(
                    "Failed to save sentinel rule: ${err.message ?: "persistence error"}",
                    isError = true
                )
            }
        }
        return true
    }

    fun toggleRuleArmed(rule: SentinelRule, context: Context) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val targetRule = if (rule.id > 0L) sentinelRepository.getRuleById(rule.id) ?: rule else rule
            if (targetRule.executionMode != activeMode) {
                setFeedback(
                    "Switch to ${targetRule.executionMode.name} Mode before modifying ${targetRule.symbol} (${targetRule.ruleType.shortTag}).",
                    isError = true
                )
                return@launch
            }
            if (targetRule.status == SentinelRuleStatus.EXECUTING) {
                setFeedback(
                    "Cannot arm or pause ${targetRule.symbol} (${targetRule.ruleType.shortTag}) while execution is in flight.",
                    isError = true
                )
                return@launch
            }
            val shouldArm = targetRule.status != SentinelRuleStatus.ARMED
            if (shouldArm) {
                if (targetRule.trailingMode == SentinelTrailingMode.CHANDELIER) {
                    val chState = targetRule.chandelierState
                    if (chState == null) {
                        setFeedback(
                            "Cannot re-arm ${targetRule.symbol} (${targetRule.ruleType.shortTag}): Chandelier state is missing or corrupted. Please delete and recreate this rule.",
                            isError = true
                        )
                        return@launch
                    }
                    val restoredPhase = if (chState.phase == ChandelierPhase.TRIGGERED) {
                        SentinelChandelierCoordinator.restoreNonTerminalPhase(chState)
                    } else {
                        chState.phase
                    }
                    runtimeCoordinator.clearTracker(targetRule.id)
                    val updatedRows = sentinelRepository.rearmChandelierRule(targetRule.id, restoredPhase)
                    if (updatedRows <= 0) {
                        setFeedback(
                            "Unable to re-arm ${targetRule.symbol} (${targetRule.ruleType.shortTag}) — rule may be executing or deleted.",
                            isError = true
                        )
                        return@launch
                    }
                } else {
                    runtimeCoordinator.clearTracker(targetRule.id)
                    sentinelRepository.updateRuleStatusWithNote(targetRule.id, SentinelRuleStatus.ARMED, null)
                }
                if (!uiState.value.serviceStatus.isServiceRunning) {
                    SentinelForegroundService.startSafely(context)
                        .onFailure { err ->
                            setFeedback("Rule armed, but service start failed: ${err.message}", isError = true)
                            return@launch
                        }
                }
                setFeedback("Re-armed ${targetRule.symbol} (${targetRule.ruleType.shortTag}).", isError = false)
            } else {
                runtimeCoordinator.clearTracker(targetRule.id)
                sentinelRepository.updateRuleStatusWithNote(targetRule.id, SentinelRuleStatus.PAUSED, "Paused by user")
                setFeedback("Paused ${targetRule.symbol} (${targetRule.ruleType.shortTag}).", isError = false)
            }
        }
    }

    fun deleteRule(ruleId: Long) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val rule = sentinelRepository.getRuleById(ruleId)
            if (rule == null) {
                setFeedback("Sentinel rule #$ruleId not found.", isError = true)
                return@launch
            }
            if (rule.executionMode != activeMode) {
                setFeedback(
                    "Switch to ${rule.executionMode.name} Mode before deleting ${rule.symbol} (${rule.ruleType.shortTag}).",
                    isError = true
                )
                return@launch
            }
            if (rule.status == SentinelRuleStatus.EXECUTING) {
                setFeedback(
                    "Cannot delete ${rule.symbol} (${rule.ruleType.shortTag}) while execution is in flight.",
                    isError = true
                )
                return@launch
            }
            runtimeCoordinator.clearTracker(ruleId)
            sentinelRepository.deleteRule(ruleId)
            setFeedback("Deleted Sentinel rule #$ruleId.", isError = false)
        }
    }

    fun stageOrderForRule(rule: SentinelRule) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val latestRule = if (rule.id > 0L) sentinelRepository.getRuleById(rule.id) else rule
            if (latestRule == null) {
                setFeedback("Sentinel rule #${rule.id} no longer exists.", isError = true)
                return@launch
            }
            if (latestRule.executionMode != activeMode) {
                setFeedback(
                    "Switch to ${latestRule.executionMode.name} Mode to stage this rule.",
                    isError = true
                )
                return@launch
            }
            if (latestRule.status == SentinelRuleStatus.UNFILLED_ESCALATED) {
                stageEscalatedExitRepriceInternal(latestRule, activeMode)
                return@launch
            }
            val quote = uiState.value.liveQuotes[latestRule.symbol]
            val draft = when {
                latestRule.ruleType == SentinelRuleType.DIP_BUY_ANTI_KNIFE && quote != null ->
                    alertBuilder.buildDipBuyStagingPayload(latestRule, quote).stagedOrderDraft
                else ->
                    alertBuilder.buildOvernightAlert(
                        latestRule,
                        quote ?: LiveEquityQuote(
                            symbol = latestRule.symbol,
                            bidPrice = latestRule.triggerPrice.toDouble(),
                            askPrice = latestRule.triggerPrice.toDouble()
                        )
                    ).stagedOrderDraft
            }
            stagedOrderHolder.stageDraft(draft)
        }
    }

    fun stageEscalatedExitReprice(rule: SentinelRule) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val latestRule = if (rule.id > 0L) sentinelRepository.getRuleById(rule.id) else rule
            if (latestRule == null) {
                setFeedback("Sentinel rule #${rule.id} no longer exists.", isError = true)
                return@launch
            }
            stageEscalatedExitRepriceInternal(latestRule, activeMode)
        }
    }

    private fun stageEscalatedExitRepriceInternal(
        latestRule: SentinelRule,
        activeMode: ExecutionMode
    ) {
        if (latestRule.executionMode != activeMode) {
            setFeedback(
                "Switch to ${latestRule.executionMode.name} Mode to re-price this rule.",
                isError = true
            )
            return
        }
        if (latestRule.status != SentinelRuleStatus.UNFILLED_ESCALATED) {
            setFeedback(
                "Cannot stage exit re-price for ${latestRule.symbol} #${latestRule.id}: rule is ${latestRule.status.label}.",
                isError = true
            )
            return
        }
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(latestRule.symbol)
        val quote = uiState.value.liveQuotes[displaySym] ?: uiState.value.liveQuotes[latestRule.symbol]
        val expectsShortCover = latestRule.ruleType == SentinelRuleType.SHORT_STOP_LOSS ||
            (latestRule.ruleType == SentinelRuleType.TAKE_PROFIT && latestRule.isShortPosition)
        val netPosQty = uiState.value.heldEquityPositions
            .filter { SchwabSymbolNormalizer.toDisplaySymbol(it.symbol) == displaySym }
            .sumOf { it.quantity.toDouble() }
        val heldWholeShares = if (expectsShortCover) {
            if (netPosQty < 0.0) floor(abs(netPosQty)).toInt() else null
        } else {
            if (netPosQty > 0.0) floor(netPosQty).toInt() else null
        }
        val draft = alertBuilder.buildUnfilledRepriceDraft(
            rule = latestRule,
            quote = quote,
            priorOrderId = latestRule.lastSubmittedOrderId ?: "ESCALATED",
            heldPositionWholeShares = heldWholeShares
        )
        stagedOrderHolder.stageDraft(draft)
    }

    // -------------------------------------------------------------------------
    // Shadow Mode Tick Replay Simulator Actions (Disabled in LIVE Mode)
    // -------------------------------------------------------------------------

    fun simulateStopHuntWick(rule: SentinelRule) {
        viewModelScope.launch {
            shadowReplaySimulator.simulateStopHuntWick(rule, viewModelScope)
                .onSuccess { setFeedback(it, isError = false) }
                .onFailure { setFeedback(it.message ?: "Simulation blocked.", isError = true) }
        }
    }

    fun simulateSpreadBlowout(rule: SentinelRule) {
        viewModelScope.launch {
            shadowReplaySimulator.simulateSpreadBlowout(rule, viewModelScope)
                .onSuccess { setFeedback(it, isError = false) }
                .onFailure { setFeedback(it.message ?: "Simulation blocked.", isError = true) }
        }
    }

    fun simulateConfirmedPmBreak(rule: SentinelRule) {
        viewModelScope.launch {
            shadowReplaySimulator.simulateConfirmedPmBreak(rule, viewModelScope)
                .onSuccess {
                    portfolioRepository.refreshShadowPortfolio()
                    setFeedback(it, isError = false)
                }
                .onFailure { setFeedback(it.message ?: "Simulation blocked.", isError = true) }
        }
    }

    fun simulateOvernightAlert(rule: SentinelRule) {
        viewModelScope.launch {
            shadowReplaySimulator.simulateOvernightAlert(rule, viewModelScope)
                .onSuccess { setFeedback(it, isError = false) }
                .onFailure { setFeedback(it.message ?: "Simulation blocked.", isError = true) }
        }
    }

    fun openOrderSheet() {
        stagedOrderHolder.stageBlankOrder()
    }

    fun refreshWorkingOrders() {
        viewModelScope.launch {
            orderRepository.getWorkingOrders(forceRefresh = true)
                .onFailure { err -> setFeedback(err.message ?: "Refresh failed.", isError = true) }
        }
    }

    fun cancelWorkingOrder(orderId: String) {
        viewModelScope.launch {
            val targetOrder = uiState.value.workingOrders.firstOrNull { it.orderId == orderId }
            val mode = targetOrder?.executionMode ?: preferences.executionMode.first()
            orderRepository.cancelOrder("", orderId, mode)
                .onSuccess { setFeedback("Canceled order $orderId.", isError = false) }
                .onFailure { err -> setFeedback(err.message ?: "Cancel failed.", isError = true) }
        }
    }

    fun simulateShadowFill(orderId: String) {
        viewModelScope.launch {
            orderRepository.simulateShadowFill(orderId)
                .onSuccess { res ->
                    portfolioRepository.refreshShadowPortfolio()
                    setFeedback(res.message, isError = false)
                }
                .onFailure { err -> setFeedback(err.message ?: "Simulated fill failed.", isError = true) }
        }
    }

    fun clearFeedback() {
        feedbackState.value = null
    }

    private fun setFeedback(message: String, isError: Boolean) {
        feedbackState.value = message to isError
    }

    private data class StatusBundle(
        val mode: ExecutionMode,
        val serviceStatus: SentinelServiceStatus,
        val connectionState: StreamerConnectionState,
        val activeSession: MarketSessionWindow,
        val heartbeatAgeSeconds: Long?
    )

    private data class RulesAndQuotesBundle(
        val rules: List<SentinelRule>,
        val telemetry: Map<Long, RuleRuntimeTelemetry>,
        val quotes: Map<String, LiveEquityQuote>,
        val heldEquityPositions: List<Position>,
        val activeShortDteProfile: ShortDteStrategyProfile,
        val shortDteDaemonState: ShortDteDaemonState
    )
}
