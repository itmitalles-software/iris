package io.wutz.apollo.ui.webhooks

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.WebhookSubscription
import io.wutz.apollo.data.model.WebhooksResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.remote.mapHttpError
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.ui.common.toUiText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class WebhooksViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val dispatcher = mainDispatcherRule.dispatcher
    private val api = mockk<HermesApiService>()
    private val subscription =
        WebhookSubscription(name = "deploys", events = listOf("push"), url = "https://hooks/deploys")

    @Before
    fun setUp() {
        mockkObject(ApiClient, AuthManager)
        every { ApiClient.hermesApi } returns api
        every { AuthManager.currentDataScope() } returns null
        coEvery { api.getWebhooks() } returns
            Response.success(
                WebhooksResponse(enabled = true, base_url = "https://hooks", subscriptions = listOf(subscription)),
            )
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun createViewModel() = WebhooksViewModel(ioDispatcher = dispatcher)

    private fun settle() = dispatcher.scheduler.advanceUntilIdle()

    @Test
    fun `load shows the global switch and subscriptions`() {
        val vm = createViewModel()
        vm.loadWebhooks()
        settle()

        val state = vm.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.enabled)
        assertEquals("https://hooks", state.baseUrl)
        assertEquals(listOf(subscription), state.subscriptions)
        assertNull(state.errorMessage)
    }

    @Test
    fun `load failure shows a localized error with the server detail`() {
        coEvery { api.getWebhooks() } returns Response.error(403, "".toResponseBody())
        val vm = createViewModel()
        vm.loadWebhooks()
        settle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals(
            UiText.res(R.string.webhooks_msg_load_failed, mapHttpError(403).toUiText()),
            vm.uiState.value.errorMessage,
        )
    }

    @Test
    fun `failed global toggle reverts the switch`() {
        coEvery { api.toggleWebhooks(any()) } returns Response.error(403, "".toResponseBody())
        val vm = createViewModel()
        vm.loadWebhooks()
        settle()

        vm.toggleWebhooks(false)
        assertFalse(vm.uiState.value.enabled)
        settle()

        assertTrue(vm.uiState.value.enabled)
        assertEquals(
            UiText.failure(R.string.webhooks_msg_toggle_global_failed, mapHttpError(403).toUiText()),
            vm.uiState.value.toastMessage,
        )
    }

    @Test
    fun `a subscription needs a name before anything is sent`() {
        val vm = createViewModel()
        vm.showCreateDialog()
        vm.updateCreateFormName("   ")
        vm.createSubscription()
        settle()

        assertEquals(UiText.res(R.string.webhooks_msg_name_required), vm.uiState.value.createFormError)
        assertTrue(vm.uiState.value.showCreateDialog)
        coVerify(exactly = 0) { api.createWebhook(any()) }
    }

    private fun create(
        typedSecret: String,
        response: String = """{"name":"ci","url":"https://hooks/ci","secret_set":true,"secret":"generated-once"}""",
    ): WebhooksViewModel {
        coEvery { api.createWebhook(any()) } returns
            Response.success(OkHttpProvider.json.decodeFromString<WebhookSubscription>(response))
        val vm = createViewModel()
        vm.showCreateDialog()
        vm.updateCreateFormName("CI")
        vm.updateCreateFormSecret(typedSecret)
        vm.createSubscription()
        settle()
        return vm
    }

    @Test
    fun `a generated secret is shown until the user closes it, also across a rotation`() {
        val vm = create(typedSecret = " ")

        assertFalse(vm.uiState.value.showCreateDialog)
        assertEquals(CreatedWebhookSecret("ci", "generated-once"), vm.uiState.value.createdSecret)

        vm.clearScopeOwnedState()
        vm.loadWebhooks()
        settle()
        assertEquals(CreatedWebhookSecret("ci", "generated-once"), vm.uiState.value.createdSecret)

        vm.dismissCreatedSecret()
        assertNull(vm.uiState.value.createdSecret)
    }

    @Test
    fun `a secret the user typed is not shown again`() {
        assertNull(create(typedSecret = "my-own").uiState.value.createdSecret)
    }

    @Test
    fun `a server that returns no secret shows no dialog`() {
        val vm = create(typedSecret = "", response = """{"name":"ci","url":"https://hooks/ci"}""")

        assertNull(vm.uiState.value.createdSecret)
        assertEquals(UiText.res(R.string.webhooks_msg_subscription_created, "CI"), vm.uiState.value.toastMessage)
    }
}
