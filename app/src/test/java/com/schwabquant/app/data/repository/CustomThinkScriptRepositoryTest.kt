package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptLimits
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.charset.StandardCharsets

@OptIn(ExperimentalCoroutinesApi::class)
class CustomThinkScriptRepositoryTest {

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `persists round-trip, toggles enabled, updates overrides, and deletes cleanly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeFile = File(tempDir, "custom_thinkscript_studies.json")
        var clock = 1_700_000_000_000L
        val repo = CustomThinkScriptRepositoryImpl(
            storageFile = storeFile,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { ++clock }
        )
        testScheduler.advanceUntilIdle()
        assertTrue(repo.studies.value.isEmpty())

        val created = repo.upsertStudy(
            CustomThinkScriptStudy(
                id = "script_1",
                name = "EMA Cross",
                sourceCode = "declare upper; input len = 9; plot E = ExpAverage(close, len);",
                isEnabled = true,
                inputOverrides = mapOf("len" to "12")
            )
        ).getOrThrow()

        assertEquals("script_1", created.id)
        assertEquals("EMA Cross", created.name)
        assertEquals(1, repo.studies.value.size)
        assertTrue(storeFile.exists())
        assertFalse(File(tempDir, "custom_thinkscript_studies.json.tmp").exists())

        // Reload from disk in a fresh instance
        val reloaded = CustomThinkScriptRepositoryImpl(
            storageFile = storeFile,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { ++clock }
        )
        testScheduler.advanceUntilIdle()
        assertEquals(1, reloaded.studies.value.size)
        assertEquals(mapOf("len" to "12"), reloaded.studies.value.first().inputOverrides)

        // Toggle & update overrides
        reloaded.setStudyEnabled("script_1", false).getOrThrow()
        assertFalse(reloaded.studies.value.first().isEnabled)

        reloaded.updateInputOverrides("script_1", mapOf("len" to "21")).getOrThrow()
        assertEquals(mapOf("len" to "21"), reloaded.studies.value.first().inputOverrides)

        // Delete
        reloaded.deleteStudy("script_1").getOrThrow()
        assertTrue(reloaded.studies.value.isEmpty())

        val reloadedAfterDelete = CustomThinkScriptRepositoryImpl(
            storageFile = storeFile,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { ++clock }
        )
        testScheduler.advanceUntilIdle()
        assertTrue(reloadedAfterDelete.studies.value.isEmpty())
    }

    @Test
    fun `enforces MAX_SCRIPTS and MAX_SOURCE_CHARS limits`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeFile = File(tempDir, "limits.json")
        val repo = CustomThinkScriptRepositoryImpl(
            storageFile = storeFile,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 1_700_000_000_000L }
        )
        testScheduler.advanceUntilIdle()

        val oversizedSource = "a".repeat(ThinkScriptLimits.MAX_SOURCE_CHARS + 1)
        val oversizedRes = repo.upsertStudy(
            CustomThinkScriptStudy(
                id = "too_big",
                name = "Big",
                sourceCode = oversizedSource
            )
        )
        assertTrue(oversizedRes.isFailure)

        for (i in 1..ThinkScriptLimits.MAX_SCRIPTS) {
            val res = repo.upsertStudy(
                CustomThinkScriptStudy(
                    id = "s_$i",
                    name = "Script $i",
                    sourceCode = "plot P = close;"
                )
            )
            assertTrue(res.isSuccess, "Expected script $i to succeed")
        }
        assertEquals(ThinkScriptLimits.MAX_SCRIPTS, repo.studies.value.size)

        // Updating existing ID still succeeds at cap
        val updateExisting = repo.upsertStudy(
            CustomThinkScriptStudy(
                id = "s_1",
                name = "Script 1 Updated",
                sourceCode = "plot P = open;"
            )
        )
        assertTrue(updateExisting.isSuccess)
        assertEquals(ThinkScriptLimits.MAX_SCRIPTS, repo.studies.value.size)

        // Adding 31st script fails closed
        val overflowRes = repo.upsertStudy(
            CustomThinkScriptStudy(
                id = "s_overflow",
                name = "Overflow",
                sourceCode = "plot P = close;"
            )
        )
        assertTrue(overflowRes.isFailure)
        assertEquals(ThinkScriptLimits.MAX_SCRIPTS, repo.studies.value.size)
    }

    @Test
    fun `corrupt JSON on disk fails closed to empty list without crashing`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val storeFile = File(tempDir, "corrupt.json")
        storeFile.writeText("{not valid json!!!", StandardCharsets.UTF_8)

        val repo = CustomThinkScriptRepositoryImpl(
            storageFile = storeFile,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 1_700_000_000_000L }
        )
        testScheduler.advanceUntilIdle()

        assertTrue(repo.studies.value.isEmpty())
    }
}
