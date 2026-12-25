package io.wutz.apollo.ui.settings

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.VaultItem
import io.wutz.apollo.data.model.VaultSource
import io.wutz.apollo.data.ws.VaultRepository
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsVaultViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private lateinit var mockRepo: VaultRepository

    private val sampleSources =
        listOf(
            VaultSource(
                name = "local",
                displayName = "Hermes vault",
                enabled = true,
                unlocked = true,
                installed = true,
            ),
            VaultSource(
                name = "onepassword",
                displayName = "1Password",
                enabled = true,
                needsUnlock = true,
                unlocked = false,
                installed = true,
            ),
        )

    private val sampleItems =
        listOf(
            VaultItem(id = "item-1", backend = "local", label = "GitHub", identifier = "user@example.com"),
        )

    @Before
    fun setUp() {
        mockRepo = mockk()
        coEvery { mockRepo.getSources() } returns sampleSources
        coEvery { mockRepo.listItems() } returns sampleItems
    }

    @After
    fun tearDown() {
        AuthManager.resetAuthStateForTest()
    }

    @Test
    fun `loadVaultData loads sources and items successfully`() {
        val viewModel = SettingsVaultViewModel(vaultRepo = mockRepo, ioDispatcher = testDispatcher)
        testDispatcher.scheduler.advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
        assertEquals(2, viewModel.uiState.value.sources.size)
        assertEquals(1, viewModel.uiState.value.items.size)
        assertNull(viewModel.uiState.value.errorMessage)
    }

    @Test
    fun `toggleSource updates enabled state and reloads sources`() {
        coEvery { mockRepo.setSourceEnabled("onepassword", false) } returns false
        coEvery { mockRepo.getSources() } returns
            listOf(
                sampleSources[0],
                sampleSources[1].copy(enabled = false),
            )

        val viewModel = SettingsVaultViewModel(vaultRepo = mockRepo, ioDispatcher = testDispatcher)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleSource(sampleSources[1], false)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { mockRepo.setSourceEnabled("onepassword", false) }
        assertFalse(
            viewModel.uiState.value.sources[1]
                .enabled,
        )
    }

    @Test
    fun `unlockSource calls repo and updates state`() {
        coEvery { mockRepo.unlockSource("onepassword", "mypassword") } returns true
        coEvery { mockRepo.getSources() } returns
            listOf(
                sampleSources[0],
                sampleSources[1].copy(unlocked = true),
            )

        val viewModel = SettingsVaultViewModel(vaultRepo = mockRepo, ioDispatcher = testDispatcher)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.showUnlockDialog(sampleSources[1])
        assertEquals(
            "onepassword",
            viewModel.uiState.value.unlockDialogSource
                ?.name,
        )

        viewModel.unlockSource("onepassword", "mypassword")
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { mockRepo.unlockSource("onepassword", "mypassword") }
        assertNull(viewModel.uiState.value.unlockDialogSource)
        assertTrue(
            viewModel.uiState.value.sources[1]
                .unlocked,
        )
        assertEquals(UiText.res(R.string.vault_msg_unlocked, "onepassword"), viewModel.uiState.value.toastMessage)
    }

    @Test
    fun `lockSource locks all and notifies`() {
        coEvery { mockRepo.lockSource(null) } returns true
        coEvery { mockRepo.getSources() } returns sampleSources

        val viewModel = SettingsVaultViewModel(vaultRepo = mockRepo, ioDispatcher = testDispatcher)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.lockSource(null)
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify(exactly = 1) { mockRepo.lockSource(null) }
        assertEquals(UiText.res(R.string.vault_msg_all_locked), viewModel.uiState.value.toastMessage)
    }

    @Test
    fun `a profile switch drops the old profile's vault and loads the new one`() {
        AuthManager.setBaseUrlForTest("http://server/")
        AuthManager.setActiveProfileId("work")
        val viewModel = SettingsVaultViewModel(vaultRepo = mockRepo, ioDispatcher = testDispatcher)
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(sampleItems, viewModel.uiState.value.items)
        viewModel.refreshForCurrentScope()
        testDispatcher.scheduler.advanceUntilIdle()
        coVerify(exactly = 1) { mockRepo.getSources() }

        // A slow answer for the old profile is still on its way when the profile is switched.
        val gate = CompletableDeferred<Unit>()
        coEvery { mockRepo.lockSource(null) } coAnswers {
            gate.await()
            true
        }
        viewModel.lockSource(null)
        testDispatcher.scheduler.advanceUntilIdle()
        AuthManager.setActiveProfileId("home")
        val homeItems = listOf(VaultItem(id = "item-2", backend = "local", label = "Bank", identifier = "me"))
        coEvery { mockRepo.listItems() } returns homeItems
        viewModel.refreshForCurrentScope()
        assertTrue(
            viewModel.uiState.value.items
                .isEmpty(),
        )
        testDispatcher.scheduler.advanceUntilIdle()
        gate.complete(Unit)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(homeItems, viewModel.uiState.value.items)
        assertNull(viewModel.uiState.value.toastMessage)
    }
}
