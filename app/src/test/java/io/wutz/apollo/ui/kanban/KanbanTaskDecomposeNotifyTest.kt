package io.wutz.apollo.ui.kanban

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.wutz.apollo.R
import io.wutz.apollo.data.model.DecomposeTaskResponse
import io.wutz.apollo.data.model.KanbanHomeChannel
import io.wutz.apollo.data.model.KanbanHomeChannelsResponse
import io.wutz.apollo.data.model.KanbanTaskDetailResponse
import io.wutz.apollo.data.model.KanbanTaskFull
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkError
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.repository.KanbanRepository
import io.wutz.apollo.data.ws.KanbanEventsClient
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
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

/** Issue #40: AI decompose of a triage task and the home-channel notification switches. */
@OptIn(ExperimentalCoroutinesApi::class)
class KanbanTaskDecomposeNotifyTest {
    private val testDispatcher = StandardTestDispatcher()
    private val repository = mockk<KanbanRepository>(relaxed = true)
    private val eventsClient = mockk<KanbanEventsClient>(relaxed = true)

    private val triage =
        KanbanTaskDetailResponse(task = KanbanTaskFull(id = "t_1", title = "Big job", status = "triage"))

    private fun channels(vararg pairs: Pair<String, Boolean>) =
        KanbanHomeChannelsResponse(pairs.map { (platform, on) -> KanbanHomeChannel(platform, "Home", on) })

    // A view model that outlives its test keeps background work that resumes on Dispatchers.Main while the
    // next test class resets it, so every model made here is stopped in tearDown.
    private val created = mutableListOf<KanbanTaskViewModel>()

    private fun createViewModel() =
        KanbanTaskViewModel(
            repository = repository,
            eventsClientProvider = { eventsClient },
            enableFallbackPolling = false,
        ).also { created += it }

    private fun KanbanTaskViewModel.openTask(
        board: String = "dev",
        taskId: String = "t_1",
    ) {
        loadTask(board, taskId)
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        // loadTask also reads the model list through the shared API; keep that off the network and off other threads.
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockk(relaxed = true)
        coEvery { repository.getTask("t_1", "dev", any(), any()) } returns NetworkResult.Success(triage)
        coEvery { repository.getHomeChannels("t_1", "dev") } returns
            NetworkResult.Success(channels("telegram" to false, "discord" to true))
    }

    @After
    fun tearDown() {
        created.forEach { it.onCleared() }
        created.clear()
        unmockkObject(ApiClient)
        Dispatchers.resetMain()
    }

    // ── Decompose ────────────────────────────────────────────────────────

    @Test
    fun `a fan-out reports the number of subtasks and reloads the task`() =
        runTest(testDispatcher) {
            coEvery { repository.decomposeTask("t_1", "dev") } returns
                NetworkResult.Success(
                    DecomposeTaskResponse(
                        ok = true,
                        taskId = "t_1",
                        fanout = true,
                        childIds = listOf("c1", "c2", "c3"),
                    ),
                )
            val vm = createViewModel()
            vm.openTask()

            vm.decomposeTask("dev", "t_1")
            assertTrue(vm.uiState.value.isDecomposing)
            testDispatcher.scheduler.advanceUntilIdle()

            assertFalse(vm.uiState.value.isDecomposing)
            assertEquals(UiText.plural(R.plurals.kanban_msg_task_decomposed, 3), vm.uiState.value.toastMessage)
            // Once for the opening load, once for the refresh that shows the children.
            coVerify(exactly = 2) { repository.getTask("t_1", "dev", any(), any()) }
        }

    @Test
    fun `a task that was only refined says so`() =
        runTest(testDispatcher) {
            coEvery { repository.decomposeTask("t_1", "dev") } returns
                NetworkResult.Success(
                    DecomposeTaskResponse(ok = true, taskId = "t_1", fanout = false, newTitle = "Better"),
                )
            val vm = createViewModel()
            vm.openTask()

            vm.decomposeTask("dev", "t_1")
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(UiText.res(R.string.kanban_msg_task_decomposed_single), vm.uiState.value.toastMessage)
        }

