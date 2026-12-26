package io.wutz.apollo.ui.connectors

import androidx.lifecycle.viewModelScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.wutz.apollo.R
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.AccountConnectorResult
import io.wutz.apollo.data.model.ConnectorAccount
import io.wutz.apollo.data.model.ConnectorCatalogEntry
import io.wutz.apollo.data.model.ConnectorError
import io.wutz.apollo.data.model.ConnectorListResult
import io.wutz.apollo.data.model.ConnectorPolicy
import io.wutz.apollo.data.ws.AccountConnectorRepository
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Issue #41: naming connector accounts and the fallbacks for gateways older than Hermes v0.22.0. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountConnectorsAliasViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val repo = mockk<AccountConnectorRepository>()
    private val scopes = MutableStateFlow<DataScope?>(DataScope("server", "http://host", "work", 1))
    private val events = MutableSharedFlow<WsEvent>()
    private lateinit var vm: AccountConnectorsViewModel
    private val policy = ConnectorPolicy("effective", "unrestricted", emptyList(), emptyList(), emptyMap())

    private fun account(
        id: String = "conn-1",
        alias: String? = null,
        reportsDisabled: Boolean = true,
    ) = ConnectorAccount(
        connectionId = id,
        connector = "drive",
        status = "active",
        statusReason = null,
        label = "me@example.com",
        alias = alias,
        active = true,
        createdAt = "2026-12-01T00:00:00Z",
        updatedAt = "2026-12-01T00:00:00Z",
        reportsDisabled = reportsDisabled,
    )

    @Before fun setup() {
        Dispatchers.setMain(dispatcher)
        coEvery { repo.listConnectors() } returns ConnectorListResult.Success(true, emptyList())
        coEvery { repo.catalog() } returns
            AccountConnectorResult.Success(listOf(ConnectorCatalogEntry("drive", "Google Drive", "Files", "storage")))
        coEvery { repo.accounts() } returns AccountConnectorResult.Success(listOf(account(), account("conn-2")))
        coEvery { repo.policy() } returns
            AccountConnectorResult.Success(policy.copy(member = policy.copy(revision = "member")))
        vm = AccountConnectorsViewModel(repo, scopes, { scopes.value }, events)
    }

    @After fun teardown() {
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test fun `rename normalizes the alias, replaces the row and confirms naming support`() =
        runTest(dispatcher) {
            advanceUntilIdle()
            coEvery { repo.rename("conn-1", "work-1") } returns
                AccountConnectorResult.Success(account(alias = "work-1"))

            vm.rename("conn-1", "  Work-1 ")
            advanceUntilIdle()

            assertEquals(
                listOf("work-1", null),
                vm.state.value.accounts
                    .map { it.alias },
            )
            assertNull(vm.state.value.error)
            assertFalse(vm.state.value.busy)
            assertTrue(vm.state.value.renameConfirmed)
            coVerify(exactly = 1) { repo.rename("conn-1", "work-1") }
        }

    @Test fun `rename with an invalid alias never reaches the gateway`() =
        runTest(dispatcher) {
            advanceUntilIdle()

            vm.rename("conn-1", "not valid")
            advanceUntilIdle()
            vm.rename("conn-1", "   ")
            advanceUntilIdle()

            assertEquals(UiText.res(R.string.account_connectors_alias_invalid), vm.state.value.error)
            coVerify(exactly = 0) { repo.rename(any(), any()) }
        }

    @Test fun `method-not-found hides rename and explains why`() =
        runTest(dispatcher) {
            advanceUntilIdle()
            coEvery { repo.rename(any(), any()) } returns
                AccountConnectorResult.Failure(ConnectorError.UnsupportedBackend())

            vm.rename("conn-1", "work")
            advanceUntilIdle()

            assertTrue(vm.state.value.renameUnsupported)
            assertFalse(vm.state.value.aliasOnConnectAvailable)
            assertEquals(UiText.res(R.string.account_connectors_rename_unsupported), vm.state.value.error)
            assertEquals(
                listOf(null, null),
                vm.state.value.accounts
                    .map { it.alias },
            )
        }

    @Test fun `another rename failure keeps the control and shows the gateway message`() =
        runTest(dispatcher) {
            advanceUntilIdle()
            coEvery { repo.rename(any(), any()) } returns
                AccountConnectorResult.Failure(ConnectorError.RequestFailed())

            vm.rename("conn-1", "work")
            advanceUntilIdle()

            assertFalse(vm.state.value.renameUnsupported)
            assertEquals(UiText.res(R.string.session_integrations_err_request_failed), vm.state.value.error)
            assertFalse(vm.state.value.busy)
        }

    @Test fun `a taken name is explained in the app language for rename and connect`() =
        runTest(dispatcher) {
            advanceUntilIdle()
            coEvery { repo.rename(any(), any()) } returns AccountConnectorResult.Failure(ConnectorError.AliasTaken())
            coEvery { repo.connect(any(), any(), any()) } returns
                AccountConnectorResult.Failure(ConnectorError.AliasTaken())

            vm.rename("conn-1", "work")
            advanceUntilIdle()
            assertEquals(UiText.res(R.string.account_connectors_alias_taken), vm.state.value.error)
            assertFalse(vm.state.value.renameUnsupported)

            vm.connect("gmail", alias = "work")
            advanceUntilIdle()
            assertEquals(UiText.res(R.string.account_connectors_alias_taken), vm.state.value.error)
        }

    @Test fun `the alias field on connect appears only for gateways that proved to be v0_22_0 or newer`() =
        runTest(dispatcher) {
            coEvery { repo.accounts() } returns
                AccountConnectorResult.Success(listOf(account(reportsDisabled = false)))
            advanceUntilIdle()
            assertFalse("rows without the disabled key", vm.state.value.aliasOnConnectAvailable)

            coEvery { repo.accounts() } returns AccountConnectorResult.Success(listOf(account()))
            vm.refresh()
            advanceUntilIdle()
            assertTrue("rows with the disabled key", vm.state.value.aliasOnConnectAvailable)

            coEvery { repo.accounts() } returns AccountConnectorResult.Success(emptyList())
            vm.refresh()
            advanceUntilIdle()
            assertFalse("no accounts, nothing known yet", vm.state.value.aliasOnConnectAvailable)
        }

    @Test fun `a successful rename also unlocks the alias on connect`() =
        runTest(dispatcher) {
            coEvery { repo.accounts() } returns
                AccountConnectorResult.Success(listOf(account(reportsDisabled = false)))
            advanceUntilIdle()
            coEvery { repo.rename("conn-1", "work") } returns
                AccountConnectorResult.Success(account(alias = "work", reportsDisabled = false))

            vm.rename("conn-1", "work")
            advanceUntilIdle()

            assertTrue(vm.state.value.aliasOnConnectAvailable)
        }

    @Test fun `connect passes a normalized alias, and nothing for a blank one`() =
        runTest(dispatcher) {
            advanceUntilIdle()
            coEvery { repo.connect(any(), any(), any()) } returns
                AccountConnectorResult.Failure(ConnectorError.RequestFailed())

            vm.connect("drive", alias = " Work ")
            advanceUntilIdle()
            vm.connect("drive", alias = "  ")
            advanceUntilIdle()
            vm.connect("drive")
            advanceUntilIdle()

            coVerify(exactly = 1) { repo.connect(listOf("drive"), false, "work") }
            coVerify(exactly = 2) { repo.connect(listOf("drive"), false, null) }
        }

    @Test fun `connect with an invalid alias never reaches the gateway`() =
        runTest(dispatcher) {
            advanceUntilIdle()
            vm.connect("drive", alias = "no way!")
            advanceUntilIdle()
            coVerify(exactly = 0) { repo.connect(any(), any(), any()) }
            assertEquals(UiText.res(R.string.account_connectors_alias_invalid), vm.state.value.error)
        }

    @Test fun `a new scope forgets what was learned about the old gateway`() =
        runTest(dispatcher) {
            advanceUntilIdle()
            coEvery { repo.rename(any(), any()) } returns
                AccountConnectorResult.Failure(ConnectorError.UnsupportedBackend())
            vm.rename("conn-1", "work")
            advanceUntilIdle()
            assertTrue(vm.state.value.renameUnsupported)

            scopes.value = DataScope("server", "http://other", "work", 2)
            advanceUntilIdle()

            assertFalse(vm.state.value.renameUnsupported)
        }
}
