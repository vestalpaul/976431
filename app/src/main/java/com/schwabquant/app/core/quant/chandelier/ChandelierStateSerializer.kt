package com.schwabquant.app.core.quant.chandelier

import kotlinx.serialization.json.Json

/**
 * Pure-JVM serializer for [ChandelierConfig] persisted inside Room `sentinel_rules`.
 */
object ChandelierStateSerializer {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    fun encodeConfig(config: ChandelierConfig): String =
        json.encodeToString(ChandelierConfig.serializer(), config)

    fun decodeConfig(raw: String?): ChandelierConfig? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            json.decodeFromString(ChandelierConfig.serializer(), trimmed)
        }.getOrNull()
    }
}
