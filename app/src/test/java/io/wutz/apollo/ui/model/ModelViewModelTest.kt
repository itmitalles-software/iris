package io.wutz.apollo.ui.model

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.R
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.AuxiliaryModelsResponse
import io.wutz.apollo.data.model.ModelAssignmentResponse
import io.wutz.apollo.data.model.ModelCapabilities
import io.wutz.apollo.data.model.ModelInfoResponse
import io.wutz.apollo.data.model.ModelOptionsResponse
import io.wutz.apollo.data.model.ModelProvider
import io.wutz.apollo.data.model.PinnedModel
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.remote.OkHttpProvider
import io.wutz.apollo.data.ws.ModelCatalogStore
import io.wutz.apollo.data.ws.ModelOptionsRepository
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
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
class ModelViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher

    private var storedPinnedModels: MutableList<PinnedModel> = mutableListOf()

    private fun createViewModel(): ModelViewModel {
        val vm = ModelViewModel()
        testDispatcher.scheduler.advanceUntilIdle()
        return vm
    }

    @Before
    fun setUp() {
        mockkObject(AuthManager)

        storedPinnedModels = mutableListOf()

        every { AuthManager.getPinnedModels() } answers { storedPinnedModels.toList() }
        every { AuthManager.savePinnedModels(any()) } answers {
            storedPinnedModels = firstArg<List<PinnedModel>>().toMutableList()
        }
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `init loads pinned models from AuthManager`() {
        storedPinnedModels.add(PinnedModel("openai", "gpt-4"))
        storedPinnedModels.add(PinnedModel("anthropic", "claude-3"))

        val viewModel = createViewModel()
        val state = viewModel.uiState.value

        assertEquals(2, state.pinnedModels.size)
        assertEquals("gpt-4", state.pinnedModels[0].modelName)
        assertEquals("claude-3", state.pinnedModels[1].modelName)
    }

    @Test
    fun `init with empty pinned models`() {
        val viewModel = createViewModel()
        assertTrue(
            viewModel.uiState.value.pinnedModels
                .isEmpty(),
        )
    }

    @Test
    fun `pinModel adds model to pinned list`() {
        val viewModel = createViewModel()

        viewModel.pinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.pinnedModels.size)
        assertEquals(PinnedModel("openai", "gpt-4"), state.pinnedModels[0])
    }

    @Test
    fun `pinModel prevents duplicate pins`() {
        val viewModel = createViewModel()
        viewModel.pinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.pinnedModels.size)

        viewModel.pinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.pinnedModels.size)
    }

    @Test
    fun `pinModel persists to AuthManager`() {
        val viewModel = createViewModel()
        viewModel.pinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()

        verify { AuthManager.savePinnedModels(listOf(PinnedModel("openai", "gpt-4"))) }
    }

    @Test
    fun `unpinModel removes model from pinned list`() {
        val viewModel = createViewModel()
        viewModel.pinModel("openai", "gpt-4")
        viewModel.pinModel("anthropic", "claude-3")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(2, viewModel.uiState.value.pinnedModels.size)

        viewModel.unpinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.pinnedModels.size)
        assertEquals(PinnedModel("anthropic", "claude-3"), state.pinnedModels[0])
    }

    @Test
    fun `unpinModel does nothing for non-pinned model`() {
        val viewModel = createViewModel()
        viewModel.pinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.unpinModel("openai", "nonexistent-model")
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals(1, viewModel.uiState.value.pinnedModels.size)
    }

    @Test
    fun `unpinModel persists removal to AuthManager`() {
        val viewModel = createViewModel()
        viewModel.pinModel("openai", "gpt-4")
        viewModel.pinModel("anthropic", "claude-3")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.unpinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()

        verify { AuthManager.savePinnedModels(listOf(PinnedModel("anthropic", "claude-3"))) }
    }

    @Test
    fun `catalog scope reset clears providers from previous scope`() =
        runTest(testDispatcher) {
            var currentScope =
                DataScope(
                    connectionProfileId = "conn-1",
                    baseUrl = "http://localhost:9119",
                    activeProfileId = "default",
                    inMemoryAuthGeneration = 1L,
                )

            val response =
                ModelOptionsResponse(
                    providers =
                        listOf(
                            ModelProvider(
                                slug = "openai",
                                name = "OpenAI",
                                models = listOf("gpt-4o"),
                                capabilities = emptyMap(),
                            ),
                        ),
                )

            val store =
                ModelCatalogStore(
                    repository =
                        ModelOptionsRepository(
                            connected = { false },
                            rest = { NetworkResult.Success(response) },
                        ),
                    getCurrentScope = { currentScope },
                    scope = this,
                )

            val viewModel = ModelViewModel(catalogStore = store)

            store.ensureLoaded()
            advanceUntilIdle()
            assertEquals(response.providers, viewModel.uiState.value.providers)

            currentScope = currentScope.copy(activeProfileId = "work")
            store.onScopeChanged(currentScope)
            advanceUntilIdle()

            assertTrue(
                viewModel.uiState.value.providers
                    .isEmpty(),
            )
        }

    @Test
    fun `model info enriches active model and is cleared on profile switch`() =
        runTest(testDispatcher) {
            var currentScope =
                DataScope(
                    connectionProfileId = "conn-1",
                    baseUrl = "http://localhost:9119",
                    activeProfileId = "default",
                    inMemoryAuthGeneration = 1L,
                )
            val response =
                ModelOptionsResponse(
                    providers =
                        listOf(
                            ModelProvider(
                                slug = "openai",
                                name = "OpenAI",
                                models = listOf("gpt-5"),
                                capabilities = mapOf("gpt-5" to ModelCapabilities(reasoning = true)),
                            ),
                        ),
                )
            val store =
                ModelCatalogStore(
                    repository =
                        ModelOptionsRepository(
                            connected = { false },
                            rest = { NetworkResult.Success(response) },
                        ),
                    getCurrentScope = { currentScope },
                    scope = this,
                )
            val requestedProfiles = mutableListOf<String?>()
            val viewModel =
                ModelViewModel(
                    catalogStore = store,
                    getCurrentScope = { currentScope },
                    ioDispatcher = testDispatcher,
                    getModelInfoCall = { profile ->
                        requestedProfiles += profile
                        NetworkResult.Success(
                            ModelInfoResponse(
                                provider = "openai",
                                model = "gpt-5",
                                capabilities = ModelCapabilities(supports_vision = true),
                            ),
                        )
                    },
                )

            store.ensureLoaded()
            viewModel.loadModelCapabilities()
            advanceUntilIdle()

            assertEquals(listOf("default"), requestedProfiles)
            assertEquals(
                true,
                viewModel.uiState.value.providers
                    .single()
                    .capabilities
                    ?.get("gpt-5")
                    ?.supports_vision,
            )

            currentScope = currentScope.copy(activeProfileId = "work")
            store.onScopeChanged(currentScope)
            store.ensureLoaded()
            advanceUntilIdle()

            assertNull(
                viewModel.uiState.value.providers
                    .single()
                    .capabilities
                    ?.get("gpt-5")
                    ?.supports_vision,
            )
        }

    @Test
    fun `pinModel shows toast when max cap reached`() {
        val viewModel = createViewModel()

        // Pin 15 models to reach cap
        for (i in 1..15) {
            viewModel.pinModel("provider-$i", "model-$i")
        }
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(15, viewModel.uiState.value.pinnedModels.size)

        // Try pinning one more
        viewModel.pinModel("overflow", "too-many")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(15, state.pinnedModels.size)
        assertNull(state.pinnedModels.find { it.providerSlug == "overflow" })

        // Toast should be set
        assertEquals(UiText.plural(R.plurals.model_msg_pin_limit, 15), state.toastMessage)
    }

    @Test
    fun `pin and unpin cycle works`() {
        val viewModel = createViewModel()
        viewModel.pinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.pinnedModels.size)

        viewModel.unpinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(
            viewModel.uiState.value.pinnedModels
                .isEmpty(),
        )

        // Re-pin same model after unpin
        viewModel.pinModel("openai", "gpt-4")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.pinnedModels.size)
    }

    @Test
    fun `cancelling the expensive model prompt releases the busy state`() {
        val api = mockk<HermesApiService>(relaxed = true)
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns api
        coEvery { api.setModelAssignment(any()) } returns
            Response.success(ModelAssignmentResponse(ok = false, confirm_required = true))
        val viewModel = ModelViewModel(ioDispatcher = testDispatcher)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.setMainModel("openai", "pricey")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(
            UiText.res(R.string.model_msg_expensive_confirm),
            viewModel.uiState.value.modelPickerConfirmMessage,
        )
        assertTrue(viewModel.uiState.value.modelPickerBusy)

        viewModel.dismissModelPickerConfirm()

        assertFalse(viewModel.uiState.value.modelPickerBusy)
        assertNull(viewModel.uiState.value.modelPickerConfirmMessage)
        coVerify(exactly = 1) { api.setModelAssignment(any()) }
    }

    @Test
    fun `auxiliary tasks are the ones the server returns`() =
        runTest(testDispatcher) {
            // hermes_cli/web_server_config.py _AUX_TASK_SLOTS plus one plugin task.
            val builtIn =
                listOf(
                    "vision",
                    "compression",
                    "skills_hub",
                    "approval",
                    "mcp",
                    "title_generation",
                    "review",
                    "voice_chat",
                    "triage_specifier",
                    "kanban_decomposer",
                    "profile_describer",
                    "curator",
                )
            val rows = builtIn.map { """{"task":"$it","provider":"auto","model":"","base_url":""}""" }
            val plugin =
                """{"task":"my_plugin","provider":"auto","model":"","label":"Mine","hint":"does things","plugin":"p"}"""
            val response =
                OkHttpProvider.json.decodeFromString<AuxiliaryModelsResponse>(
                    """{"tasks":[${(rows + plugin).joinToString()}],"main":{"provider":"p","model":"m"}}""",
                )
            mockkObject(ApiClient)
            val api = mockk<HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            coEvery { api.getAuxiliaryModels() } returns Response.success(response)
            val viewModel = ModelViewModel(ioDispatcher = testDispatcher)

            viewModel.loadQuick()
            advanceUntilIdle()

            val tasks = viewModel.uiState.value.auxTasks
            assertEquals(builtIn + "my_plugin", tasks.map { it.task })
            assertTrue(builtIn.all { auxTaskInfo(it) != null })
            assertNull(auxTaskInfo("my_plugin"))
            assertEquals("does things", tasks.last().hint)
        }
}
