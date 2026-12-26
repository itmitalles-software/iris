package io.wutz.apollo.data.repository

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.wutz.apollo.data.model.ActiveWorkersResponse
import io.wutz.apollo.data.model.AttachmentListResponse
import io.wutz.apollo.data.model.AttachmentUploadResponse
import io.wutz.apollo.data.model.AutoDescribeResponse
import io.wutz.apollo.data.model.BoardExportResult
import io.wutz.apollo.data.model.BoardImportResult
import io.wutz.apollo.data.model.BulkTasksBody
import io.wutz.apollo.data.model.BulkTasksResponse
import io.wutz.apollo.data.model.CreateBoardBody
import io.wutz.apollo.data.model.CreateBoardResponse
import io.wutz.apollo.data.model.CreateTaskBody
import io.wutz.apollo.data.model.CreateTaskResponse
import io.wutz.apollo.data.model.DecomposeTaskResponse
import io.wutz.apollo.data.model.DeleteAttachmentResponse
import io.wutz.apollo.data.model.DeleteBoardResponse
import io.wutz.apollo.data.model.DispatchResult
import io.wutz.apollo.data.model.ExportBoardBody
import io.wutz.apollo.data.model.ImportBoardBody
import io.wutz.apollo.data.model.KanbanBoardResponse
import io.wutz.apollo.data.model.KanbanBoardsResponse
import io.wutz.apollo.data.model.KanbanHomeChannelsResponse
import io.wutz.apollo.data.model.KanbanProfilesResponse
import io.wutz.apollo.data.model.KanbanProjectsResponse
import io.wutz.apollo.data.model.KanbanRun
import io.wutz.apollo.data.model.KanbanRunInspection
import io.wutz.apollo.data.model.KanbanRunResponse
import io.wutz.apollo.data.model.KanbanTask
import io.wutz.apollo.data.model.KanbanTaskDetailResponse
import io.wutz.apollo.data.model.ManagedFileActionResponse
import io.wutz.apollo.data.model.ManagedFileDelete
import io.wutz.apollo.data.model.ManagedFileEntry
import io.wutz.apollo.data.model.OrchestrationSettings
import io.wutz.apollo.data.model.OrchestrationSettingsUpdate
import io.wutz.apollo.data.model.ReassignTaskBody
import io.wutz.apollo.data.model.ReassignTaskResponse
import io.wutz.apollo.data.model.ReclaimTaskBody
import io.wutz.apollo.data.model.ReclaimTaskResponse
import io.wutz.apollo.data.model.RenameBoardBody
import io.wutz.apollo.data.model.RenameBoardResponse
import io.wutz.apollo.data.model.SpecifyTaskResponse
import io.wutz.apollo.data.model.TaskEstimate
import io.wutz.apollo.data.model.TaskLinkResponse
import io.wutz.apollo.data.model.TerminateRunResponse
import io.wutz.apollo.data.model.UpdateTaskBody
import io.wutz.apollo.data.model.UpdateTaskResponse
import io.wutz.apollo.data.model.WorkerLog
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.KanbanApiService
import io.wutz.apollo.data.remote.NetworkResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class KanbanRepositoryTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private val mockApi = mockk<KanbanApiService>(relaxed = true)
    private val mockFilesApi = mockk<HermesApiService>(relaxed = true)
    private val nudgedBoards = mutableListOf<String?>()
    private lateinit var repository: KanbanRepository

    private fun recordingNudger(into: MutableList<String?>) =
        object : KanbanDispatcherNudger {
            override fun scheduleNudge(board: String?) {
                into += board
            }
        }

    @Before
    fun setUp() {
        nudgedBoards.clear()
        repository =
            KanbanRepositoryImpl(
                apiProvider = { mockApi },
                ioDispatcher = testDispatcher,
                nudger = recordingNudger(nudgedBoards),
                filesApiProvider = { mockFilesApi },
            )
    }

    @Test
    fun testGetBoardsPassesIncludeArchived() =
        runTest(testDispatcher) {
            coEvery { mockApi.getBoards(true) } returns Response.success(KanbanBoardsResponse())
            val result = repository.getBoards(includeArchived = true)
            assertTrue(result is NetworkResult.Success)
            coVerify { mockApi.getBoards(true) }
        }

    @Test
    fun testGetBoardScopedPassesBoardAndTenant() =
        runTest(testDispatcher) {
            coEvery {
                mockApi.getBoard(
                    board = "custom",
                    includeArchived = false,
                    tenant = "team-a",
                )
            } returns Response.success(KanbanBoardResponse())

            val result = repository.getBoard(board = "custom", includeArchived = false, tenant = "team-a")
            assertTrue(result is NetworkResult.Success)
            coVerify { mockApi.getBoard(board = "custom", includeArchived = false, tenant = "team-a") }
        }

    @Test
    fun testBoardCrudAndArchiveTransferMethods() =
        runTest(testDispatcher) {
            val createBody = CreateBoardBody(slug = "ops", name = "Ops")
            val renameBody = RenameBoardBody(name = "Ops 2")
            val exportBody = ExportBoardBody(output = "ops.tar.gz")
            val importBody = ImportBoardBody(archive = "uploads/ops.tar.gz", slug = "ops")
            coEvery { mockApi.createBoard(createBody) } returns Response.success(CreateBoardResponse(current = "ops"))
            coEvery { mockApi.updateBoard("ops", renameBody) } returns Response.success(RenameBoardResponse())
            coEvery { mockApi.deleteBoard("ops", true) } returns Response.success(DeleteBoardResponse(current = "main"))
            coEvery { mockApi.exportBoard("ops", exportBody) } returns
                Response.success(BoardExportResult(board = "ops", archive = "ops.tar.gz"))
            coEvery { mockApi.importBoard(importBody) } returns Response.success(BoardImportResult(board = "ops"))
            coEvery { mockFilesApi.deleteManagedFile(ManagedFileDelete("uploads/ops.tar.gz")) } returns
                Response.success(ManagedFileActionResponse(ok = true))

            assertEquals("ops", (repository.createBoard(createBody) as NetworkResult.Success).data.current)
            assertTrue(repository.updateBoard("ops", renameBody) is NetworkResult.Success)
            assertEquals("main", (repository.deleteBoard("ops", true) as NetworkResult.Success).data.current)
            assertEquals(
                "ops.tar.gz",
                (repository.exportBoard("ops", exportBody) as NetworkResult.Success).data.archive,
            )
            assertEquals("ops", (repository.importBoard(importBody) as NetworkResult.Success).data.board)
            assertTrue(repository.deleteImportArchive("uploads/ops.tar.gz") is NetworkResult.Success)
        }

    @Test
    fun testUploadImportArchivePathFallbackAndFailure() =
        runTest(testDispatcher) {
            val body = "zip".toRequestBody()
            coEvery { mockFilesApi.uploadManagedFileStream(any(), any(), any()) } returnsMany
                listOf(
                    Response.success(ManagedFileActionResponse(entry = ManagedFileEntry(path = "from-entry"))),
                    Response.success(ManagedFileActionResponse(path = "from-data")),
                    Response.success(ManagedFileActionResponse()),
                    Response.error(500, "err".toResponseBody()),
                )

            assertEquals(
                "from-entry",
                (repository.uploadImportArchive("fallback", "a.tar", body) as NetworkResult.Success).data,
            )
            assertEquals(
                "from-data",
                (repository.uploadImportArchive("fallback", "a.tar", body) as NetworkResult.Success).data,
            )
            assertEquals(
                "fallback",
                (repository.uploadImportArchive("fallback", "a.tar", body) as NetworkResult.Success).data,
            )
            assertTrue(repository.uploadImportArchive("fallback", "a.tar", body) is NetworkResult.Failure)
        }

    @Test
    fun testCreateUpdateDeleteTaskScopeAndNudge() =
        runTest(testDispatcher) {
            val createBody = CreateTaskBody(title = "New Task")
            val updateBody = UpdateTaskBody(status = "ready")
            coEvery { mockApi.createTask(board = "ops", body = createBody) } returns
                Response.success(
                    CreateTaskResponse(task = KanbanTask(id = "t_1", title = "New Task", status = "triage")),
                )
            coEvery { mockApi.updateTask(taskId = "t_1", board = "ops", body = updateBody) } returns
                Response.success(
                    UpdateTaskResponse(task = KanbanTask(id = "t_1", title = "New Task", status = "ready")),
                )
            coEvery { mockApi.deleteTask(taskId = "t_1", board = "ops") } returns Response.success(Unit)

            assertEquals("t_1", (repository.createTask("ops", createBody) as NetworkResult.Success).data.task?.id)
            assertEquals(
                "ready",
                (repository.updateTask("t_1", "ops", updateBody) as NetworkResult.Success).data.task?.status,
            )
            assertTrue(repository.deleteTask("t_1", "ops") is NetworkResult.Success)
            assertEquals(listOf<String?>("ops", "ops", "ops"), nudgedBoards)
        }

    @Test
    fun testTaskDetailBulkCommentReassignReclaimLogAndEstimate() =
        runTest(testDispatcher) {
            val detail = KanbanTaskDetailResponse(task = mockk(relaxed = true))
            val bulkBody = BulkTasksBody(ids = listOf("t_1"), status = "done")
            coEvery { mockApi.getTask("t_1", "ops", "rt", "rn") } returns Response.success(detail)
            coEvery { mockApi.bulkTasks("ops", bulkBody) } returnsMany
                listOf(
                    Response.success(BulkTasksResponse()),
                    Response.error(500, "err".toResponseBody()),
                )
            coEvery {
                mockApi.addComment("t_1", "ops", mapOf("body" to "hi", "author" to "mobile"))
            } returns Response.success(Unit)
            coEvery {
                mockApi.reassignTask("t_1", "ops", ReassignTaskBody(profile = "worker", reclaimFirst = false))
            } returns Response.success(ReassignTaskResponse(taskId = "t_1", assignee = "worker"))
            coEvery {
                mockApi.reclaimTask("t_1", "ops", ReclaimTaskBody(reason = "stale"))
            } returns Response.success(ReclaimTaskResponse(taskId = "t_1"))
            coEvery { mockApi.getTaskLog("t_1", 1024, "ops") } returns
                Response.success(WorkerLog(taskId = "t_1", content = "ok"))
            coEvery { mockApi.estimateTask("t_1", "ops") } returns Response.success(TaskEstimate(ok = true))
            coEvery { mockApi.estimateNew(mapOf("title" to "Only title")) } returns
                Response.success(TaskEstimate(ok = true))
            coEvery { mockApi.estimateNew(mapOf("title" to "With body", "body" to "details")) } returns
                Response.success(TaskEstimate(ok = true))

            assertTrue(repository.getTask("t_1", "ops", "rt", "rn") is NetworkResult.Success)
            assertTrue(repository.bulkTasks("ops", bulkBody) is NetworkResult.Success)
            assertTrue(repository.bulkTasks("ops", bulkBody) is NetworkResult.Failure)
            assertTrue(repository.addComment("t_1", "ops", "hi") is NetworkResult.Success)
            assertEquals(
                "worker",
                (repository.reassignTask("t_1", "ops", "worker", reclaimFirst = false) as NetworkResult.Success)
                    .data.assignee,
            )
            assertTrue(repository.reclaimTask("t_1", "ops", "stale") is NetworkResult.Success)
            assertEquals("ok", (repository.getTaskLog("t_1", "ops", 1024) as NetworkResult.Success).data.content)
            assertTrue(repository.estimateTask("t_1", "ops") is NetworkResult.Success)
            assertTrue(repository.estimateNew("Only title", "  ") is NetworkResult.Success)
            assertTrue(repository.estimateNew("With body", "details") is NetworkResult.Success)
            // bulk (success only), reassign, reclaim -> 3 nudges.
            assertEquals(listOf<String?>("ops", "ops", "ops"), nudgedBoards)
        }

    @Test
    fun testAttachmentsWorkersRunsProfilesOrchestrationProjectsAndDispatcher() =
        runTest(testDispatcher) {
            val part = MultipartBody.Part.createFormData("file", "a.txt", "data".toRequestBody())
            val run = KanbanRun(id = 7L, status = "running")
            val orch = OrchestrationSettings()
            val orchUpdate = OrchestrationSettingsUpdate(autoDecompose = false)
            coEvery { mockApi.uploadAttachment("t_1", "ops", part) } returns
                Response.success(AttachmentUploadResponse())
            coEvery { mockApi.listAttachments("t_1", "ops") } returns Response.success(AttachmentListResponse())
            coEvery { mockApi.downloadAttachment(9L, "ops") } returns Response.success("bin".toResponseBody())
            coEvery { mockApi.getActiveWorkers("ops") } returns Response.success(ActiveWorkersResponse(checkedAt = 1L))
            coEvery { mockApi.getRun(7L, "ops") } returns Response.success(KanbanRunResponse(run = run))
            coEvery { mockApi.inspectRun(7L, "ops") } returns
                Response.success(KanbanRunInspection(runId = 7L, alive = true))
            coEvery { mockApi.terminateRun(7L, "ops", any()) } returnsMany
                listOf(
                    Response.success(TerminateRunResponse(ok = false, runId = 7L, taskId = "t_1")),
                    Response.success(TerminateRunResponse(ok = true, runId = 7L, taskId = "t_1")),
                )
            coEvery { mockApi.getKanbanProfiles() } returns Response.success(KanbanProfilesResponse())
            coEvery { mockApi.updateProfileDescription("p1", mapOf("description" to "desc")) } returns
                Response.success(Unit)
            coEvery { mockApi.autoDescribeProfile("p1") } returns
                Response.success(AutoDescribeResponse(ok = true, description = "auto"))
            coEvery { mockApi.getOrchestration() } returns Response.success(orch)
            coEvery { mockApi.updateOrchestration(orchUpdate) } returns Response.success(orch)
            coEvery { mockApi.getProjects() } returns Response.success(KanbanProjectsResponse())
            coEvery { mockApi.nudgeDispatcher("ops") } returns Response.success(DispatchResult())

            assertTrue(repository.uploadAttachment("t_1", "ops", part) is NetworkResult.Success)
            assertTrue(repository.listAttachments("t_1", "ops") is NetworkResult.Success)
            assertTrue(repository.downloadAttachment(9L, "ops") is NetworkResult.Success)
            assertTrue(repository.getActiveWorkers("ops") is NetworkResult.Success)
            assertEquals(7L, (repository.getRun(7L, "ops") as NetworkResult.Success).data.run.id)
            assertTrue((repository.inspectRun(7L, "ops") as NetworkResult.Success).data.alive)
            assertTrue(repository.terminateRun(7L, "ops") is NetworkResult.Success)
            assertTrue(nudgedBoards.isEmpty())
            assertTrue(repository.terminateRun(7L, "ops") is NetworkResult.Success)
            assertEquals(listOf<String?>("ops"), nudgedBoards)
            assertTrue(repository.getProfiles() is NetworkResult.Success)
            assertTrue(repository.updateProfileDescription("p1", "desc") is NetworkResult.Success)
            assertEquals("auto", (repository.autoDescribeProfile("p1") as NetworkResult.Success).data.description)
            assertTrue(repository.getOrchestration() is NetworkResult.Success)
            assertTrue(repository.updateOrchestration(orchUpdate) is NetworkResult.Success)
            assertTrue(repository.getProjects() is NetworkResult.Success)
            assertTrue(repository.nudgeDispatcher("ops") is NetworkResult.Success)
        }

    @Test
    fun testHttpErrorWrapsFailure() =
        runTest(testDispatcher) {
            coEvery { mockApi.getBoard("missing", false, null) } returns
                Response.error(404, "Not Found".toResponseBody())

            val result = repository.getBoard("missing")
            assertTrue(result is NetworkResult.Failure)
        }

    @Test
    fun testNewTaskOperationsCarryBoardAndTypedResults() =
        runTest(testDispatcher) {
            coEvery { mockApi.deleteAttachment(9L, "ops") } returns
                Response.success(DeleteAttachmentResponse(ok = true, id = 9L))
            coEvery { mockApi.terminateRun(7L, "ops", any()) } returns
                Response.success(TerminateRunResponse(ok = true, runId = 7L, taskId = "t_1"))
            coEvery { mockApi.specifyTask("t_1", "ops", any()) } returns
                Response.success(SpecifyTaskResponse(ok = false, taskId = "t_1", reason = "Not configured"))
            coEvery { mockApi.createTaskLink("ops", any()) } returns
                Response.success(TaskLinkResponse(ok = true, gated = true))

            assertTrue((repository.deleteAttachment(9L, "ops") as NetworkResult.Success).data.ok)
            assertEquals("t_1", (repository.terminateRun(7L, "ops") as NetworkResult.Success).data.taskId)
            assertEquals("Not configured", (repository.specifyTask("t_1", "ops") as NetworkResult.Success).data.reason)
            assertTrue((repository.createTaskLink("ops", "parent", "t_1") as NetworkResult.Success).data.gated)
            coVerify { mockApi.deleteAttachment(9L, "ops") }
            coVerify { mockApi.terminateRun(7L, "ops", any()) }
            coVerify { mockApi.specifyTask("t_1", "ops", any()) }
            coVerify {
                mockApi.createTaskLink("ops", match { it.parentId == "parent" && it.childId == "t_1" })
            }
        }

    @Test
    fun testDecomposeUsesTheLongRunningServiceOnceAndNudgesOnSuccess() =
        runTest(testDispatcher) {
            val longApi = mockk<KanbanApiService>(relaxed = true)
            val nudged = mutableListOf<String?>()
            val repo =
                KanbanRepositoryImpl(
                    apiProvider = { mockApi },
                    ioDispatcher = testDispatcher,
                    nudger = recordingNudger(nudged),
                    longRunningApiProvider = { longApi },
                )
            coEvery { longApi.decomposeTask("t_1", "ops", any()) } returns
                Response.success(
                    DecomposeTaskResponse(ok = true, taskId = "t_1", fanout = true, childIds = listOf("c1")),
                )

            val result = repo.decomposeTask("t_1", "ops") as NetworkResult.Success

            assertEquals(listOf("c1"), result.data.childIds)
            coVerify(exactly = 1) { longApi.decomposeTask("t_1", "ops", match { it.author == "mobile" }) }
            coVerify(exactly = 0) { mockApi.decomposeTask(any(), any(), any()) }
            assertEquals(listOf<String?>("ops"), nudged)
        }

    @Test
    fun testDecomposeIsNotRepeatedAfterAServerErrorAndDoesNotNudgeOnRefusal() =
        runTest(testDispatcher) {
            val longApi = mockk<KanbanApiService>(relaxed = true)
            val nudged = mutableListOf<String?>()
            val repo =
                KanbanRepositoryImpl(
                    apiProvider = { mockApi },
                    ioDispatcher = testDispatcher,
                    nudger = recordingNudger(nudged),
                    longRunningApiProvider = { longApi },
                )
            coEvery { longApi.decomposeTask("t_1", "ops", any()) } returns
                Response.error(500, "{}".toResponseBody())

            assertTrue(repo.decomposeTask("t_1", "ops") is NetworkResult.Failure)
            coVerify(exactly = 1) { longApi.decomposeTask(any(), any(), any()) }

            coEvery { longApi.decomposeTask("t_2", "ops", any()) } returns
                Response.success(DecomposeTaskResponse(ok = false, taskId = "t_2", reason = "no"))
            repo.decomposeTask("t_2", "ops")
            assertTrue(nudged.isEmpty())
        }

    @Test
    fun testHomeChannelReadAndSubscriptionRoutes() =
        runTest(testDispatcher) {
            coEvery { mockApi.getHomeChannels("t_1", "ops") } returns Response.success(KanbanHomeChannelsResponse())
            coEvery { mockApi.subscribeHomeChannel("t_1", "telegram", "ops") } returns Response.success(Unit)
            coEvery { mockApi.unsubscribeHomeChannel("t_1", "telegram", "ops") } returns Response.success(Unit)

            assertTrue(repository.getHomeChannels("t_1", "ops") is NetworkResult.Success)
            assertTrue(
                repository.setHomeChannelSubscribed(
                    "t_1",
                    "ops",
                    "telegram",
                    subscribed = true,
                ) is NetworkResult.Success,
            )
            assertTrue(
                repository.setHomeChannelSubscribed(
                    "t_1",
                    "ops",
                    "telegram",
                    subscribed = false,
                ) is NetworkResult.Success,
            )

            coVerify(exactly = 1) { mockApi.subscribeHomeChannel("t_1", "telegram", "ops") }
            coVerify(exactly = 1) { mockApi.unsubscribeHomeChannel("t_1", "telegram", "ops") }
        }
}
