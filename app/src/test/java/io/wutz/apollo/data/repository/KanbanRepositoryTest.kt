package io.wutz.apollo.data.repository

import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.wutz.apollo.data.model.CreateTaskBody
import io.wutz.apollo.data.model.CreateTaskResponse
import io.wutz.apollo.data.model.DecomposeTaskResponse
import io.wutz.apollo.data.model.DeleteAttachmentResponse
import io.wutz.apollo.data.model.KanbanBoardResponse
import io.wutz.apollo.data.model.KanbanBoardsResponse
import io.wutz.apollo.data.model.KanbanHomeChannelsResponse
import io.wutz.apollo.data.model.KanbanTask
import io.wutz.apollo.data.model.SpecifyTaskResponse
import io.wutz.apollo.data.model.TaskLinkResponse
import io.wutz.apollo.data.model.TerminateRunResponse
import io.wutz.apollo.data.model.UpdateTaskBody
import io.wutz.apollo.data.model.UpdateTaskResponse
import io.wutz.apollo.data.remote.KanbanApiService
import io.wutz.apollo.data.remote.NetworkResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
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
    private lateinit var repository: KanbanRepository

    @Before
    fun setUp() {
        repository = KanbanRepositoryImpl(apiProvider = { mockApi }, ioDispatcher = testDispatcher)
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
    fun testCreateTaskScopesToBoard() =
        runTest(testDispatcher) {
            val body = CreateTaskBody(title = "New Task")
            coEvery { mockApi.createTask(board = "ops", body = body) } returns
                Response.success(
                    CreateTaskResponse(task = KanbanTask(id = "t_1", title = "New Task", status = "triage")),
                )

            val result = repository.createTask(board = "ops", body = body)
            assertTrue(result is NetworkResult.Success)
            assertEquals("t_1", (result as NetworkResult.Success).data.task?.id)
            coVerify { mockApi.createTask(board = "ops", body = body) }
        }

    @Test
    fun testUpdateTaskScopesToBoard() =
        runTest(testDispatcher) {
            val body = UpdateTaskBody(status = "ready")
            coEvery { mockApi.updateTask(taskId = "t_1", board = "ops", body = body) } returns
                Response.success(
                    UpdateTaskResponse(task = KanbanTask(id = "t_1", title = "New Task", status = "ready")),
                )

            val result = repository.updateTask(taskId = "t_1", board = "ops", body = body)
            assertTrue(result is NetworkResult.Success)
            assertEquals("ready", (result as NetworkResult.Success).data.task?.status)
            coVerify { mockApi.updateTask(taskId = "t_1", board = "ops", body = body) }
        }

    @Test
    fun testDeleteTaskScopesToBoard() =
        runTest(testDispatcher) {
            coEvery { mockApi.deleteTask(taskId = "t_1", board = "ops") } returns Response.success(Unit)

            val result = repository.deleteTask(taskId = "t_1", board = "ops")
            assertTrue(result is NetworkResult.Success)
            coVerify { mockApi.deleteTask(taskId = "t_1", board = "ops") }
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

    private fun recordingNudger(into: MutableList<String?>) =
        object : KanbanDispatcherNudger {
            override fun scheduleNudge(board: String?) {
                into += board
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