    @Test
    fun `a refusal shows the server's reason and leaves the task alone`() =
        runTest(testDispatcher) {
            coEvery { repository.decomposeTask("t_1", "dev") } returns
                NetworkResult.Success(DecomposeTaskResponse(ok = false, taskId = "t_1", reason = "No helper model"))
            val vm = createViewModel()
            vm.openTask()

            vm.decomposeTask("dev", "t_1")
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(UiText.raw("No helper model"), vm.uiState.value.toastMessage)
            assertFalse(vm.uiState.value.isDecomposing)
            coVerify(exactly = 1) { repository.getTask("t_1", "dev", any(), any()) }
        }

    @Test
    fun `a refusal without a reason falls back to the generic message`() =
        runTest(testDispatcher) {
            coEvery { repository.decomposeTask("t_1", "dev") } returns
                NetworkResult.Success(DecomposeTaskResponse(ok = false, taskId = "t_1"))
            val vm = createViewModel()
            vm.openTask()

            vm.decomposeTask("dev", "t_1")
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(UiText.res(R.string.kanban_msg_decompose_failed), vm.uiState.value.toastMessage)
        }

    @Test
    fun `a failed request ends the progress and reports the error`() =
        runTest(testDispatcher) {
            val error = NetworkError.Http(500, "boom")
            coEvery { repository.decomposeTask("t_1", "dev") } returns NetworkResult.Failure(error)
            val vm = createViewModel()
            vm.openTask()

            vm.decomposeTask("dev", "t_1")
            testDispatcher.scheduler.advanceUntilIdle()

            assertFalse(vm.uiState.value.isDecomposing)
            assertTrue(vm.uiState.value.toastMessage is UiText.Failure)
        }

