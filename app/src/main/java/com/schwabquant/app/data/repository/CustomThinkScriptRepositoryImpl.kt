package com.schwabquant.app.data.repository

import android.content.Context
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStorePayload
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptLimits
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import com.schwabquant.app.domain.repository.CustomThinkScriptRepository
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
import kotlinx.serialization.json.Json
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
class CustomThinkScriptRepositoryImpl(
    private val storageFile: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis
) : CustomThinkScriptRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context
    ) : this(
        storageFile = File(context.filesDir, STORE_FILE_NAME),
        ioDispatcher = Dispatchers.IO,
        nowEpochMsProvider = System::currentTimeMillis
    )

    private val mutex = Mutex()
    private val initScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private var loadedFromDisk = false
    private val _studies = MutableStateFlow<List<CustomThinkScriptStudy>>(emptyList())
    override val studies: StateFlow<List<CustomThinkScriptStudy>> = _studies.asStateFlow()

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
            _studies.value = loaded
        }
    }

    override suspend fun upsertStudy(study: CustomThinkScriptStudy): Result<CustomThinkScriptStudy> =
        mutex.withLock {
            runCatching {
                ensureLoadedLocked()
                if (study.sourceCode.length > ThinkScriptLimits.MAX_SOURCE_CHARS) {
                    throw IllegalArgumentException(
                        "Script exceeds maximum size of ${ThinkScriptLimits.MAX_SOURCE_CHARS} characters."
                    )
                }
                val cleanName = ThinkScriptSanitizer.sanitizeDisplayText(
                    study.name,
                    ThinkScriptLimits.MAX_SCRIPT_NAME_CHARS
                ).ifBlank { "Custom Study" }
                val cleanId = study.id.trim().ifBlank { "ts_${UUID.randomUUID()}" }
                val current = _studies.value
                val existingIdx = current.indexOfFirst { it.id == cleanId }
                if (existingIdx < 0 && current.size >= ThinkScriptLimits.MAX_SCRIPTS) {
                    throw IllegalStateException(
                        "Maximum of ${ThinkScriptLimits.MAX_SCRIPTS} custom scripts reached."
                    )
                }
                val normalized = study.copy(
                    id = cleanId,
                    name = cleanName,
                    updatedAtEpochMillis = nowEpochMsProvider()
                )
                val updated = if (existingIdx >= 0) {
                    current.toMutableList().apply { set(existingIdx, normalized) }
                } else {
                    current + normalized
                }
                writePayloadToDisk(updated)
                _studies.value = updated
                normalized
            }.onFailure { if (it is CancellationException) throw it }
        }

    override suspend fun setStudyEnabled(id: String, enabled: Boolean): Result<Unit> =
        mutex.withLock {
            runCatching {
                ensureLoadedLocked()
                val current = _studies.value
                val idx = current.indexOfFirst { it.id == id }
                if (idx < 0) {
                    throw IllegalArgumentException("Custom script not found.")
                }
                if (current[idx].isEnabled == enabled) return@runCatching
                val updated = current.toMutableList().apply {
                    set(idx, current[idx].copy(isEnabled = enabled, updatedAtEpochMillis = nowEpochMsProvider()))
                }
                writePayloadToDisk(updated)
                _studies.value = updated
            }.onFailure { if (it is CancellationException) throw it }
        }

    override suspend fun updateInputOverrides(
        id: String,
        overrides: Map<String, String>
    ): Result<Unit> = mutex.withLock {
        runCatching {
            ensureLoadedLocked()
            val current = _studies.value
            val idx = current.indexOfFirst { it.id == id }
            if (idx < 0) {
                throw IllegalArgumentException("Custom script not found.")
            }
            val updated = current.toMutableList().apply {
                set(
                    idx,
                    current[idx].copy(
                        inputOverrides = overrides,
                        updatedAtEpochMillis = nowEpochMsProvider()
                    )
                )
            }
            writePayloadToDisk(updated)
            _studies.value = updated
        }.onFailure { if (it is CancellationException) throw it }
    }

    override suspend fun deleteStudy(id: String): Result<Unit> =
        mutex.withLock {
            runCatching {
                ensureLoadedLocked()
                val current = _studies.value
                val updated = current.filterNot { it.id == id }
                if (updated.size != current.size) {
                    writePayloadToDisk(updated)
                    _studies.value = updated
                }
            }.onFailure { if (it is CancellationException) throw it }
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
            _studies.value = loaded
        }
    }

    private suspend fun readPayloadFromDisk(): List<CustomThinkScriptStudy> = withContext(ioDispatcher) {
        if (!storageFile.exists() || !storageFile.isFile) {
            return@withContext emptyList()
        }
        val raw = runCatching {
            if (storageFile.length() > MAX_STORE_FILE_BYTES) {
                return@withContext emptyList()
            }
            storageFile.readText(StandardCharsets.UTF_8)
        }.getOrElse { t ->
            if (t is CancellationException) throw t
            return@withContext emptyList()
        }
        if (raw.isBlank()) return@withContext emptyList()
        val parsed = runCatching {
            jsonCodec.decodeFromString(CustomThinkScriptStorePayload.serializer(), raw)
        }.getOrNull() ?: return@withContext emptyList()

        parsed.studies
            .asSequence()
            .filter { it.id.isNotBlank() && it.sourceCode.length <= ThinkScriptLimits.MAX_SOURCE_CHARS }
            .distinctBy { it.id }
            .take(ThinkScriptLimits.MAX_SCRIPTS)
            .map { study ->
                study.copy(
                    name = ThinkScriptSanitizer.sanitizeDisplayText(
                        study.name,
                        ThinkScriptLimits.MAX_SCRIPT_NAME_CHARS
                    ).ifBlank { "Custom Study" }
                )
            }
            .toList()
    }

    private suspend fun writePayloadToDisk(studies: List<CustomThinkScriptStudy>) = withContext(ioDispatcher) {
        val parent = storageFile.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val payload = CustomThinkScriptStorePayload(
            schemaVersion = 1,
            studies = studies.take(ThinkScriptLimits.MAX_SCRIPTS)
        )
        val encoded = jsonCodec.encodeToString(CustomThinkScriptStorePayload.serializer(), payload)
        val tmpFile = File(parent ?: File("."), "${storageFile.name}.tmp")
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(encoded.toByteArray(StandardCharsets.UTF_8))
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
            throw t
        }
    }

    companion object {
        internal const val STORE_FILE_NAME = "custom_thinkscript_studies.json"
        private const val MAX_STORE_FILE_BYTES = 2L * 1024L * 1024L
    }
}
