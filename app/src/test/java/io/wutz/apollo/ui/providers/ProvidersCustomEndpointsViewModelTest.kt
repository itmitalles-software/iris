package io.wutz.apollo.ui.providers

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.CustomEndpoint
import io.wutz.apollo.data.model.CustomEndpointActivateResponse
import io.wutz.apollo.data.model.CustomEndpointCurrent
import io.wutz.apollo.data.model.CustomEndpointModelDetail
import io.wutz.apollo.data.model.CustomEndpointRequest
import io.wutz.apollo.data.model.CustomEndpointValidation
import io.wutz.apollo.data.model.CustomEndpointsResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response

/** Issue #38: list, validate-before-save, activate and delete of custom OpenAI-compatible endpoints. */
@OptIn(ExperimentalCoroutinesApi::class)
class ProvidersCustomEndpointsViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private val mockApi = mockk<HermesApiService>(relaxed = true)

    private val local =
        CustomEndpoint(id = "local", name = "Local", baseUrl = "http://10.0.0.7:8000/v1", model = "qwen")
    private val work =
        CustomEndpoint(id = "work", name = "Work", baseUrl = "https://llm.example/v1", model = "m1", isCurrent = true)
    private val listResponse =
        CustomEndpointsResponse(
            endpoints = listOf(local, work),
            current = CustomEndpointCurrent(provider = "work", model = "m1", baseUrl = "https://llm.example/v1"),
        )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockApi
        mockkObject(AuthManager)
        every { AuthManager.currentDataScope() } returns null
        coEvery { mockApi.getCustomEndpoints() } returns Response.success(listResponse)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkAll()
    }

    private fun idle() = testDispatcher.scheduler.advanceUntilIdle()

    private fun httpError(code: Int): Response<CustomEndpointsResponse> =
        Response.error(code, "{\"detail\":\"nope\"}".toResponseBody("application/json".toMediaType()))

    private fun loaded(): ProvidersViewModel {
        val vm = ProvidersViewModel()
        vm.loadCustomEndpoints()
        idle()
        return vm
    }

    private fun validated(
        vm: ProvidersViewModel,
        url: String = "http://10.0.0.7:8000",
        result: CustomEndpointValidation =
            CustomEndpointValidation(
                ok = true,
                models = listOf("qwen", "llama"),
                modelDetails = listOf(CustomEndpointModelDetail("qwen")),
                resolvedBaseUrl = "http://10.0.0.7:8000/v1",
            ),
    ) {
        coEvery { mockApi.validateCustomEndpoint(any()) } returns Response.success(result)
        vm.openAddEndpoint()
        vm.validateCustomEndpoint("Local", url, "sk-secret-123", "")
        idle()
    }

    @Test
    fun `load fills the list and marks the routes as supported`() {
        val vm = loaded()
        val custom = vm.uiState.value.custom
        assertEquals(CustomEndpointsSupport.SUPPORTED, custom.support)
        assertEquals(listOf("local", "work"), custom.endpoints.map { it.id })
        assertEquals("work", custom.current.provider)
        assertTrue(custom.visible)
        assertFalse(custom.isLoading)
    }

    @Test
    fun `a missing route hides the section instead of showing an error`() {
        for (code in listOf(404, 405)) {
            coEvery { mockApi.getCustomEndpoints() } returns httpError(code)
            val vm = loaded()
            val custom = vm.uiState.value.custom
            assertEquals(CustomEndpointsSupport.UNSUPPORTED, custom.support)
            assertFalse("HTTP $code", custom.visible)
            assertNull(custom.errorMessage)
        }
    }

    @Test
    fun `another load failure keeps the section visible with a retryable error`() {
        coEvery { mockApi.getCustomEndpoints() } returns httpError(403)
        val vm = loaded()
        val custom = vm.uiState.value.custom
        assertEquals(CustomEndpointsSupport.UNKNOWN, custom.support)
        assertTrue(custom.visible)
        assertTrue(custom.errorMessage is UiText.Resource)

        coEvery { mockApi.getCustomEndpoints() } returns Response.success(listResponse)
        vm.loadCustomEndpoints()
        idle()
        assertNull(vm.uiState.value.custom.errorMessage)
        assertEquals(2, vm.uiState.value.custom.endpoints.size)
    }

    @Test
    fun `validate sends the trimmed input and keeps the result without the key`() {
        val vm = loaded()
        val sent = slot<CustomEndpointRequest>()
        coEvery { mockApi.validateCustomEndpoint(capture(sent)) } returns
            Response.success(CustomEndpointValidation(ok = true, models = listOf("qwen")))
        vm.openAddEndpoint()
        vm.validateCustomEndpoint(" Local ", "  http://10.0.0.7:8000/v1 ", "  sk-secret-123 ", "")
        idle()

        assertEquals("Local", sent.captured.name)
        assertEquals("http://10.0.0.7:8000/v1", sent.captured.baseUrl)
        assertEquals("sk-secret-123", sent.captured.apiKey)
        val validation = vm.uiState.value.custom.validation as EndpointValidationState.Done
        assertEquals("http://10.0.0.7:8000/v1", validation.probedBaseUrl)
        assertFalse(
            vm.uiState.value
                .toString()
                .contains("sk-secret-123"),
        )
        assertFalse(sent.captured.toString().contains("sk-secret-123"))
    }

    @Test
    fun `a blank key is sent as no key`() {
        val vm = loaded()
        val sent = slot<CustomEndpointRequest>()
        coEvery { mockApi.validateCustomEndpoint(capture(sent)) } returns
            Response.success(CustomEndpointValidation(ok = true))
        vm.validateCustomEndpoint("Local", "http://x/v1", "   ", "")
        idle()
        assertNull(sent.captured.apiKey)
    }

    @Test
    fun `a failing probe request is reported as failed and does not allow saving`() {
        val vm = loaded()
        coEvery { mockApi.validateCustomEndpoint(any()) } returns
            Response.error(403, "{}".toResponseBody("application/json".toMediaType()))
        vm.validateCustomEndpoint("Local", "http://x/v1", "", "")
        idle()
        assertTrue(vm.uiState.value.custom.validation is EndpointValidationState.Failed)

        vm.saveCustomEndpoint("Local", "http://x/v1", "", "m")
        idle()
        coVerify(exactly = 0) { mockApi.saveCustomEndpoint(any()) }
    }

    @Test
    fun `save without a prior check does nothing`() {
        val vm = loaded()
        vm.openAddEndpoint()
        vm.saveCustomEndpoint("Local", "http://10.0.0.7:8000", "k", "qwen")
        idle()
        coVerify(exactly = 0) { mockApi.saveCustomEndpoint(any()) }
        assertTrue(vm.uiState.value.custom.addOpen)
    }

    @Test
    fun `save stores the resolved URL and the discovered models, then closes the dialog`() {
        val vm = loaded()
        validated(vm)
        val saved = slot<CustomEndpointRequest>()
        val after = listResponse.copy(endpoints = listResponse.endpoints + local.copy(id = "new", name = "New"))
        coEvery { mockApi.saveCustomEndpoint(capture(saved)) } returns Response.success(after)

        vm.saveCustomEndpoint(" New ", "http://10.0.0.7:8000", "sk-secret-123", "llama")
        idle()

        assertEquals("New", saved.captured.name)
        assertEquals("http://10.0.0.7:8000/v1", saved.captured.baseUrl)
        assertEquals("llama", saved.captured.model)
        assertEquals("sk-secret-123", saved.captured.apiKey)
        assertEquals(listOf("qwen", "llama"), saved.captured.models)
        assertEquals(listOf(CustomEndpointModelDetail("qwen")), saved.captured.modelDetails)
        assertFalse(saved.captured.makeDefault)
        val custom = vm.uiState.value.custom
        assertFalse(custom.addOpen)
        assertFalse(custom.saving)
        assertEquals(3, custom.endpoints.size)
        assertEquals(UiText.res(R.string.providers_custom_msg_saved), vm.uiState.value.toastMessage)
        assertFalse(
            vm.uiState.value
                .toString()
                .contains("sk-secret-123"),
        )
    }

    @Test
    fun `save with a name that an endpoint already has is refused instead of overwriting it`() {
        val vm = loaded()
        validated(vm)

        vm.saveCustomEndpoint(" WORK ", "http://10.0.0.7:8000", "", "qwen")
        idle()

        coVerify(exactly = 0) { mockApi.saveCustomEndpoint(any()) }
        val custom = vm.uiState.value.custom
        assertTrue(custom.addOpen)
        assertFalse(custom.saving)
        assertEquals(UiText.res(R.string.providers_custom_name_taken, "Work"), custom.saveError)
    }

    @Test
    fun `a name matches an endpoint the way the server slugs it`() {
        val gateway = CustomEndpoint(id = "work-gateway", name = "Work gateway")
        assertTrue(gateway.hasSameNameAs("work gateway"))
        assertTrue(gateway.hasSameNameAs("  WORK gateway "))
        assertTrue(gateway.hasSameNameAs("work-gateway"))
        assertFalse(gateway.hasSameNameAs("work gateway 2"))
        assertFalse(gateway.hasSameNameAs("   "))
        // Names without a letter or digit all slug to the server's fallback id "custom".
        assertTrue(CustomEndpoint(id = "custom", name = "Custom").hasSameNameAs("***"))
        assertFalse(gateway.hasSameNameAs("***"))
    }

    @Test
    fun `save for another URL than the checked one is refused`() {
        val vm = loaded()
        validated(vm)
        vm.saveCustomEndpoint("New", "http://other-host:8000", "", "qwen")
        idle()
        coVerify(exactly = 0) { mockApi.saveCustomEndpoint(any()) }
    }

    @Test
    fun `editing the input drops the earlier check`() {
        val vm = loaded()
        validated(vm)
        vm.resetEndpointValidation()
        assertEquals(EndpointValidationState.Idle, vm.uiState.value.custom.validation)
        vm.saveCustomEndpoint("New", "http://10.0.0.7:8000", "", "qwen")
        idle()
        coVerify(exactly = 0) { mockApi.saveCustomEndpoint(any()) }
    }

    @Test
    fun `a failed save keeps the dialog open with the error`() {
        val vm = loaded()
        validated(vm)
        coEvery { mockApi.saveCustomEndpoint(any()) } returns
            Response.error(400, "{\"detail\":\"model required\"}".toResponseBody("application/json".toMediaType()))

        vm.saveCustomEndpoint("New", "http://10.0.0.7:8000", "", "qwen")
        idle()

        val custom = vm.uiState.value.custom
        assertTrue(custom.addOpen)
        assertFalse(custom.saving)
        assertTrue(custom.saveError is UiText.Resource)
        assertTrue(custom.validation is EndpointValidationState.Done)
    }

    @Test
    fun `activate waits for the confirmation and then reloads the list`() {
        val vm = loaded()
        coEvery { mockApi.activateCustomEndpoint("local") } returns
            Response.success(CustomEndpointActivateResponse(ok = true, provider = "local", model = "qwen"))

        vm.requestActivateEndpoint(local)
        idle()
        assertEquals(CustomEndpointConfirm.Activate(local), vm.uiState.value.custom.confirm)
        coVerify(exactly = 0) { mockApi.activateCustomEndpoint(any()) }

        coEvery { mockApi.getCustomEndpoints() } returns
            Response.success(
                listResponse.copy(
                    endpoints = listOf(local.copy(isCurrent = true), work.copy(isCurrent = false)),
                    current = CustomEndpointCurrent(provider = "local", model = "qwen"),
                ),
            )
        vm.confirmEndpointAction()
        idle()

        coVerify(exactly = 1) { mockApi.activateCustomEndpoint("local") }
        val custom = vm.uiState.value.custom
        assertNull(custom.confirm)
        assertNull(custom.actingId)
        assertTrue(custom.endpoints.first { it.id == "local" }.isCurrent)
        assertEquals(UiText.res(R.string.providers_custom_msg_activated, "Local"), vm.uiState.value.toastMessage)
    }

    @Test
    fun `dismissing the confirmation sends nothing`() {
        val vm = loaded()
        vm.requestActivateEndpoint(local)
        vm.dismissEndpointConfirm()
        vm.confirmEndpointAction()
        idle()
        coVerify(exactly = 0) { mockApi.activateCustomEndpoint(any()) }
        coVerify(exactly = 0) { mockApi.deleteCustomEndpoint(any()) }
    }

    @Test
    fun `a failed activation reports a failure toast and frees the card`() {
        val vm = loaded()
        coEvery { mockApi.activateCustomEndpoint("local") } returns
            Response.error(
                400,
                "{\"detail\":\"custom endpoint is incomplete\"}".toResponseBody("application/json".toMediaType()),
            )
        vm.requestActivateEndpoint(local)
        vm.confirmEndpointAction()
        idle()
        assertNull(vm.uiState.value.custom.actingId)
        assertTrue(vm.uiState.value.toastMessage is UiText.Failure)
    }

    @Test
    fun `delete uses the confirmed endpoint and takes the list from the response`() {
        val vm = loaded()
        coEvery { mockApi.deleteCustomEndpoint("local") } returns
            Response.success(
                CustomEndpointsResponse(endpoints = listOf(work), current = listResponse.current, ok = true),
            )

        vm.requestDeleteEndpoint(local)
        assertEquals(CustomEndpointConfirm.Delete(local), vm.uiState.value.custom.confirm)
        vm.confirmEndpointAction()
        idle()

        coVerify(exactly = 1) { mockApi.deleteCustomEndpoint("local") }
        assertEquals(
            listOf("work"),
            vm.uiState.value.custom.endpoints
                .map { it.id },
        )
        assertEquals(UiText.res(R.string.providers_custom_msg_deleted, "Local"), vm.uiState.value.toastMessage)
    }

    @Test
    fun `a failed delete keeps the list and reports a failure`() {
        val vm = loaded()
        coEvery { mockApi.deleteCustomEndpoint("local") } returns httpError(404)
        vm.requestDeleteEndpoint(local)
        vm.confirmEndpointAction()
        idle()
        assertEquals(2, vm.uiState.value.custom.endpoints.size)
        assertNull(vm.uiState.value.custom.actingId)
        assertTrue(vm.uiState.value.toastMessage is UiText.Failure)
    }

    @Test
    fun `a second action is ignored while one is running`() {
        val vm = loaded()
        val gate = CompletableDeferred<Unit>()
        coEvery { mockApi.deleteCustomEndpoint("local") } coAnswers {
            gate.await()
            Response.success(CustomEndpointsResponse(endpoints = listOf(work)))
        }
        vm.requestDeleteEndpoint(local)
        vm.confirmEndpointAction()
        testDispatcher.scheduler.runCurrent()
        assertEquals("local", vm.uiState.value.custom.actingId)

        vm.requestDeleteEndpoint(work)
        assertNull(vm.uiState.value.custom.confirm)
        gate.complete(Unit)
        idle()
    }

    @Test
    fun `a response that arrives after a scope switch is dropped`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { mockApi.getCustomEndpoints() } coAnswers {
            gate.await()
            Response.success(listResponse)
        }
        val vm = ProvidersViewModel()
        vm.loadCustomEndpoints()
        testDispatcher.scheduler.runCurrent()

        vm.clearScopeOwnedState()
        gate.complete(Unit)
        idle()

        val custom = vm.uiState.value.custom
        assertTrue(custom.endpoints.isEmpty())
        assertEquals(CustomEndpointsSupport.UNKNOWN, custom.support)
        assertFalse(custom.isLoading)
    }

    @Test
    fun `a scope switch closes the add dialog and forgets the check`() {
        val vm = loaded()
        validated(vm)
        vm.requestActivateEndpoint(local)
        vm.clearScopeOwnedState()
        val custom = vm.uiState.value.custom
        assertFalse(custom.addOpen)
        assertEquals(EndpointValidationState.Idle, custom.validation)
        assertNull(custom.confirm)
    }
}
