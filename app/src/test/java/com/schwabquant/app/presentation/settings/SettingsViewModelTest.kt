package com.schwabquant.app.presentation.settings

import app.cash.turbine.test
import com.schwabquant.app.core.quant.ChartTimezoneCatalog
import com.schwabquant.app.core.security.BiometricGate
import com.schwabquant.app.core.security.BiometricHardwareStatus
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.repository.AuthRepository
import com.schwabquant.app.domain.repository.AuthSessionState
import com.schwabquant.app.presentation.theme.AppThemeType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `chartTimezone defaults to Device Local and updates reactively when selected or reset`() = runTest {
        val chartTimezoneFlow = MutableStateFlow(ChartTimezoneCatalog.SYSTEM_DEFAULT_TIMEZONE_ID)
        val preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { selectedTheme } returns MutableStateFlow(AppThemeType.OLED_NIGHT)
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
            every { antiStopHuntDelaySeconds } returns MutableStateFlow(15)
            every { chartTimezoneId } returns chartTimezoneFlow
            coEvery { setChartTimezoneId(any()) } coAnswers {
                chartTimezoneFlow.value = firstArg<String>().trim()
            }
        }
        val authRepository = mockk<AuthRepository>(relaxed = true) {
            every { observeAuthState() } returns MutableStateFlow(AuthSessionState())
        }
        val biometricGate = mockk<BiometricGate>(relaxed = true) {
            every { getHardwareStatus() } returns BiometricHardwareStatus.READY
        }
        val credentialVault = mockk<CredentialVault>(relaxed = true) {
            coEvery { getFinnhubMaskedSuffix() } returns null
        }

        val viewModel = SettingsViewModel(
            preferences = preferences,
            authRepository = authRepository,
            biometricGate = biometricGate,
            credentialVault = credentialVault
        )

        viewModel.uiState.test {
            val initial = awaitItem()
            assertTrue(initial.chartTimezone.isSystemDefault)
            assertEquals(ExecutionMode.SHADOW, initial.executionMode)

            viewModel.selectChartTimezone("America/New_York")
            val updatedEt = expectMostRecentItem()
            assertFalse(updatedEt.chartTimezone.isSystemDefault)
            assertEquals("America/New_York", updatedEt.chartTimezone.ianaId)
            assertTrue(updatedEt.statusMessage.orEmpty().contains("Market Time"))

            viewModel.selectChartTimezone("")
            val restoredLocal = expectMostRecentItem()
            assertTrue(restoredLocal.chartTimezone.isSystemDefault)

            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 1) { preferences.setChartTimezoneId("America/New_York") }
        coVerify(exactly = 1) { preferences.setChartTimezoneId("") }
    }

    @Test
    fun `finnhub API key save and clear encrypt via CredentialVault without leaking plaintext into state`() = runTest {
        val preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { selectedTheme } returns MutableStateFlow(AppThemeType.OLED_NIGHT)
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
            every { antiStopHuntDelaySeconds } returns MutableStateFlow(15)
            every { chartTimezoneId } returns MutableStateFlow(ChartTimezoneCatalog.SYSTEM_DEFAULT_TIMEZONE_ID)
        }
        val authRepository = mockk<AuthRepository>(relaxed = true) {
            every { observeAuthState() } returns MutableStateFlow(AuthSessionState())
        }
        val biometricGate = mockk<BiometricGate>(relaxed = true) {
            every { getHardwareStatus() } returns BiometricHardwareStatus.READY
        }
        var storedKey: String? = null
        val credentialVault = mockk<CredentialVault>(relaxed = true) {
            coEvery { saveFinnhubApiKey(any()) } coAnswers {
                storedKey = firstArg<String>().trim()
            }
            coEvery { clearFinnhubApiKey() } coAnswers {
                storedKey = null
            }
            coEvery { getFinnhubMaskedSuffix() } coAnswers {
                storedKey?.let { CredentialVault.maskFinnhubKey(it) }
            }
        }

        val viewModel = SettingsViewModel(
            preferences = preferences,
            authRepository = authRepository,
            biometricGate = biometricGate,
            credentialVault = credentialVault
        )

        val secretKey = "finnhub_super_secret_9876"
        viewModel.uiState.test {
            val initial = awaitItem()
            assertFalse(initial.hasFinnhubApiKey)
            assertNull(initial.finnhubMaskedKey)

            viewModel.saveFinnhubApiKey("  $secretKey  ")
            val saved = expectMostRecentItem()
            assertTrue(saved.hasFinnhubApiKey)
            assertEquals("••••9876", saved.finnhubMaskedKey)
            assertFalse(saved.toString().contains(secretKey))

            viewModel.clearFinnhubApiKey()
            val cleared = expectMostRecentItem()
            assertFalse(cleared.hasFinnhubApiKey)
            assertNull(cleared.finnhubMaskedKey)

            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 1) { credentialVault.saveFinnhubApiKey(secretKey) }
        coVerify(exactly = 1) { credentialVault.clearFinnhubApiKey() }
    }
}
