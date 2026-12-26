package io.wutz.apollo.ui.billing

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.SubscriptionResumeResponse
import io.wutz.apollo.data.model.SubscriptionStateResponse
import io.wutz.apollo.data.model.UsageBarsResponse
import io.wutz.apollo.data.ws.BillingRepository
import io.wutz.apollo.data.ws.HermesWsClient
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BillingViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val dispatcher = mainDispatcherRule.dispatcher
    private val subscription = SubscriptionStateResponse(ok = true, org_name = "Acme")
    private val usage = UsageBarsResponse(ok = true, status = "active")

    private val serverA = DataScope(connectionProfileId = "a", baseUrl = "http://a:9119", activeProfileId = "default")
    private val serverB = DataScope(connectionProfileId = "b", baseUrl = "http://b:9119", activeProfileId = "default")
    private var scope = serverA

    @Before
    fun setUp() {
        mockkObject(BillingRepository, AuthManager)
        every { AuthManager.currentDataScope() } answers { scope }
        coEvery { BillingRepository.getSubscriptionState() } returns subscription
        coEvery { BillingRepository.getUsageBars() } returns usage
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    private fun loaded(): BillingViewModel =
        BillingViewModel().also {
            it.load()
            dispatcher.scheduler.advanceUntilIdle()
        }

    @Test
    fun `load shows the plan and usage`() {
        val state = loaded().uiState.value

        assertFalse(state.isLoading)
        assertEquals(subscription, state.subscription)
        assertEquals(usage, state.usage)
        assertFalse(state.featureUnavailable)
        assertNull(state.errorMessage)
    }

    @Test
    fun `a backend without the billing RPCs is reported as unavailable`() {
        coEvery { BillingRepository.getSubscriptionState() } throws
            HermesWsClient.HermesRpcException("Method not found", code = -32601)
        coEvery { BillingRepository.getUsageBars() } throws
            HermesWsClient.HermesRpcException("Method not found", code = -32601)

        val state = loaded().uiState.value

        assertTrue(state.featureUnavailable)
        assertNull(state.subscription)
        assertEquals(UiText.raw("Method not found"), state.errorMessage)
    }

    @Test
    fun `a refused subscription state shows the server reason`() {
        coEvery { BillingRepository.getSubscriptionState() } returns
            SubscriptionStateResponse(ok = false, error = "Not logged in to the portal")

        val state = loaded().uiState.value

        assertTrue(state.featureUnavailable)
        // The response is kept; the error only shows when there is no subscription at all.
        assertEquals(false, state.subscription?.ok)
        assertNull(state.errorMessage)
    }

    @Test
    fun `missing data and failures without a message get localized texts`() {
        coEvery { BillingRepository.getSubscriptionState() } returns null
        assertEquals(UiText.res(R.string.billing_msg_no_data), loaded().uiState.value.errorMessage)

        coEvery { BillingRepository.getSubscriptionState() } throws IllegalStateException()
        assertEquals(
            UiText.res(R.string.billing_msg_load_subscription_failed),
            loaded().uiState.value.errorMessage,
        )
    }

    @Test
    fun `usage problems do not hide the plan`() {
        coEvery { BillingRepository.getUsageBars() } throws
            HermesWsClient.HermesRpcException("Method not found", code = -32601)

        val state = loaded().uiState.value

        assertEquals(subscription, state.subscription)
        assertNull(state.usage)
        assertFalse(state.featureUnavailable)
        assertNull(state.errorMessage)
    }

    @Test
    fun `the plan is loaded once per server and reloaded after a switch`() {
        val vm = BillingViewModel()
        vm.loadForCurrentScope()
        settle()
        vm.loadForCurrentScope()
        settle()
        coVerify(exactly = 1) { BillingRepository.getSubscriptionState() }
        assertEquals(subscription, vm.uiState.value.subscription)

        scope = serverB
        coEvery { BillingRepository.getSubscriptionState() } throws IllegalStateException("offline")
        coEvery { BillingRepository.getUsageBars() } throws IllegalStateException("offline")
        vm.loadForCurrentScope()
        assertNull(vm.uiState.value.subscription)
        assertNull(vm.uiState.value.usage)
        settle()

        assertNull(vm.uiState.value.subscription)
        assertNull(vm.uiState.value.usage)
        assertEquals(UiText.raw("offline"), vm.uiState.value.errorMessage)
    }

    @Test
    fun `a plan action of the previous server does not report into the new one`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { BillingRepository.resumeSubscription() } coAnswers {
            gate.await()
            SubscriptionResumeResponse(ok = true, message = "resumed on the old server")
        }
        val vm = BillingViewModel()
        vm.loadForCurrentScope()
        settle()
        vm.resume()
        settle()

        scope = serverB
        vm.loadForCurrentScope()
        gate.complete(Unit)
        settle()

        assertNull(vm.uiState.value.actionMessage)
        assertFalse(vm.uiState.value.isActionInFlight)
    }
}
