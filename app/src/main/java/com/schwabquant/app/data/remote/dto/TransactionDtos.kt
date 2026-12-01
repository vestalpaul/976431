package com.schwabquant.app.data.remote.dto

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Defensive KSerializer for Schwab `/transactions` numeric fields.
 *
 * Unlike [SchwabSafeDoubleSerializer] (which filters market-data sentinels `<= -998.5`),
 * transaction dollar fields (`netAmount`, `amount`, `cost`) routinely emit large finite negative
 * values (e.g., `-4650.0` for buying a LEAPS). This serializer preserves all finite negative and
 * positive numbers while safely mapping `"NaN"`, `"INF"`, `"-INF"`, `"+INF"`, `"Infinity"`,
 * `"-Infinity"`, `"+Infinity"`, `"null"`, blank strings, and non-finite doubles to `null`.
 */
@OptIn(ExperimentalSerializationApi::class)
object SchwabTransactionDoubleSerializer : KSerializer<Double?> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("SchwabTransactionDouble", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: Double?) {
        if (value == null || !value.isFinite()) {
            encoder.encodeNull()
        } else {
            encoder.encodeDouble(value)
        }
    }

    override fun deserialize(decoder: Decoder): Double? {
        val rawValue: Double? = if (decoder is JsonDecoder) {
            when (val element = decoder.decodeJsonElement()) {
                is JsonNull -> null
                is JsonPrimitive -> parseFiniteDouble(element.content, element.doubleOrNull)
                else -> null
            }
        } else {
            parseFiniteDouble(decoder.decodeString(), null)
        }
        return rawValue?.takeIf { it.isFinite() }
    }

    private fun parseFiniteDouble(rawContent: String, primitiveDouble: Double?): Double? {
        val content = rawContent.trim()
        if (content.isEmpty() || content.lowercase() in NON_FINITE_LITERALS) {
            return null
        }
        return (primitiveDouble ?: content.toDoubleOrNull())?.takeIf { it.isFinite() }
    }

    private val NON_FINITE_LITERALS = setOf(
        "null",
        "nan",
        "inf",
        "-inf",
        "+inf",
        "infinity",
        "-infinity",
        "+infinity"
    )
}

/**
 * Schwab Trader `/transactions` DTOs (`GET /trader/v1/accounts/{accountHash}/transactions`).
 */
@Serializable
data class TransactionDto(
    val activityId: Long,
    val time: String,
    val type: String,
    val status: String? = null,
    val subAccount: String? = null,
    val orderId: Long? = null,
    @Serializable(with = SchwabTransactionDoubleSerializer::class)
    val netAmount: Double? = null,
    val positionId: Long? = null,
    val transferItems: List<TransferItemDto> = emptyList()
)

@Serializable
data class TransferItemDto(
    val instrument: TransactionInstrumentDto? = null,
    @Serializable(with = SchwabTransactionDoubleSerializer::class)
    val amount: Double? = null,
    @Serializable(with = SchwabTransactionDoubleSerializer::class)
    val cost: Double? = null,
    @Serializable(with = SchwabTransactionDoubleSerializer::class)
    val price: Double? = null,
    val feeType: String? = null,
    val positionEffect: String? = null
)

@Serializable
data class TransactionInstrumentDto(
    val assetType: String? = null,
    val symbol: String? = null,
    val underlyingSymbol: String? = null,
    val description: String? = null,
    val putCall: String? = null,
    @Serializable(with = SchwabTransactionDoubleSerializer::class)
    val strikePrice: Double? = null,
    val expirationDate: String? = null,
    @Serializable(with = SchwabTransactionDoubleSerializer::class)
    val optionMultiplier: Double? = null
)
