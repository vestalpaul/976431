package com.schwabquant.app.core.quant

import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ChartTimezoneOption(
    val storedId: String,
    val ianaId: String,
    val displayLabel: String,
    val shortBadge: String,
    val utcOffsetLabel: String,
    val isSystemDefault: Boolean
)

/**
 * Pure-JVM catalog and resolver for Interactive Chart display timezones.
 *
 * Persisted empty/blank/`"SYSTEM"` or unrecognized timezone IDs resolve dynamically via
 * [systemZoneProvider] so device timezone and DST changes apply automatically without crashing.
 */
object ChartTimezoneCatalog {

    const val SYSTEM_DEFAULT_TIMEZONE_ID = ""

    private const val SYSTEM_SENTINEL = "SYSTEM"

    private val PRESET_TIMEZONE_IDS: List<String> = listOf(
        SYSTEM_DEFAULT_TIMEZONE_ID,
        "America/New_York",
        "America/Chicago",
        "America/Denver",
        "America/Los_Angeles",
        "UTC"
    )

    private val CANONICAL_CONTINENT_PREFIXES: Set<String> = setOf(
        "Africa",
        "America",
        "Antarctica",
        "Arctic",
        "Asia",
        "Atlantic",
        "Australia",
        "Europe",
        "Indian",
        "Pacific"
    )

    private val SHORT_BADGE_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("zzz", Locale.US)

    fun resolveZoneId(
        storedId: String?,
        systemZoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
    ): ZoneId = parseExplicitZoneId(storedId) ?: systemZoneProvider()

    fun resolveOption(
        storedId: String?,
        now: Instant = Instant.now(),
        systemZoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
    ): ChartTimezoneOption {
        val explicitZone = parseExplicitZoneId(storedId)
        val isSystemDefault = explicitZone == null
        val resolvedZone = explicitZone ?: systemZoneProvider()
        val persistedId = if (isSystemDefault) SYSTEM_DEFAULT_TIMEZONE_ID else resolvedZone.id
        return buildOption(
            resolvedZone = resolvedZone,
            persistedId = persistedId,
            isSystemDefault = isSystemDefault,
            now = now
        )
    }

    fun presetOptions(
        now: Instant = Instant.now(),
        systemZoneProvider: () -> ZoneId = { ZoneId.systemDefault() }
    ): List<ChartTimezoneOption> = PRESET_TIMEZONE_IDS.map { id ->
        resolveOption(
            storedId = id,
            now = now,
            systemZoneProvider = systemZoneProvider
        )
    }

    fun searchableAllIanaOptions(
        query: String,
        now: Instant = Instant.now()
    ): List<ChartTimezoneOption> {
        val trimmedQuery = query.trim()
        val options = ZoneId.getAvailableZoneIds()
            .asSequence()
            .filter(::isCanonicalSearchableZoneId)
            .map { id ->
                buildOption(
                    resolvedZone = ZoneId.of(id),
                    persistedId = id,
                    isSystemDefault = false,
                    now = now
                )
            }
            .filter { option ->
                trimmedQuery.isEmpty() || matchesQuery(option, trimmedQuery)
            }
            .sortedWith(
                compareBy<ChartTimezoneOption>(
                    { !it.ianaId.equals(trimmedQuery, ignoreCase = true) },
                    { it.ianaId }
                )
            )
            .toList()
        return options
    }

    private fun parseExplicitZoneId(storedId: String?): ZoneId? {
        val trimmed = storedId?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals(SYSTEM_SENTINEL, ignoreCase = true)) {
            return null
        }
        return try {
            ZoneId.of(trimmed)
        } catch (_: DateTimeException) {
            null
        }
    }

    private fun isCanonicalSearchableZoneId(id: String): Boolean =
        id == "UTC" || (id.contains('/') && id.substringBefore('/') in CANONICAL_CONTINENT_PREFIXES)

    private fun buildOption(
        resolvedZone: ZoneId,
        persistedId: String,
        isSystemDefault: Boolean,
        now: Instant
    ): ChartTimezoneOption {
        val offsetId = resolvedZone.rules.getOffset(now).id
        val utcOffsetLabel = if (offsetId == "Z") "UTC+00:00" else "UTC$offsetId"
        val shortBadge = SHORT_BADGE_FORMATTER
            .format(now.atZone(resolvedZone))
            .trim()
            .ifBlank { utcOffsetLabel }
        val displayLabel = if (isSystemDefault) {
            "Device Local (${resolvedZone.id} · $shortBadge)"
        } else {
            friendlyLabel(resolvedZone.id)
        }
        return ChartTimezoneOption(
            storedId = persistedId,
            ianaId = resolvedZone.id,
            displayLabel = displayLabel,
            shortBadge = shortBadge,
            utcOffsetLabel = utcOffsetLabel,
            isSystemDefault = isSystemDefault
        )
    }

    private fun friendlyLabel(ianaId: String): String = when (ianaId) {
        "America/New_York" -> "Market Time — Eastern"
        "America/Chicago" -> "Central"
        "America/Denver" -> "Mountain"
        "America/Los_Angeles" -> "Pacific"
        "UTC" -> "UTC"
        else -> {
            val city = ianaId.substringAfterLast('/').replace('_', ' ')
            if (city == ianaId) ianaId else "$city — $ianaId"
        }
    }

    private fun matchesQuery(option: ChartTimezoneOption, query: String): Boolean =
        option.ianaId.contains(query, ignoreCase = true) ||
            option.ianaId.replace('_', ' ').contains(query, ignoreCase = true) ||
            option.displayLabel.contains(query, ignoreCase = true) ||
            option.shortBadge.contains(query, ignoreCase = true) ||
            option.utcOffsetLabel.contains(query, ignoreCase = true)
}
