package io.wutz.apollo.ui.kanban

import androidx.lifecycle.viewModelScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.wutz.apollo.R
import io.wutz.apollo.data.local.InMemoryKanbanPreferencesStore
import io.wutz.apollo.data.model.BulkTaskResult
import io.wutz.apollo.data.model.BulkTasksResponse
import io.wutz.apollo.data.model.CreateBoardResponse
import io.wutz.apollo.data.model.CreateTaskBody
import io.wutz.apollo.data.model.CreateTaskResponse
import io.wutz.apollo.data.model.DeleteBoardResponse
import io.wutz.apollo.data.model.KanbanBoard
import io.wutz.apollo.data.model.KanbanBoardResponse
import io.wutz.apollo.data.model.KanbanColumn
import io.wutz.apollo.data.model.KanbanTask
import io.wutz.apollo.data.model.RenameBoardResponse
import io.wutz.apollo.data.model.TaskEstimate
import io.wutz.apollo.data.model.UpdateTaskBody
import io.wutz.apollo.data.model.UpdateTaskResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.NetworkError
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.repository.KanbanRepository
import io.wutz.apollo.data.ws.KanbanEventsClient
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class KanbanMutationTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private val mockRepository = mockk<KanbanRepository>(relaxed = true)
    private val mockEventsClient = mockk<KanbanEventsClient>(relaxed = true)
    private val preferences = InMemoryKanbanPreferencesStore()

    private val createdViewModels = mutableListOf<KanbanViewModel>()

    private fun createViewModel(): KanbanViewModel =
        KanbanViewModel(
            repository = mockRepository,
            preferences = preferences,
            eventsClientProvider = { mockEventsClient },
            endpointProvider = { "http://127.0.0.1:9119" },
        ).also {
            // Keep all VM work on the test scheduler; real Dispatchers.IO races resetMain().
            it.ioDispatcher = testDispatcher
            createdViewModels += it
        }

    @Before
    fun setUp() {
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockk(relaxed = true)
    }

    @After
    fun tearDown() {
        testDispatcher.scheduler.advanceUntilIdle()
        createdViewModels.forEach { it.viewModelScope.cancel() }
        createdViewModels.clear()
        testDispatcher.scheduler.advanceUntilIdle()
        unmockkObject(ApiClient)
    }

    @Test
    fun testCreateTaskSuccessWithWarning() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            val newTask = KanbanTask(id = "t_100", title = "New task", status = "todo")

            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))
            coEvery { mockRepository.createTask("dev", any()) } returns
                NetworkResult.Success(CreateTaskResponse(task = newTask, warning = "Dispatcher not running"))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            vm.createTask("New task", "Description", "todo")
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify {
                mockRepository.createTask(
                    "dev",
                    match { it.title == "New task" && it.body == "Description" },
                )
            }
            assertEquals(
                UiText.res(R.string.kanban_msg_task_created_warning, "Dispatcher not running"),
                vm.uiState.value.toastMessage,
            )
        }

    @Test
    fun testCreateTaskFailurePreservesStateAndShowsToast() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))
            coEvery { mockRepository.createTask("dev", any()) } returns
                NetworkResult.Failure(NetworkError.Http(400, "Validation failed"))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            vm.createTask("Bad task", null, "todo")
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(
                UiText.failure(R.string.kanban_msg_task_create_failed, UiText.raw("Validation failed")),
                vm.uiState.value.toastMessage,
            )
            assertFalse(vm.uiState.value.isCreatingTask)
        }

    @Test
    fun testMoveTaskUpdatesBothTasksAndColumnsOptimistically() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            val task = KanbanTask(id = "t_1", title = "Task 1", status = "todo")
            val colTodo = KanbanColumn("todo", listOf(task))
            val colReady = KanbanColumn("ready", emptyList())

            val deferred = CompletableDeferred<NetworkResult<UpdateTaskResponse>>()

            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(colTodo, colReady)))
            coEvery { mockRepository.updateTask("t_1", "dev", any()) } coAnswers { deferred.await() }

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            // Initiate move
            vm.moveTask(task, KanbanTaskAction.READY)

            // Optimistic check: both tasks AND columns must reflect "ready"!
            assertEquals(
                "ready",
                vm.uiState.value.tasks
                    .first { it.id == "t_1" }
                    .status,
            )
            assertTrue(
                vm.uiState.value.columns
                    .first { it.name == "todo" }
                    .tasks
                    .none { it.id == "t_1" },
            )
            assertTrue(
                vm.uiState.value.columns
                    .first { it.name == "ready" }
                    .tasks
                    .any { it.id == "t_1" },
            )
            assertTrue(
                vm.uiState.value.operatingTaskIds
                    .contains("t_1"),
            )

            // Complete network call
            deferred.complete(NetworkResult.Success(UpdateTaskResponse(task = task.copy(status = "ready"))))
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(
                    KanbanBoardResponse(
                        columns =
                            listOf(
                                KanbanColumn("todo", emptyList()),
                                KanbanColumn("ready", listOf(task.copy(status = "ready"))),
                            ),
                    ),
                )
            testDispatcher.scheduler.advanceUntilIdle()

            assertFalse(
                vm.uiState.value.operatingTaskIds
                    .contains("t_1"),
            )
            assertEquals(
                "ready",
                vm.uiState.value.tasks
                    .first { it.id == "t_1" }
                    .status,
            )
        }

    @Test
    fun testMoveTaskFailureRevertsTasksAndColumns() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            val task = KanbanTask(id = "t_1", title = "Task 1", status = "todo")
            val colTodo = KanbanColumn("todo", listOf(task))
            val colReady = KanbanColumn("ready", emptyList())

            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(colTodo, colReady)))
            coEvery { mockRepository.updateTask("t_1", "dev", any()) } returns
                NetworkResult.Failure(NetworkError.Http(409, "Parent blocked"))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            vm.moveTask(task, KanbanTaskAction.READY)
            testDispatcher.scheduler.advanceUntilIdle()

            // Reverted back to "todo" in both tasks and columns!
            assertEquals(
                "todo",
                vm.uiState.value.tasks
                    .first { it.id == "t_1" }
                    .status,
            )
            assertTrue(
                vm.uiState.value.columns
                    .first { it.name == "todo" }
                    .tasks
                    .any { it.id == "t_1" },
            )
            assertTrue(
                vm.uiState.value.columns
                    .first { it.name == "ready" }
                    .tasks
                    .none { it.id == "t_1" },
            )
            assertEquals(
                UiText.failure(R.string.kanban_msg_move_failed, UiText.raw("Parent blocked")),
                vm.uiState.value.toastMessage,
            )
            assertFalse(
                vm.uiState.value.operatingTaskIds
                    .contains("t_1"),
            )
        }

    @Test
    fun testDuplicateConcurrentMoveIgnored() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            val task = KanbanTask(id = "t_1", title = "Task 1", status = "todo")
            val colTodo = KanbanColumn("todo", listOf(task))

            val deferred = CompletableDeferred<NetworkResult<UpdateTaskResponse>>()
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(colTodo)))
            coEvery { mockRepository.updateTask("t_1", "dev", any()) } coAnswers { deferred.await() }

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            // First tap
            vm.moveTask(task, KanbanTaskAction.READY)
            // Second duplicate tap while in-flight
            vm.moveTask(task, KanbanTaskAction.ARCHIVE)

            testDispatcher.scheduler.runCurrent()

            // Only 1 updateTask call initiated
            coVerify(exactly = 1) { mockRepository.updateTask("t_1", "dev", any()) }
        }

    @Test
    fun testCreateTaskWithFullOptionsAndStatusAlignment() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            val returnedTask = KanbanTask(id = "t_101", title = "Complex Task", status = "ready")

            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))
            coEvery { mockRepository.createTask("dev", any()) } returns
                NetworkResult.Success(CreateTaskResponse(task = returnedTask))
            coEvery { mockRepository.updateTask("t_101", "dev", any()) } returns
                NetworkResult.Success(UpdateTaskResponse(task = returnedTask.copy(status = "todo")))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            val body =
                CreateTaskBody(
                    title = "Complex Task",
                    body = "Rich spec",
                    assignee = "reviewer",
                    priority = 2,
                    goalMode = true,
                    modelOverride = "claude-3-5-sonnet",
                    providerOverride = "anthropic",
                    reasoningEffort = "high",
                    skills = listOf("kotlin", "compose"),
                    parents = listOf("t_parent"),
                    workspaceKind = "worktree",
                )

            vm.createTask(body = body, targetStatus = "todo")
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify {
                mockRepository.createTask(
                    "dev",
                    match {
                        it.title == "Complex Task" &&
                            it.body == "Rich spec" &&
                            it.assignee == "reviewer" &&
                            it.priority == 2 &&
                            it.goalMode &&
                            it.modelOverride == "claude-3-5-sonnet" &&
                            it.providerOverride == "anthropic" &&
                            it.reasoningEffort == "high" &&
                            it.skills == listOf("kotlin", "compose") &&
                            it.parents == listOf("t_parent") &&
                            it.workspaceKind == "worktree"
                    },
                )
            }

            // Since backend returned "ready" but user wanted "todo", status alignment update is sent
            coVerify {
                mockRepository.updateTask(
                    "t_101",
                    "dev",
                    match { it.status == "todo" },
                )
            }
        }

    @Test
    fun testLoadProfilesPopulatesState() =
        runTest(testDispatcher) {
            val profiles =
                listOf(
                    io.wutz.apollo.data.model
                        .KanbanProfile(name = "researcher", model = "gpt-4o"),
                    io.wutz.apollo.data.model
                        .KanbanProfile(name = "reviewer", model = "claude-3-5-sonnet"),
                )
            coEvery { mockRepository.getProfiles() } returns
                NetworkResult.Success(
                    io.wutz.apollo.data.model
                        .KanbanProfilesResponse(profiles),
                )

            val vm = createViewModel()
            vm.loadProfiles()
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(2, vm.uiState.value.profiles.size)
            assertEquals(
                "researcher",
                vm.uiState.value.profiles[0]
                    .name,
            )
            assertEquals(
                "reviewer",
                vm.uiState.value.profiles[1]
                    .name,
            )
        }

    @Test
    fun testCreateBoardSuccess() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "sprint-2", name = "Sprint 2")
            coEvery { mockRepository.createBoard(any()) } returns
                NetworkResult.Success(CreateBoardResponse(board = board))
            coEvery { mockRepository.getBoards() } returns
                NetworkResult.Success(
                    io.wutz.apollo.data.model
                        .KanbanBoardsResponse(listOf(board), "sprint-2"),
                )

            val vm = createViewModel()
            vm.createBoard(slug = "sprint-2", name = "Sprint 2", description = "Next cycle")
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify {
                mockRepository.createBoard(
                    match {
                        it.slug == "sprint-2" && it.name == "Sprint 2" && it.description == "Next cycle"
                    },
                )
            }
            assertEquals(UiText.res(R.string.kanban_msg_board_created, "Sprint 2"), vm.uiState.value.toastMessage)
        }

    @Test
    fun testBulkAssignUsesReclaimAndRetainsOnlyFailures() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))
            coEvery { mockRepository.bulkTasks("dev", any()) } returns
                NetworkResult.Success(
                    BulkTasksResponse(
                        results =
                            listOf(
                                BulkTaskResult("t_1", ok = true),
                                BulkTaskResult("t_2", ok = false, error = "locked"),
                            ),
                    ),
                )

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            var failedIds = emptySet<String>()
            vm.bulkAssign(listOf("t_1", "t_2"), assignee = null) { failedIds = it }
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify {
                mockRepository.bulkTasks(
                    "dev",
                    match { it.ids == listOf("t_1", "t_2") && it.assignee == "" && it.reclaimFirst },
                )
            }
            assertEquals(setOf("t_2"), failedIds)
        }

    @Test
    fun testRenameBoardSuccess() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev Renamed")
            coEvery { mockRepository.updateBoard("dev", any()) } returns
                NetworkResult.Success(RenameBoardResponse(board = board))
            coEvery { mockRepository.getBoards() } returns
                NetworkResult.Success(
                    io.wutz.apollo.data.model
                        .KanbanBoardsResponse(listOf(board), "dev"),
                )

            val vm = createViewModel()
            vm.renameBoard("dev", "Dev Renamed")
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify {
                mockRepository.updateBoard("dev", match { it.name == "Dev Renamed" })
            }
            assertEquals(UiText.res(R.string.kanban_msg_board_updated, "Dev Renamed"), vm.uiState.value.toastMessage)
        }

    @Test
    fun testDeleteBoardSuccess() =
        runTest(testDispatcher) {
            coEvery { mockRepository.deleteBoard("old-board", delete = false) } returns
                NetworkResult.Success(DeleteBoardResponse(current = null))
            coEvery { mockRepository.getBoards(any()) } returns
                NetworkResult.Success(
                    io.wutz.apollo.data.model
                        .KanbanBoardsResponse(emptyList(), null),
                )

            val vm = createViewModel()
            preferences.setSelectedBoard("http://127.0.0.1:9119", "old-board")
            vm.deleteBoard("old-board")
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify { mockRepository.deleteBoard("old-board", delete = false) }
            assertEquals(UiText.res(R.string.kanban_msg_board_archived), vm.uiState.value.toastMessage)
            assertEquals(null, preferences.getSelectedBoard("http://127.0.0.1:9119"))
        }

    @Test
    fun testDeleteDefaultBoardRefused() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            vm.deleteBoard("default")
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 0) { mockRepository.deleteBoard(any(), any()) }
            assertEquals(
                UiText.res(R.string.kanban_msg_default_board_protected),
                vm.uiState.value.toastMessage,
            )
        }

    @Test
    fun testSetIncludeArchivedTogglesAndReloadsBoard() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard(board = "dev", includeArchived = any(), any()) } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            vm.setIncludeArchived(true)
            testDispatcher.scheduler.advanceUntilIdle()

            assertTrue(vm.uiState.value.includeArchived)
            coVerify { mockRepository.getBoard(board = "dev", includeArchived = true, any()) }

            vm.setIncludeArchived(false)
            testDispatcher.scheduler.advanceUntilIdle()

            assertFalse(vm.uiState.value.includeArchived)
            coVerify { mockRepository.getBoard(board = "dev", includeArchived = false, any()) }
        }

    @Test
    fun testBulkMovePartialFailureKeepsFailedIds() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard("dev", any(), any()) } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("done", emptyList()))))
            coEvery { mockRepository.bulkTasks("dev", any()) } returns
                NetworkResult.Success(
                    BulkTasksResponse(
                        listOf(
                            BulkTaskResult("t_1", true),
                            BulkTaskResult("t_2", false, "Conflict"),
                        ),
                    ),
                )

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            var reportedFailed: Set<String>? = null
            vm.bulkMove(listOf("t_1", "t_2"), "done", summary = "Finished selected tasks") { failed ->
                reportedFailed = failed
            }
            testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(setOf("t_2"), reportedFailed)
            assertEquals(
                UiText.Failure(UiText.plural(R.plurals.kanban_msg_bulk_moved_partial, 1, 1, 1, UiText.raw("Conflict"))),
                vm.uiState.value.toastMessage,
            )
        }

    @Test
    fun testCreateBoardWithProject() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "scoped", name = "Scoped", projectId = "proj-123")
            coEvery { mockRepository.createBoard(any()) } returns
                NetworkResult.Success(CreateBoardResponse(board = board))
            coEvery { mockRepository.getBoards(any()) } returns
                NetworkResult.Success(
                    io.wutz.apollo.data.model
                        .KanbanBoardsResponse(listOf(board), "scoped"),
                )

            val vm = createViewModel()
            vm.createBoard(slug = "scoped", name = "Scoped", projectId = "proj-123")
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify {
                mockRepository.createBoard(
                    match { it.slug == "scoped" && it.projectId == "proj-123" },
                )
            }
        }

    @Test
    fun testBulkMoveTasksSuccess() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("done", emptyList()))))
            coEvery { mockRepository.bulkTasks("dev", any()) } returns
                NetworkResult.Success(
                    BulkTasksResponse(
                        listOf(
                            BulkTaskResult("t_1", true),
                            BulkTaskResult("t_2", true),
                        ),
                    ),
                )

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            vm.bulkMove(listOf("t_1", "t_2"), "done", summary = "Finished selected tasks")
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify {
                mockRepository.bulkTasks(
                    "dev",
                    match {
                        it.ids == listOf("t_1", "t_2") &&
                            it.status == "done" &&
                            it.summary == "Finished selected tasks" &&
                            it.result == "Finished selected tasks"
                    },
                )
            }
            assertEquals(
                UiText.plural(R.plurals.kanban_msg_bulk_moved, 2, 2, "done"),
                vm.uiState.value.toastMessage,
            )
        }

    @Test
    fun testBulkMoveToDoneRejectsEmptyCompletionEvidence() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("done", emptyList()))))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            var reportedFailed: Set<String>? = null
            vm.bulkMove(listOf("t_1", "t_2"), "done", summary = "   ") { failed ->
                reportedFailed = failed
            }
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify(exactly = 0) { mockRepository.bulkTasks(any(), any()) }
            assertEquals(setOf("t_1", "t_2"), reportedFailed)
            assertEquals(UiText.res(R.string.kanban_msg_completion_summary_required), vm.uiState.value.toastMessage)
        }

    @Test
    fun testBulkRequestFailureReportsEveryTaskAsFailed() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))
            coEvery { mockRepository.bulkTasks("dev", any()) } returns
                NetworkResult.Failure(NetworkError.Http(503, "down"))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            val cases: List<Triple<Int, String, (KanbanViewModel, (Set<String>) -> Unit) -> Unit>> =
                listOf(
                    Triple(R.string.kanban_msg_bulk_move_failed, "bulkMove") { vm, done ->
                        vm.bulkMove(listOf("t_1", "t_2"), "ready", onComplete = done)
                    },
                    Triple(R.string.kanban_msg_bulk_archive_failed, "bulkArchive") { vm, done ->
                        vm.bulkArchive(listOf("t_1", "t_2"), onComplete = done)
                    },
                    Triple(R.string.kanban_msg_bulk_assign_failed, "bulkAssign") { vm, done ->
                        vm.bulkAssign(listOf("t_1", "t_2"), "coder", onComplete = done)
                    },
                )
            for ((messageRes, name, run) in cases) {
                var failed: Set<String>? = null
                run(vm) { failed = it }
                testDispatcher.scheduler.advanceUntilIdle()
                assertEquals(name, setOf("t_1", "t_2"), failed)
                assertEquals(name, UiText.failure(messageRes, UiText.raw("down")), vm.uiState.value.toastMessage)
                assertFalse(name, vm.uiState.value.isLoading)
            }
        }

    @Test
    fun testBulkDeleteReportsAllAndPartialFailures() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))
            coEvery { mockRepository.deleteTask("t_1", "dev") } returns NetworkResult.Success(Unit)
            coEvery { mockRepository.deleteTask("t_2", "dev") } returns
                NetworkResult.Failure(NetworkError.Http(409, "locked"))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            var failed: Set<String>? = null
            vm.bulkDelete(listOf("t_1", "t_2")) { failed = it }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(setOf("t_2"), failed)
            assertEquals(
                UiText.Failure(UiText.plural(R.plurals.kanban_msg_bulk_deleted_partial, 1, 1, 1, UiText.raw("locked"))),
                vm.uiState.value.toastMessage,
            )

            vm.bulkDelete(listOf("t_2")) { failed = it }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(setOf("t_2"), failed)
            assertEquals(
                UiText.failure(R.string.kanban_msg_bulk_delete_failed_all, UiText.raw("locked")),
                vm.uiState.value.toastMessage,
            )
        }

    @Test
    fun testBulkArchiveTasksSuccess() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))
            coEvery { mockRepository.bulkTasks("dev", any()) } returns
                NetworkResult.Success(
                    BulkTasksResponse(
                        listOf(
                            BulkTaskResult("t_1", true),
                        ),
                    ),
                )

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            vm.bulkArchive(listOf("t_1"))
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify {
                mockRepository.bulkTasks(
                    "dev",
                    match { it.ids == listOf("t_1") && it.archive },
                )
            }
            assertEquals(UiText.plural(R.plurals.kanban_msg_bulk_archived, 1), vm.uiState.value.toastMessage)
        }

    @Test
    fun testEstimateNewTaskSuccess() =
        runTest(testDispatcher) {
            coEvery { mockRepository.estimateNew("Title", "Body") } returns
                NetworkResult.Success(TaskEstimate(ok = true, estTokens = 1200, complexity = "low"))

            val vm = createViewModel()
            val estimate = vm.estimateNewTask("Title", "Body")

            assertEquals(1200, estimate?.estTokens)
            assertEquals("low", estimate?.complexity)
        }

    @Test
    fun testSuccessfulTaskMutationsClearTheLoadingSpinner() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            val task = KanbanTask(id = "t_1", title = "Task", status = "todo")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", listOf(task)))))
            coEvery { mockRepository.deleteTask("t_1", "dev") } returns NetworkResult.Success(Unit)
            coEvery { mockRepository.bulkTasks("dev", any()) } returns
                NetworkResult.Success(BulkTasksResponse(results = listOf(BulkTaskResult("t_1", ok = true))))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()

            val mutations: List<Pair<String, (KanbanViewModel) -> Unit>> =
                listOf(
                    "deleteTask" to { it.deleteTask("t_1") },
                    "bulkDelete" to { it.bulkDelete(listOf("t_1")) },
                    "bulkMove" to { it.bulkMove(listOf("t_1"), "ready") },
                    "bulkArchive" to { it.bulkArchive(listOf("t_1")) },
                    "bulkAssign" to { it.bulkAssign(listOf("t_1"), "coder") },
                )
            for ((name, mutate) in mutations) {
                mutate(vm)
                testDispatcher.scheduler.advanceUntilIdle()
                assertFalse("$name left the board behind a spinner", vm.uiState.value.isLoading)
            }
        }

    @Test
    fun testBoardCreateClearsSpinnerWhenTheBoardListReloadFails() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            val task = KanbanTask(id = "t_1", title = "Task", status = "todo")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", listOf(task)))))
            coEvery { mockRepository.createBoard(any()) } returns
                NetworkResult.Success(CreateBoardResponse(board = KanbanBoard(id = "next", name = "Next")))
            coEvery { mockRepository.getBoards() } returns NetworkResult.Failure(NetworkError.Http(503, "down"))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()
            vm.createBoard(slug = "next")
            testDispatcher.scheduler.advanceUntilIdle()

            assertFalse(vm.uiState.value.isLoading)
        }

    @Test
    fun testCreateTaskReportsFailedMoveToTargetColumn() =
        runTest(testDispatcher) {
            val board = KanbanBoard(id = "dev", name = "Dev")
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))
            coEvery { mockRepository.createTask("dev", any()) } returns
                NetworkResult.Success(
                    CreateTaskResponse(task = KanbanTask(id = "t_9", title = "New", status = "todo")),
                )
            coEvery { mockRepository.updateTask("t_9", "dev", any()) } returns
                NetworkResult.Failure(NetworkError.Http(409, "blocked by parent"))

            val vm = createViewModel()
            vm.selectBoard(board)
            testDispatcher.scheduler.advanceUntilIdle()
            vm.createTask("New", null, "ready")
            testDispatcher.scheduler.advanceUntilIdle()

            coVerify { mockRepository.updateTask("t_9", "dev", match { it.status == "ready" }) }
            assertEquals(
                UiText.failure(R.string.kanban_msg_task_created_move_failed, "ready", UiText.raw("blocked by parent")),
                vm.uiState.value.toastMessage,
            )
            assertFalse(vm.uiState.value.isCreatingTask)
        }

    @Test
    fun testCreateTaskReportsCreationOnlyOnSuccess() =
        runTest(testDispatcher) {
            coEvery { mockRepository.getBoard("dev") } returns
                NetworkResult.Success(KanbanBoardResponse(columns = listOf(KanbanColumn("todo", emptyList()))))
            coEvery { mockRepository.createTask("dev", any()) } returns
                NetworkResult.Failure(NetworkError.Http(400, "Validation failed"))
            val vm = createViewModel()
            vm.selectBoard(KanbanBoard(id = "dev", name = "Dev"))
            testDispatcher.scheduler.advanceUntilIdle()
            var created = 0

            vm.createTask(CreateTaskBody(title = "Task"), "todo") { created++ }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(0, created)

            coEvery { mockRepository.createTask("dev", any()) } returns
                NetworkResult.Success(
                    CreateTaskResponse(task = KanbanTask(id = "t_1", title = "Task", status = "todo")),
                )
            vm.createTask(CreateTaskBody(title = "Task"), "todo") { created++ }
            testDispatcher.scheduler.advanceUntilIdle()
            assertEquals(1, created)
        }
}
