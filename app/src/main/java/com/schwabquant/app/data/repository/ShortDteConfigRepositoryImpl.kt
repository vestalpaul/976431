package com.schwabquant.app.data.repository

import android.content.Context
import com.schwabquant.app.core.quant.shortdte.ShortDteJsonCodec
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteProfileStorePayload
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.domain.repository.ShortDteConfigRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ShortDteConfigRepositoryImpl(
    private val storageFile: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis
) : ShortDteConfigRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context
    ) : this(
        storageFile = File(context.filesDir, STORE_FILE_NAME),
        ioDispatcher = Dispatchers.IO,
        nowEpochMsProvider = System::currentTimeMillis
    )

    private data class LoadedStore(
        val profiles: List<ShortDteStrategyProfile>,
        val activeProfileId: String,
        val needsPersist: Boolean
    )

    private val mutex = Mutex()
    private val initScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var loadedFromDisk = false

    private val initialProfiles = buildSeededBuiltIns(nowEpochMsProvider())
    private val _profiles = MutableStateFlow(initialProfiles)
    override val profiles: StateFlow<List<ShortDteStrategyProfile>> = _profiles.asStateFlow()

    private val _activeProfile = MutableStateFlow(
        resolveActiveProfile(initialProfiles, ShortDtePresetCatalog.CONFIG9_TIER13_ID)
    )
    override val activeProfile: StateFlow<ShortDteStrategyProfile> = _activeProfile.asStateFlow()

    init {
        initScope.launch {
            runCatching { reloadFromDiskIfNeeded() }
                .onFailure { if (it is CancellationException) throw it }
        }
    }

    internal suspend fun reloadFromDisk() {
        mutex.withLock {
            val loaded = readPayloadFromDisk()
            loadedFromDisk = true
            applyStateLocked(loaded.profiles, loaded.activeProfileId)
            if (loaded.needsPersist) {
                runCatching {
                    writePayloadToDisk(loaded.profiles, loaded.activeProfileId)
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    override suspend fun setActiveProfile(id: String): Result<ShortDteStrategyProfile> =
        mutex.withLock {
            runCatching {
                ensureLoadedLocked()
                val cleanId = id.trim()
                require(cleanId.isNotEmpty()) { "Short-DTE profile id cannot be blank." }
                val target = _profiles.value.firstOrNull { it.id == cleanId }
                    ?: throw IllegalArgumentException("Short-DTE profile '$cleanId' not found.")
                if (_activeProfile.value.id != target.id) {
                    writePayloadToDisk(_profiles.value, target.id)
                    _activeProfile.value = target
                }
                target
            }.onFailure { if (it is CancellationException) throw it }
        }

    override suspend fun upsertCustomProfile(
        profile: ShortDteStrategyProfile
    ): Result<ShortDteStrategyProfile> = mutex.withLock {
        runCatching {
            ensureLoadedLocked()
            upsertCustomProfileLocked(profile)
        }.onFailure { if (it is CancellationException) throw it }
    }

    override suspend fun importProfileJson(
        name: String,
        rawConfigJson: String,
        id: String?
    ): Result<ShortDteStrategyProfile> = mutex.withLock {
        runCatching {
            ensureLoadedLocked()
            require(rawConfigJson.isNotBlank()) { "Short-DTE config JSON cannot be blank." }
            require(rawConfigJson.toByteArray(StandardCharsets.UTF_8).size.toLong() <= MAX_STORE_FILE_BYTES) {
                "Short-DTE config JSON exceeds maximum size of $MAX_STORE_FILE_BYTES bytes."
            }
            val cleanName = sanitizeProfileName(name)
            require(cleanName.isNotEmpty()) { "Short-DTE profile name cannot be blank." }
            val resolvedId = if (id != null) {
                val trimmed = id.trim()
                require(trimmed.isNotEmpty()) { "Short-DTE profile id cannot be blank." }
                trimmed
            } else {
                "custom_${UUID.randomUUID()}"
            }
            val decodedConfig = ShortDteJsonCodec.decodeConfig(rawConfigJson).requireValid()
            val candidate = ShortDteStrategyProfile(
                id = resolvedId,
                name = cleanName,
                isBuiltIn = false,
                updatedAtEpochMillis = nowEpochMsProvider(),
                config = decodedConfig
            )
            upsertCustomProfileLocked(candidate)
        }.onFailure { if (it is CancellationException) throw it }
    }

    override suspend fun exportProfileJson(id: String): Result<String> =
        mutex.withLock {
            runCatching {
                ensureLoadedLocked()
                val cleanId = id.trim()
                require(cleanId.isNotEmpty()) { "Short-DTE profile id cannot be blank." }
                val target = _profiles.value.firstOrNull { it.id == cleanId }
                    ?: throw IllegalArgumentException("Short-DTE profile '$cleanId' not found.")
                ShortDteJsonCodec.encodeConfig(target.config)
            }.onFailure { if (it is CancellationException) throw it }
        }

    override suspend fun resetBuiltInPresets(): Result<Unit> =
        mutex.withLock {
            runCatching {
                ensureLoadedLocked()
                val refreshedBuiltIns = buildSeededBuiltIns(nowEpochMsProvider())
                val customProfiles = _profiles.value.filter { !it.isBuiltIn && it.id !in BUILT_IN_PROFILE_IDS }
                val combined = refreshedBuiltIns + customProfiles
                val currentActiveId = _activeProfile.value.id
                val nextActiveId = if (combined.any { it.id == currentActiveId }) {
                    currentActiveId
                } else {
                    ShortDtePresetCatalog.CONFIG9_TIER13_ID
                }
                writePayloadToDisk(combined, nextActiveId)
                applyStateLocked(combined, nextActiveId)
            }.onFailure { if (it is CancellationException) throw it }
        }

    override suspend fun deleteCustomProfile(id: String): Result<Unit> =
        mutex.withLock {
            runCatching {
                ensureLoadedLocked()
                val cleanId = id.trim()
                require(cleanId.isNotEmpty()) { "Short-DTE profile id cannot be blank." }
                val current = _profiles.value
                val target = current.firstOrNull { it.id == cleanId }
                    ?: throw IllegalArgumentException("Short-DTE profile '$cleanId' not found.")
                if (target.isBuiltIn || cleanId in BUILT_IN_PROFILE_IDS) {
                    throw IllegalArgumentException("Built-in preset '${target.name}' cannot be deleted.")
                }
                val updated = current.filterNot { it.id == cleanId }
                val nextActiveId = if (_activeProfile.value.id == cleanId) {
                    ShortDtePresetCatalog.CONFIG9_TIER13_ID
                } else {
                    _activeProfile.value.id
                }
                writePayloadToDisk(updated, nextActiveId)
                applyStateLocked(updated, nextActiveId)
            }.onFailure { if (it is CancellationException) throw it }
        }

    private suspend fun upsertCustomProfileLocked(
        profile: ShortDteStrategyProfile
    ): ShortDteStrategyProfile {
        val cleanId = profile.id.trim()
        require(cleanId.isNotEmpty()) { "Custom profile id cannot be blank." }
        require(cleanId !in BUILT_IN_PROFILE_IDS) {
            "Built-in preset '$cleanId' cannot be overwritten."
        }
        val cleanName = sanitizeProfileName(profile.name)
        require(cleanName.isNotEmpty()) { "Custom profile name cannot be blank." }
        val validatedConfig = profile.config.requireValid()

        val current = _profiles.value
        val existingIdx = current.indexOfFirst { it.id == cleanId }
        if (existingIdx >= 0 && current[existingIdx].isBuiltIn) {
            throw IllegalArgumentException("Built-in preset '$cleanId' cannot be overwritten.")
        }
        if (existingIdx < 0 && current.count { !it.isBuiltIn } >= MAX_CUSTOM_PROFILES) {
            throw IllegalStateException("Maximum of $MAX_CUSTOM_PROFILES custom Short-DTE profiles reached.")
        }

        val normalized = profile.copy(
            id = cleanId,
            name = cleanName,
            isBuiltIn = false,
            updatedAtEpochMillis = nowEpochMsProvider(),
            config = validatedConfig
        )
        val updated = if (existingIdx >= 0) {
            current.toMutableList().apply { set(existingIdx, normalized) }
        } else {
            current + normalized
        }
        val activeId = _activeProfile.value.id
        writePayloadToDisk(updated, activeId)
        applyStateLocked(updated, activeId)
        return normalized
    }

    private suspend fun reloadFromDiskIfNeeded() {
        mutex.withLock {
            ensureLoadedLocked()
        }
    }

    private suspend fun ensureLoadedLocked() {
        if (!loadedFromDisk) {
            val loaded = readPayloadFromDisk()
            loadedFromDisk = true
            applyStateLocked(loaded.profiles, loaded.activeProfileId)
            if (loaded.needsPersist) {
                runCatching {
                    writePayloadToDisk(loaded.profiles, loaded.activeProfileId)
                }.onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    private fun applyStateLocked(
        profiles: List<ShortDteStrategyProfile>,
        activeProfileId: String
    ) {
        _profiles.value = profiles
        _activeProfile.value = resolveActiveProfile(profiles, activeProfileId)
    }

    private suspend fun readPayloadFromDisk(): LoadedStore = withContext(ioDispatcher) {
        val now = nowEpochMsProvider()
        val seededBuiltIns = buildSeededBuiltIns(now)
        val defaultStore = LoadedStore(
            profiles = seededBuiltIns,
            activeProfileId = ShortDtePresetCatalog.CONFIG9_TIER13_ID,
            needsPersist = true
        )
        if (!storageFile.exists() || !storageFile.isFile) {
            return@withContext defaultStore
        }
        val raw = runCatching {
            if (storageFile.length() > MAX_STORE_FILE_BYTES) {
                return@withContext defaultStore
            }
            storageFile.readText(StandardCharsets.UTF_8)
        }.getOrElse { t ->
            if (t is CancellationException) throw t
            return@withContext defaultStore
        }
        if (raw.isBlank()) return@withContext defaultStore

        val parsed = runCatching {
            ShortDteJsonCodec.decodeStorePayload(raw)
        }.getOrElse { t ->
            if (t is CancellationException) throw t
            return@withContext defaultStore
        }

        val parsedBuiltInsById = parsed.profiles
            .filter { it.id in BUILT_IN_PROFILE_IDS }
            .associateBy { it.id }

        val normalizedBuiltIns = seededBuiltIns.map { canonical ->
            val stored = parsedBuiltInsById[canonical.id]
            if (stored != null && stored.updatedAtEpochMillis > 0L) {
                canonical.copy(updatedAtEpochMillis = stored.updatedAtEpochMillis)
            } else {
                canonical
            }
        }

        val validCustomProfiles = parsed.profiles
            .asSequence()
            .filter { it.id.trim().isNotEmpty() && it.id.trim() !in BUILT_IN_PROFILE_IDS }
            .distinctBy { it.id.trim() }
            .mapNotNull { candidate ->
                val cleanId = candidate.id.trim()
                val cleanName = sanitizeProfileName(candidate.name)
                if (cleanName.isEmpty()) return@mapNotNull null
                val validConfig = runCatching { candidate.config.requireValid() }.getOrNull()
                    ?: return@mapNotNull null
                candidate.copy(
                    id = cleanId,
                    name = cleanName,
                    isBuiltIn = false,
                    config = validConfig
                )
            }
            .take(MAX_CUSTOM_PROFILES)
            .toList()

        val combined = normalizedBuiltIns + validCustomProfiles
        val requestedActive = parsed.activeProfileId.trim()
        val resolvedActiveId = if (combined.any { it.id == requestedActive }) {
            requestedActive
        } else {
            ShortDtePresetCatalog.CONFIG9_TIER13_ID
        }

        val hadBuiltInDrift = seededBuiltIns.any { canonical ->
            val stored = parsedBuiltInsById[canonical.id]
            stored == null ||
                !stored.isBuiltIn ||
                stored.name != canonical.name ||
                stored.config != canonical.config
        }
        val activeWasRepaired = resolvedActiveId != requestedActive
        LoadedStore(
            profiles = combined,
            activeProfileId = resolvedActiveId,
            needsPersist = hadBuiltInDrift || activeWasRepaired
        )
    }

    private suspend fun writePayloadToDisk(
        profiles: List<ShortDteStrategyProfile>,
        activeProfileId: String
    ) = withContext(ioDispatcher) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val payload = ShortDteProfileStorePayload(
            schemaVersion = STORE_SCHEMA_VERSION,
            activeProfileId = activeProfileId,
            profiles = profiles
        )
        val encoded = ShortDteJsonCodec.encodeStorePayload(payload)
        val bytes = encoded.toByteArray(StandardCharsets.UTF_8)
        require(bytes.size.toLong() <= MAX_STORE_FILE_BYTES) {
            "Short-DTE profile store exceeds maximum size of $MAX_STORE_FILE_BYTES bytes."
        }
        val tmpFile = File(parent ?: File("."), "${storageFile.name}.tmp")
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    storageFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            if (t is CancellationException) throw t
            throw t
        }
    }

    private fun buildSeededBuiltIns(nowEpochMillis: Long): List<ShortDteStrategyProfile> =
        ShortDtePresetCatalog.defaultSeededProfiles(nowEpochMillis)

    private fun resolveActiveProfile(
        profiles: List<ShortDteStrategyProfile>,
        activeProfileId: String
    ): ShortDteStrategyProfile =
        profiles.firstOrNull { it.id == activeProfileId }
            ?: profiles.firstOrNull { it.id == ShortDtePresetCatalog.CONFIG9_TIER13_ID }
            ?: profiles.first()

    private fun sanitizeProfileName(raw: String): String =
        raw.filter { !it.isISOControl() }
            .trim()
            .take(MAX_PROFILE_NAME_CHARS)
            .trim()

    companion object {
        internal const val STORE_FILE_NAME = "short_dte_strategy_profiles.json"
        private const val STORE_SCHEMA_VERSION = 1
        private const val MAX_STORE_FILE_BYTES = 2L * 1024L * 1024L
        private const val MAX_CUSTOM_PROFILES = 64
        private const val MAX_PROFILE_NAME_CHARS = 80
        private val BUILT_IN_PROFILE_IDS = setOf(
            ShortDtePresetCatalog.CONFIG9_TIER13_ID,
            ShortDtePresetCatalog.BASELINE_DEFAULT_ID
        )
    }
}