    @Test
    fun `a second request while one runs is ignored`() =
        runTest(testDispatcher) {
            val pending = CompletableDeferred<NetworkResult<DecomposeTaskResponse>>()
            coEvery { repository.decomposeTask("t_1", "dev") } coAnswers { pending.await() }
            val vm = createViewModel()
            vm.openTask()

            vm.decomposeTask("dev", "t_1")
            vm.decomposeTask("dev", "t_1")
            testDispatcher.scheduler.advanceUntilIdle()
            pending.complete(NetworkResult.Success(DecomposeTaskResponse(ok = false, taskId = "t_1", reason = "x")))
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 1) { repository.decomposeTask("t_1", "dev") }
        }

    @Test
    fun `the answer for a task that is no longer open does not reload another one`() =
        runTest(testDispatcher) {
            val pending = CompletableDeferred<NetworkResult<DecomposeTaskResponse>>()
            coEvery { repository.decomposeTask("t_1", "dev") } coAnswers { pending.await() }
            coEvery { repository.getTask("t_2", "dev", any(), any()) } returns
                NetworkResult.Success(
                    KanbanTaskDetailResponse(task = KanbanTaskFull(id = "t_2", title = "Other", status = "todo")),
                )
            coEvery { repository.getHomeChannels("t_2", "dev") } returns NetworkResult.Success(channels())
            val vm = createViewModel()
            vm.openTask()
            vm.decomposeTask("dev", "t_1")
            vm.openTask(taskId = "t_2")

            pending.complete(
                NetworkResult.Success(
                    DecomposeTaskResponse(ok = true, taskId = "t_1", fanout = true, childIds = listOf("c1")),
                ),
            )
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                "t_2",
                vm.uiState.value.detail
                    ?.task
                    ?.id,
            )
            coVerify(exactly = 1) { repository.getTask("t_1", "dev", any(), any()) }
            assertEquals(UiText.plural(R.plurals.kanban_msg_task_decomposed, 1), vm.uiState.value.toastMessage)
        }

    // ── Home channels ────────────────────────────────────────────────────

    @Test
    fun `opening a task reads its home channel subscriptions`() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            vm.openTask()

            assertEquals(
                listOf("telegram" to false, "discord" to true),
                vm.uiState.value.homeChannels
                    .map { it.platform to it.subscribed },
            )
        }

    @Test
    fun `a server without the route or a failed read leaves the section empty`() =
        runTest(testDispatcher) {
            coEvery { repository.getHomeChannels("t_1", "dev") } returns
                NetworkResult.Failure(NetworkError.Http(404, "Not Found"))
            val vm = createViewModel()
            vm.openTask()

            assertTrue(
                vm.uiState.value.homeChannels
                    .isEmpty(),
            )
            assertNull(vm.uiState.value.toastMessage)
        }

    @Test
    fun `switching a channel on flips it at once and the server answer is read again`() =
        runTest(testDispatcher) {
            val pending = CompletableDeferred<NetworkResult<Unit>>()
            coEvery { repository.setHomeChannelSubscribed("t_1", "dev", "telegram", true) } coAnswers
                { pending.await() }
            val vm = createViewModel()
            vm.openTask()

            vm.setHomeChannelSubscribed("dev", "t_1", "telegram", true)
            testDispatcher.scheduler.runCurrent()
            assertTrue(
                vm.uiState.value.homeChannels
                    .first { it.platform == "telegram" }
                    .subscribed,
            )
            assertEquals(setOf("telegram"), vm.uiState.value.homeChannelBusy)

            coEvery { repository.getHomeChannels("t_1", "dev") } returns
                NetworkResult.Success(channels("telegram" to true, "discord" to true))
            pending.complete(NetworkResult.Success(Unit))
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue(
                vm.uiState.value.homeChannelBusy
                    .isEmpty(),
            )
            assertTrue(
                vm.uiState.value.homeChannels
                    .all { it.subscribed },
            )
            assertNull(vm.uiState.value.toastMessage)
        }

    @Test
    fun `a refused change flips the switch back and says why`() =
        runTest(testDispatcher) {
            coEvery { repository.setHomeChannelSubscribed("t_1", "dev", "discord", false) } returns
                NetworkResult.Failure(NetworkError.Http(404, "No home channel configured"))
            val vm = createViewModel()
            vm.openTask()

            vm.setHomeChannelSubscribed("dev", "t_1", "discord", false)
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue(
                vm.uiState.value.homeChannels
                    .first { it.platform == "discord" }
                    .subscribed,
            )
            assertTrue(
                vm.uiState.value.homeChannelBusy
                    .isEmpty(),
            )
            val toast = vm.uiState.value.toastMessage as UiText.Failure
            assertEquals(R.string.kanban_msg_home_channel_failed, (toast.text as UiText.Resource).id)
        }

    @Test
    fun `a change in flight and an unknown platform are not sent again`() =
        runTest(testDispatcher) {
            val pending = CompletableDeferred<NetworkResult<Unit>>()
            coEvery { repository.setHomeChannelSubscribed("t_1", "dev", "telegram", true) } coAnswers
                { pending.await() }
            val vm = createViewModel()
            vm.openTask()

            vm.setHomeChannelSubscribed("dev", "t_1", "telegram", true)
            vm.setHomeChannelSubscribed("dev", "t_1", "telegram", false)
            vm.setHomeChannelSubscribed("dev", "t_1", "slack", true)
            pending.complete(NetworkResult.Success(Unit))
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 1) { repository.setHomeChannelSubscribed("t_1", "dev", "telegram", any()) }
            coVerify(exactly = 0) { repository.setHomeChannelSubscribed(any(), any(), "slack", any()) }
        }

    @Test
    fun `opening another task clears the channels of the previous one`() =
        runTest(testDispatcher) {
            coEvery { repository.getTask("t_2", "dev", any(), any()) } returns
                NetworkResult.Success(
                    KanbanTaskDetailResponse(task = KanbanTaskFull(id = "t_2", title = "Other", status = "todo")),
                )
            coEvery { repository.getHomeChannels("t_2", "dev") } returns
                NetworkResult.Success(channels("telegram" to true))
            val vm = createViewModel()
            vm.openTask()
            assertEquals(2, vm.uiState.value.homeChannels.size)

            vm.openTask(taskId = "t_2")

            assertEquals(
                listOf("telegram" to true),
                vm.uiState.value.homeChannels
                    .map { it.platform to it.subscribed },
            )
        }

    @Test
    fun `platform names read as words`() {
        assertEquals("Telegram", homeChannelPlatformLabel("telegram"))
        assertEquals("Api server", homeChannelPlatformLabel("api_server"))
    }
}
