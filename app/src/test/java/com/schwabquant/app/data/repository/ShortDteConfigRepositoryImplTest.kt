package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Path

@OptIn(ExperimentalCoroutinesApi::class)
class ShortDteConfigRepositoryImplTest {

    @TempDir
    lateinit var tempDir: Path

    private fun storeFile(name: String = "short_dte_strategy_profiles.json"): File =
        tempDir.resolve(name).toFile()

    @Test
    fun `fresh store seeds config9_tier13 active and baseline_default built-ins and writes file to disk`() = runTest {
        val file = storeFile("fresh.json")
        val now = 1_795_120_000_000L
        val repo = ShortDteConfigRepositoryImpl(
            storageFile = file,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
            nowEpochMsProvider = { now }
        )

        repo.reloadFromDisk()

        val profiles = repo.profiles.value
        assertEquals(2, profiles.size)
        assertTrue(profiles.any { it.id == ShortDtePresetCatalog.CONFIG9_TIER13_ID && it.isBuiltIn })
        assertTrue(profiles.any { it.id == ShortDtePresetCatalog.BASELINE_DEFAULT_ID && it.isBuiltIn })
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13_ID, repo.activeProfile.value.id)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13, repo.activeProfile.value.config)
        assertTrue(file.exists() && file.length() > 0L)
    }

    @Test
    fun `setActiveProfile persists across fresh repository instance and rejects unknown id`() = runTest {
        val file = storeFile("active_persist.json")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo1 = ShortDteConfigRepositoryImpl(
            storageFile = file,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 1000L }
        )
        repo1.reloadFromDisk()

        assertTrue(repo1.setActiveProfile("non_existent_id").isFailure)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13_ID, repo1.activeProfile.value.id)

        val switched = repo1.setActiveProfile(ShortDtePresetCatalog.BASELINE_DEFAULT_ID).getOrThrow()
        assertEquals(ShortDtePresetCatalog.BASELINE_DEFAULT_ID, switched.id)
        assertEquals(ShortDtePresetCatalog.BASELINE_DEFAULT_ID, repo1.activeProfile.value.id)

        val repo2 = ShortDteConfigRepositoryImpl(
            storageFile = file,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 2000L }
        )
        repo2.reloadFromDisk()

        assertEquals(ShortDtePresetCatalog.BASELINE_DEFAULT_ID, repo2.activeProfile.value.id)
        assertEquals(ShortDtePresetCatalog.BASELINE_DEFAULT, repo2.activeProfile.value.config)
    }

    @Test
    fun `upsertCustomProfile validates config rejects blank or built-in ids forces isBuiltIn false and persists`() = runTest {
        val file = storeFile("upsert_custom.json")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var clock = 10_000L
        val repo1 = ShortDteConfigRepositoryImpl(
            storageFile = file,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { clock }
        )
        repo1.reloadFromDisk()

        // Valid custom profile even if caller sets isBuiltIn = true -> forced to false
        val saved = repo1.upsertCustomProfile(
            ShortDteStrategyProfile(
                id = "desk_alpha",
                name = "Desk Alpha 1-DTE",
                isBuiltIn = true,
                config = ShortDtePresetCatalog.BASELINE_DEFAULT
            )
        ).getOrThrow()
        assertEquals("desk_alpha", saved.id)
        assertEquals("Desk Alpha 1-DTE", saved.name)
        assertFalse(saved.isBuiltIn)
        assertEquals(10_000L, saved.updatedAtEpochMillis)

        // Activate custom profile and update it -> activeProfile reflects updated name/config
        repo1.setActiveProfile("desk_alpha").getOrThrow()
        clock = 20_000L
        val updated = repo1.upsertCustomProfile(
            ShortDteStrategyProfile(
                id = "desk_alpha",
                name = "Desk Alpha Upgraded",
                isBuiltIn = false,
                config = ShortDtePresetCatalog.CONFIG9_TIER13
            )
        ).getOrThrow()
        assertEquals("Desk Alpha Upgraded", repo1.activeProfile.value.name)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13, repo1.activeProfile.value.config)
        assertEquals(20_000L, updated.updatedAtEpochMillis)

        // Reject blank id, blank name, built-in id overwrite, and invalid config
        assertTrue(
            repo1.upsertCustomProfile(
                ShortDteStrategyProfile(id = "   ", name = "Bad", config = ShortDtePresetCatalog.CONFIG9_TIER13)
            ).isFailure
        )
        assertTrue(
            repo1.upsertCustomProfile(
                ShortDteStrategyProfile(id = "custom_2", name = "  \n ", config = ShortDtePresetCatalog.CONFIG9_TIER13)
            ).isFailure
        )
        assertTrue(
            repo1.upsertCustomProfile(
                ShortDteStrategyProfile(
                    id = ShortDtePresetCatalog.CONFIG9_TIER13_ID,
                    name = "Hijack",
                    config = ShortDtePresetCatalog.BASELINE_DEFAULT
                )
            ).isFailure
        )
        val invalidConfig = mockk<InstitutionalShortDteConfig>()
        every { invalidConfig.requireValid() } throws IllegalArgumentException("invalid delta bounds")
        assertTrue(
            repo1.upsertCustomProfile(
                ShortDteStrategyProfile(id = "bad_cfg", name = "Bad Config", config = invalidConfig)
            ).isFailure
        )
        assertTrue(repo1.profiles.value.none { it.id == "bad_cfg" })

        // Verify disk persistence across a fresh repository instance
        val repo2 = ShortDteConfigRepositoryImpl(
            storageFile = file,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 30_000L }
        )
        repo2.reloadFromDisk()
        assertEquals(3, repo2.profiles.value.size)
        assertEquals("desk_alpha", repo2.activeProfile.value.id)
        assertEquals("Desk Alpha Upgraded", repo2.activeProfile.value.name)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13, repo2.activeProfile.value.config)
    }

    @Test
    fun `exportProfileJson and importProfileJson round-trip cleanly and reject malformed or built-in imports`() = runTest {
        val file = storeFile("import_export.json")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo = ShortDteConfigRepositoryImpl(
            storageFile = file,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 50_000L }
        )
        repo.reloadFromDisk()

        val exportedJson = repo.exportProfileJson(ShortDtePresetCatalog.CONFIG9_TIER13_ID).getOrThrow()
        assertTrue(exportedJson.isNotBlank())

        val importedExplicit = repo.importProfileJson(
            name = "Imported Tier 1/3",
            rawConfigJson = exportedJson,
            id = "imported_c9"
        ).getOrThrow()
        assertEquals("imported_c9", importedExplicit.id)
        assertEquals("Imported Tier 1/3", importedExplicit.name)
        assertFalse(importedExplicit.isBuiltIn)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13, importedExplicit.config)

        val importedAutoId = repo.importProfileJson(
            name = "Auto ID Import",
            rawConfigJson = exportedJson
        ).getOrThrow()
        assertTrue(importedAutoId.id.isNotBlank())
        assertFalse(importedAutoId.isBuiltIn)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13, importedAutoId.config)

        // Invalid JSON, wrong root type, blank inputs, built-in id overwrite, and unknown export id fail
        assertTrue(repo.importProfileJson("Broken", "{not valid json").isFailure)
        assertTrue(repo.importProfileJson("WrongType", "[]").isFailure)
        assertTrue(repo.importProfileJson("BlankJson", "   ").isFailure)
        assertTrue(repo.importProfileJson("   ", exportedJson).isFailure)
        assertTrue(
            repo.importProfileJson(
                name = "Overwrite BuiltIn",
                rawConfigJson = exportedJson,
                id = ShortDtePresetCatalog.BASELINE_DEFAULT_ID
            ).isFailure
        )
        assertTrue(repo.exportProfileJson("unknown_profile").isFailure)
    }

    @Test
    fun `deleteCustomProfile rejects built-in presets and falls back active profile to config9_tier13`() = runTest {
        val file = storeFile("delete_profile.json")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val repo1 = ShortDteConfigRepositoryImpl(
            storageFile = file,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 60_000L }
        )
        repo1.reloadFromDisk()

        assertTrue(repo1.deleteCustomProfile(ShortDtePresetCatalog.CONFIG9_TIER13_ID).isFailure)
        assertTrue(repo1.deleteCustomProfile(ShortDtePresetCatalog.BASELINE_DEFAULT_ID).isFailure)
        assertTrue(repo1.deleteCustomProfile("missing_id").isFailure)

        repo1.upsertCustomProfile(
            ShortDteStrategyProfile(
                id = "temp_custom",
                name = "Temp Custom",
                config = ShortDtePresetCatalog.BASELINE_DEFAULT
            )
        ).getOrThrow()
        repo1.setActiveProfile("temp_custom").getOrThrow()
        assertEquals("temp_custom", repo1.activeProfile.value.id)

        assertTrue(repo1.deleteCustomProfile("temp_custom").isSuccess)
        assertTrue(repo1.profiles.value.none { it.id == "temp_custom" })
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13_ID, repo1.activeProfile.value.id)

        val repo2 = ShortDteConfigRepositoryImpl(
            storageFile = file,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 70_000L }
        )
        repo2.reloadFromDisk()
        assertEquals(2, repo2.profiles.value.size)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13_ID, repo2.activeProfile.value.id)
    }

    @Test
    fun `resetBuiltInPresets restores canonical built-ins while preserving custom profiles`() = runTest {
        val file = storeFile("reset_builtins.json")
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var clock = 100_000L
        val repo1 = ShortDteConfigRepositoryImpl(
            storageFile = file,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { clock }
        )
        repo1.reloadFromDisk()

        repo1.upsertCustomProfile(
            ShortDteStrategyProfile(
                id = "keep_me",
                name = "Keep Custom",
                config = ShortDtePresetCatalog.BASELINE_DEFAULT
            )
        ).getOrThrow()
        repo1.setActiveProfile("keep_me").getOrThrow()

        clock = 200_000L
        assertTrue(repo1.resetBuiltInPresets().isSuccess)

        val profiles = repo1.profiles.value
        assertEquals(3, profiles.size)
        assertEquals("keep_me", repo1.activeProfile.value.id)
        val config9 = profiles.first { it.id == ShortDtePresetCatalog.CONFIG9_TIER13_ID }
        val baseline = profiles.first { it.id == ShortDtePresetCatalog.BASELINE_DEFAULT_ID }
        assertTrue(config9.isBuiltIn)
        assertTrue(baseline.isBuiltIn)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13, config9.config)
        assertEquals(ShortDtePresetCatalog.BASELINE_DEFAULT, baseline.config)
        assertEquals(200_000L, config9.updatedAtEpochMillis)
        assertEquals(200_000L, baseline.updatedAtEpochMillis)
    }

    @Test
    fun `recovers cleanly from corrupt JSON and oversized greater than 2MB store file`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)

        // 1. Corrupt JSON recovery
        val corruptFile = storeFile("corrupt.json")
        corruptFile.writeText("{{{not valid json!!!", StandardCharsets.UTF_8)
        val corruptRepo = ShortDteConfigRepositoryImpl(
            storageFile = corruptFile,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 300_000L }
        )
        corruptRepo.reloadFromDisk()
        assertEquals(2, corruptRepo.profiles.value.size)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13_ID, corruptRepo.activeProfile.value.id)
        assertTrue(corruptFile.readText(StandardCharsets.UTF_8).contains(ShortDtePresetCatalog.CONFIG9_TIER13_ID))

        // 2. Oversized (> 2 MB) file recovery
        val oversizedFile = storeFile("oversized.json")
        val oversizedBytes = ByteArray(2 * 1024 * 1024 + 64) { 'A'.code.toByte() }
        oversizedFile.writeBytes(oversizedBytes)
        assertTrue(oversizedFile.length() > 2L * 1024L * 1024L)

        val oversizedRepo = ShortDteConfigRepositoryImpl(
            storageFile = oversizedFile,
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { 400_000L }
        )
        oversizedRepo.reloadFromDisk()
        assertEquals(2, oversizedRepo.profiles.value.size)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13_ID, oversizedRepo.activeProfile.value.id)
        assertTrue(oversizedFile.length() < 2L * 1024L * 1024L)
    }
}
