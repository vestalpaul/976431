package com.schwabquant.app.data.repository

import android.content.Context
import com.schwabquant.app.core.quant.shortdte.ShortDteRuntimeJsonCodec
import com.schwabquant.app.core.quant.shortdte.ShortDteRuntimeStorePayload
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Mode-partitioned atomic JSON persistence store for Short-DTE daemon runtime state
 * (`shadowArmed`, open positions, and session risk trackers).
 *
 * Intentionally excludes any `liveArmed` state: LIVE auto-execution leases are strictly
 * RAM-only in `ShortDteLiveLeaseManager`.
 */
@Singleton
class ShortDteRuntimeStore(
    private val storageFile: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    @Inject
    constructor(
        @ApplicationContext context: Context
    ) : this(
        storageFile = File(context.filesDir, STORE_FILE_NAME),
        ioDispatcher = Dispatchers.IO
    )

    private val mutex = Mutex()

    suspend fun load(): ShortDteRuntimeStorePayload = mutex.withLock {
        withContext(ioDispatcher) {
            if (!storageFile.exists() || !storageFile.isFile) {
                return@withContext ShortDteRuntimeStorePayload()
            }
            val length = storageFile.length()
            if (length <= 0L || length > MAX_STORE_FILE_BYTES) {
                return@withContext ShortDteRuntimeStorePayload()
            }
            try {
                val raw = storageFile.readText(StandardCharsets.UTF_8)
                ShortDteRuntimeJsonCodec.decodePayload(raw)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                ShortDteRuntimeStorePayload()
            }
        }
    }

    suspend fun save(payload: ShortDteRuntimeStorePayload): Unit = mutex.withLock {
        withContext(ioDispatcher) {
            val parent = storageFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val encoded = ShortDteRuntimeJsonCodec.encodePayload(payload)
            val bytes = encoded.toByteArray(StandardCharsets.UTF_8)
            require(bytes.size.toLong() <= MAX_STORE_FILE_BYTES) {
                "Short-DTE runtime store exceeds maximum size of $MAX_STORE_FILE_BYTES bytes."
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
    }

    companion object {
        internal const val STORE_FILE_NAME = "short_dte_runtime_state.json"
        internal const val MAX_STORE_FILE_BYTES = 2L * 1024L * 1024L
    }
}
