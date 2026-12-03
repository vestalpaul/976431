package com.schwabquant.app.core.quant.analyzer

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

interface LadderOddsProvider {
    suspend fun load(): LadderOddsTable
}

@Singleton
class AssetLadderOddsProvider(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : LadderOddsProvider {

    @Inject
    constructor(
        @ApplicationContext context: Context
    ) : this(
        context = context,
        ioDispatcher = Dispatchers.IO
    )

    @Volatile
    private var cachedTable: LadderOddsTable? = null
    private val loadMutex = Mutex()

    override suspend fun load(): LadderOddsTable {
        cachedTable?.let { return it }
        return loadMutex.withLock {
            cachedTable?.let { return@withLock it }
            val parsed = withContext(ioDispatcher) {
                try {
                    context.assets.open(ASSET_PATH).bufferedReader(Charsets.UTF_8).use { reader ->
                        parseLadderOddsJson(reader.readText())
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    LadderOddsTable(
                        schemaVersion = 1,
                        methodology = "Illustrative reference matrix unavailable",
                        groups = emptyList()
                    )
                }
            }
            if (parsed.groups.isNotEmpty()) {
                cachedTable = parsed
            }
            parsed
        }
    }

    companion object {
        const val ASSET_PATH = "analyzer/ladder_odds_v1.json"
    }
}
