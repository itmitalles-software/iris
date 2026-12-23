package io.wutz.apollo.ui.config

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.ConfigUpdateRequest
import io.wutz.apollo.data.model.RawConfigResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.mapHttpError
import io.wutz.apollo.data.session.ProfileSwitchCoordinator
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import io.wutz.apollo.ui.common.toUiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

/** Review U10: a reload must never hide unsaved edits that the next Save still sends. */
@OptIn(ExperimentalCoroutinesApi::class)
class ConfigViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private val mockApi = mockk<HermesApiService>(relaxed = true)

    private fun config(vararg sections: Pair<String, Map<String, String>>): Map<String, JsonElement> =
        sections.associate { (section, values) ->
            section to JsonObject(values.mapValues { JsonPrimitive(it.value) })
        }

    @Before
    fun setUp() {
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockApi
        mockkObject(AuthManager)
        every { AuthManager.currentDataScope() } returns null
        coEvery { mockApi.getConfigSchema() } returns Response.error(404, "{}".toResponseBody(null))
        coEvery { mockApi.getConfigDefaults() } returns Response.error(404, "{}".toResponseBody(null))
        coEvery { mockApi.getRawConfig() } returns Response.success(RawConfigResponse(path = "/home/h/config.yaml"))
        coEvery { mockApi.updateConfig(any()) } returns Response.success(Unit)
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun settle() {
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun `reload keeps pending edits visible on top of fresh server values`() {
        coEvery { mockApi.getConfig() } returnsMany
            listOf(
                Response.success(config("agent" to mapOf("model" to "a"))),
                Response.success(config("agent" to mapOf("model" to "b"), "display" to mapOf("theme" to "dark"))),
            )
        val vm = ConfigViewModel(ioDispatcher = testDispatcher)
        settle()

        vm.updateField("agent.model", JsonPrimitive("edited"))
        vm.loadAll(forceRefresh = true)
        settle()

        val state = vm.uiState.value
        assertEquals(JsonPrimitive("edited"), state.values?.get("agent.model"))
        assertEquals(JsonPrimitive("dark"), state.values?.get("display.theme"))
        assertEquals(setOf("agent.model"), state.modifiedKeys)

        vm.saveConfig()
        settle()
        coVerify(exactly = 1) {
            mockApi.updateConfig(
                ConfigUpdateRequest(config = mapOf("agent" to JsonObject(mapOf("model" to JsonPrimitive("edited"))))),
            )
        }
    }

    @Test
    fun `reload without pending edits shows the server values`() {
        coEvery { mockApi.getConfig() } returnsMany
            listOf(
                Response.success(config("agent" to mapOf("model" to "a"))),
                Response.success(config("agent" to mapOf("model" to "b"))),
            )
        val vm = ConfigViewModel(ioDispatcher = testDispatcher)
        settle()

        vm.loadAll(forceRefresh = true)
        settle()

        assertEquals(
            JsonPrimitive("b"),
            vm.uiState.value.values
                ?.get("agent.model"),
        )
        assertEquals(emptySet<String>(), vm.uiState.value.modifiedKeys)
    }

    @Test
    fun `a failed YAML load offers a retry instead of an empty editor that could be saved`() {
        coEvery { mockApi.getConfig() } returns Response.success(config("agent" to mapOf("model" to "a")))
        coEvery { mockApi.getRawConfig() } returns Response.error(403, "".toResponseBody())
        val vm = ConfigViewModel(ioDispatcher = testDispatcher)
        settle()

        vm.toggleYamlMode()
        settle()
        vm.setYamlText("typed: into nothing")
        vm.saveYamlConfig()
        settle()

        assertFalse(vm.uiState.value.yamlIsLoading)
        assertNull(vm.uiState.value.yamlText)
        assertEquals(
            UiText.res(R.string.config_msg_load_yaml_failed, mapHttpError(403).toUiText()),
            vm.uiState.value.yamlErrorMessage,
        )
        coVerify(exactly = 0) { mockApi.updateRawConfig(any()) }

        coEvery { mockApi.getRawConfig() } returns Response.success(RawConfigResponse(yaml = "agent: real"))
        vm.loadYaml()
        settle()

        assertEquals("agent: real", vm.uiState.value.yamlText)
        assertNull(vm.uiState.value.yamlErrorMessage)
    }

    @Test
    fun `a response without the YAML text is a failed load, not an empty config`() {
        coEvery { mockApi.getConfig() } returns Response.success(config("agent" to mapOf("model" to "a")))
        val vm = ConfigViewModel(ioDispatcher = testDispatcher)
        settle()

        vm.toggleYamlMode()
        settle()

        assertNull(vm.uiState.value.yamlText)
        assertEquals(
            UiText.res(R.string.config_msg_load_yaml_failed, UiText.res(R.string.error_unknown)),
            vm.uiState.value.yamlErrorMessage,
        )
    }

    @Test
    fun `a profile switch in YAML mode loads the new profile's YAML and blocks saving until then`() {
        val switched = MutableSharedFlow<String>()
        mockkObject(ProfileSwitchCoordinator)
        every { ProfileSwitchCoordinator.switched } returns switched
        coEvery { mockApi.getConfig() } returns Response.success(config("agent" to mapOf("model" to "a")))
        coEvery { mockApi.getRawConfig() } returns Response.success(RawConfigResponse(yaml = "profile: old"))
        val vm = ConfigViewModel(ioDispatcher = testDispatcher)
        settle()
        vm.toggleYamlMode()
        settle()
        assertEquals("profile: old", vm.uiState.value.yamlText)

        val newConfig = CompletableDeferred<Unit>()
        coEvery { mockApi.getRawConfig() } coAnswers {
            newConfig.await()
            Response.success(RawConfigResponse(yaml = "profile: new"))
        }
        CoroutineScope(testDispatcher).launch { switched.emit("research") }
        settle()
        vm.setYamlText("profile: old, late keystroke")
        vm.saveYamlConfig()
        settle()

        assertTrue(vm.uiState.value.yamlIsLoading)
        assertNull(vm.uiState.value.yamlText)
        coVerify(exactly = 0) { mockApi.updateRawConfig(any()) }

        newConfig.complete(Unit)
        settle()
        assertTrue(vm.uiState.value.yamlMode)
        assertEquals("profile: new", vm.uiState.value.yamlText)
    }
}
