package io.wutz.apollo.data.remote

import io.wutz.apollo.data.model.BulkTasksBody
import io.wutz.apollo.data.model.CreateBoardBody
import io.wutz.apollo.data.model.CreateTaskBody
import io.wutz.apollo.data.model.DecomposeTaskBody
import io.wutz.apollo.data.model.OrchestrationSettingsUpdate
import io.wutz.apollo.data.model.ReassignTaskBody
import io.wutz.apollo.data.model.ReclaimTaskBody
import io.wutz.apollo.data.model.RenameBoardBody
import io.wutz.apollo.data.model.SpecifyTaskBody
import io.wutz.apollo.data.model.TaskLinkBody
import io.wutz.apollo.data.model.TerminateRunBody
import io.wutz.apollo.data.model.UpdateTaskBody
import io.wutz.apollo.ui.kanban.components.boardSettingsBody
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

class KanbanApiServiceTest {
    private lateinit var mockServer: MockWebServer
    private lateinit var api: KanbanApiService

    @Before
    fun setUp() {
        mockServer = MockWebServer()
        mockServer.start()

        api =
            Retrofit
                .Builder()
                .baseUrl(mockServer.url("/"))
                .addConverterFactory(OkHttpProvider.json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(KanbanApiService::class.java)
    }

    @After
    fun tearDown() {
        mockServer.shutdown()
    }

    @Test
    fun testGetBoards() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                            "boards": [
                                { "slug": "default", "name": "Default Board", "total": 5, "is_current": true }
                            ],
                            "current": "default"
                        }
                        """.trimIndent(),
                    ),
            )

            val response = api.getBoards(includeArchived = true)
            assertTrue(response.isSuccessful)
            val body = response.body()
            assertNotNull(body)
            assertEquals(1, body?.boards?.size)
            assertEquals("default", body?.boards?.get(0)?.id)
            assertEquals("Default Board", body?.boards?.get(0)?.name)
            assertEquals("default", body?.current)

            val request = mockServer.takeRequest()
            assertEquals("GET", request.method)
            assertEquals("/api/plugins/kanban/boards?include_archived=true", request.path)
        }

    @Test
    fun testGetBoardScoped() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                            "columns": [
                                { "name": "ready", "tasks": [] }
                            ],
                            "assignees": ["lead"],
                            "tenants": [],
                            "latest_event_id": 99,
                            "now": 1718000000
                        }
                        """.trimIndent(),
                    ),
            )

            val response = api.getBoard(board = "dev", includeArchived = false, tenant = "team-a")
            assertTrue(response.isSuccessful)
            val body = response.body()
            assertNotNull(body)
            assertEquals(1, body?.columns?.size)
            assertEquals("ready", body?.columns?.get(0)?.name)

            val request = mockServer.takeRequest()
            assertEquals("GET", request.method)
            assertTrue(request.path?.contains("board=dev") == true)
            assertTrue(request.path?.contains("tenant=team-a") == true)
        }

    @Test
    fun testCreateAndPatchTask() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                            "task": {
                                "id": "t_new",
                                "title": "Implement feature",
                                "status": "triage"
                            },
                            "warning": "Dispatcher not running"
                        }
                        """.trimIndent(),
                    ),
            )

            val createRes =
                api.createTask(
                    board = "dev",
                    body =
                        CreateTaskBody(
                            title = "Implement feature",
                            triage = true,
                        ),
                )
            assertTrue(createRes.isSuccessful)
            assertEquals("t_new", createRes.body()?.task?.id)
            assertEquals("Dispatcher not running", createRes.body()?.warning)

            val createReq = mockServer.takeRequest()
            assertEquals("POST", createReq.method)
            assertEquals("/api/plugins/kanban/tasks?board=dev", createReq.path)
            assertTrue(createReq.body.readUtf8().contains("\"triage\":true"))

            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                            "task": {
                                "id": "t_new",
                                "title": "Implement feature",
                                "status": "ready"
                            }
                        }
                        """.trimIndent(),
                    ),
            )

            val patchRes =
                api.updateTask(
                    taskId = "t_new",
                    board = "dev",
                    body =
                        UpdateTaskBody(
                            status = "ready",
                        ),
                )
            assertTrue(patchRes.isSuccessful)
            assertEquals("ready", patchRes.body()?.task?.status)

            val patchReq = mockServer.takeRequest()
            assertEquals("PATCH", patchReq.method)
            assertEquals("/api/plugins/kanban/tasks/t_new?board=dev", patchReq.path)
        }

    @Test
    fun testBulkTasks() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                            "results": [
                                { "id": "t_1", "ok": true },
                                { "id": "t_2", "ok": false, "error": "transition refused" }
                            ]
                        }
                        """.trimIndent(),
                    ),
            )

            val res =
                api.bulkTasks(
                    board = "dev",
                    body =
                        BulkTasksBody(
                            ids = listOf("t_1", "t_2"),
                            status = "done",
                        ),
                )
            assertTrue(res.isSuccessful)
            val results = res.body()?.results
            assertEquals(2, results?.size)
            assertTrue(results?.get(0)?.ok == true)
            assertEquals("transition refused", results?.get(1)?.error)

            val req = mockServer.takeRequest()
            assertEquals("POST", req.method)
            assertEquals("/api/plugins/kanban/tasks/bulk?board=dev", req.path)
        }

    @Test
    fun testReassignAndReclaim() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{ "ok": true, "task_id": "t_1", "assignee": "reviewer" }"""),
            )

            val reassignRes =
                api.reassignTask(
                    taskId = "t_1",
                    board = "dev",
                    body = ReassignTaskBody(profile = "reviewer", reclaimFirst = true),
                )
            assertTrue(reassignRes.isSuccessful)
            assertEquals("reviewer", reassignRes.body()?.assignee)

            val reassignReq = mockServer.takeRequest()
            assertEquals("POST", reassignReq.method)
            assertEquals("/api/plugins/kanban/tasks/t_1/reassign?board=dev", reassignReq.path)
            assertEquals("""{"profile":"reviewer","reclaim_first":true}""", reassignReq.body.readUtf8())

            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{ "ok": true, "task_id": "t_1" }"""),
            )

            val reclaimRes =
                api.reclaimTask(
                    taskId = "t_1",
                    board = "dev",
                    body = ReclaimTaskBody(reason = "Worker unresponsive"),
                )
            assertTrue(reclaimRes.isSuccessful)

            val reclaimReq = mockServer.takeRequest()
            assertEquals("POST", reclaimReq.method)
            assertEquals("/api/plugins/kanban/tasks/t_1/reclaim?board=dev", reclaimReq.path)
        }

    @Test
    fun testOrchestrationAndDispatchNudge() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """
                        {
                            "orchestrator_profile": "boss",
                            "default_assignee": "worker",
                            "auto_decompose": true,
                            "auto_promote_children": true,
                            "resolved_orchestrator_profile": "boss",
                            "resolved_default_assignee": "worker",
                            "active_profile": "default"
                        }
                        """.trimIndent(),
                    ),
            )

            val updateRes =
                api.updateOrchestration(
                    OrchestrationSettingsUpdate(
                        orchestratorProfile = "boss",
                        defaultAssignee = "worker",
                    ),
                )
            assertTrue(updateRes.isSuccessful)
            assertEquals("boss", updateRes.body()?.orchestratorProfile)

            val putReq = mockServer.takeRequest()
            assertEquals("PUT", putReq.method)
            assertEquals("/api/plugins/kanban/orchestration", putReq.path)

            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{ "spawned": [] }"""),
            )

            val nudgeRes = api.nudgeDispatcher(board = "dev")
            assertTrue(nudgeRes.isSuccessful)

            val nudgeReq = mockServer.takeRequest()
            assertEquals("POST", nudgeReq.method)
            assertEquals("/api/plugins/kanban/dispatch?board=dev", nudgeReq.path)
        }

    @Test
    fun testBoardAndTaskFiltersAreExplicitlyScoped() =
        runBlocking {
            mockServer.enqueue(MockResponse().setResponseCode(200).setBody("""{ "columns": [] }"""))

            api.getBoard(
                board = "dev",
                includeArchived = false,
                tenant = null,
                workflowTemplateId = "release",
                currentStepKey = "verify",
            )

            val boardRequest = mockServer.takeRequest()
            assertEquals("GET", boardRequest.method)
            assertTrue(boardRequest.path?.contains("board=dev") == true)
            assertTrue(boardRequest.path?.contains("workflow_template_id=release") == true)
            assertTrue(boardRequest.path?.contains("current_step_key=verify") == true)

            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{ "task": { "id": "t_1", "title": "Task", "status": "done" } }"""),
            )

            api.getTask(
                taskId = "t_1",
                board = "dev",
                runStateType = "outcome",
                runStateName = "completed",
            )

            val taskRequest = mockServer.takeRequest()
            assertEquals("GET", taskRequest.method)
            assertTrue(taskRequest.path?.contains("board=dev") == true)
            assertTrue(taskRequest.path?.contains("run_state_type=outcome") == true)
            assertTrue(taskRequest.path?.contains("run_state_name=completed") == true)
        }

    @Test
    fun testAttachmentListAndDeleteAreBoardScoped() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{ "attachments": [{ "id": 9, "filename": "proof.txt" }] }"""),
            )

            val listed = api.listAttachments(taskId = "t_1", board = "dev")
            assertEquals(
                "proof.txt",
                listed
                    .body()
                    ?.attachments
                    ?.single()
                    ?.filename,
            )
            assertEquals("/api/plugins/kanban/tasks/t_1/attachments?board=dev", mockServer.takeRequest().path)

            mockServer.enqueue(MockResponse().setResponseCode(200).setBody("""{ "ok": true, "id": 9 }"""))
            val deleted = api.deleteAttachment(attachmentId = 9L, board = "dev")
            assertTrue(deleted.body()?.ok == true)
            val request = mockServer.takeRequest()
            assertEquals("DELETE", request.method)
            assertEquals("/api/plugins/kanban/attachments/9?board=dev", request.path)
        }

    @Test
    fun testWorkerRunAndSpecificationOperationsAreBoardScoped() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{ "workers": [{ "run_id": 7, "task_id": "t_1", "task_title": "Task", "task_status": "running", "worker_pid": 42 }], "count": 1, "checked_at": 123 }""",
                    ),
            )
            val workers = api.getActiveWorkers(board = "dev")
            assertEquals(
                7L,
                workers
                    .body()
                    ?.workers
                    ?.single()
                    ?.runId,
            )
            assertEquals("/api/plugins/kanban/workers/active?board=dev", mockServer.takeRequest().path)

            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{ "run": { "id": 7, "task_id": "t_1", "status": "running", "started_at": 100 } }"""),
            )
            val run = api.getRun(runId = 7L, board = "dev")
            assertEquals("t_1", run.body()?.run?.taskId)
            assertEquals("/api/plugins/kanban/runs/7?board=dev", mockServer.takeRequest().path)

            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{ "run_id": 7, "alive": true, "pid": 42, "cpu_percent": 1.5 }"""),
            )
            val inspection = api.inspectRun(runId = 7L, board = "dev")
            assertTrue(inspection.body()?.alive == true)
            assertEquals("/api/plugins/kanban/runs/7/inspect?board=dev", mockServer.takeRequest().path)

            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{ "ok": true, "run_id": 7, "task_id": "t_1" }"""),
            )
            val terminated =
                api.terminateRun(
                    runId = 7L,
                    board = "dev",
                    body = TerminateRunBody(reason = "Operator requested stop"),
                )
            assertTrue(terminated.body()?.ok == true)
            val terminateRequest = mockServer.takeRequest()
            assertEquals("POST", terminateRequest.method)
            assertEquals("/api/plugins/kanban/runs/7/terminate?board=dev", terminateRequest.path)
            assertTrue(terminateRequest.body.readUtf8().contains("Operator requested stop"))

            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{ "ok": true, "task_id": "t_1", "new_title": "Specified task" }"""),
            )
            val specified = api.specifyTask("t_1", "dev", SpecifyTaskBody(author = "mobile"))
            assertEquals("Specified task", specified.body()?.newTitle)
            assertEquals("/api/plugins/kanban/tasks/t_1/specify?board=dev", mockServer.takeRequest().path)
        }

    @Test
    fun testTaskLinkConsumesGatingResult() =
        runBlocking {
            mockServer.enqueue(MockResponse().setResponseCode(200).setBody("""{ "ok": true, "gated": true }"""))

            val response =
                api.createTaskLink(
                    board = "dev",
                    body = TaskLinkBody(parentId = "parent", childId = "child"),
                )

            assertTrue(response.body()?.ok == true)
            assertTrue(response.body()?.gated == true)
            val request = mockServer.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/plugins/kanban/links?board=dev", request.path)
        }

    @Test
    fun testDecomposeIsBoardScopedAndParsesTheOutcome() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{ "ok": true, "task_id": "t_1", "reason": null, "fanout": true, "child_ids": ["c1", "c2"], "new_title": null }""",
                    ),
            )

            val response = api.decomposeTask("t_1", "dev", DecomposeTaskBody(author = "mobile"))

            val body = response.body()!!
            assertTrue(body.ok && body.fanout)
            assertEquals(listOf("c1", "c2"), body.childIds)
            val request = mockServer.takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/api/plugins/kanban/tasks/t_1/decompose?board=dev", request.path)
            assertTrue(request.body.readUtf8().contains("mobile"))

            // A refusal is an ordinary 200 with ok = false and no children.
            mockServer.enqueue(
                MockResponse().setResponseCode(200).setBody("""{ "ok": false, "task_id": "t_1", "reason": "x" }"""),
            )
            val refused = api.decomposeTask("t_1", "dev").body()!!
            assertTrue(!refused.ok && !refused.fanout && refused.childIds.isEmpty())
        }

    @Test
    fun testHomeChannelsAndSubscriptionToggles() =
        runBlocking {
            mockServer.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody(
                        """{ "home_channels": [
                            { "platform": "telegram", "chat_id": "1", "thread_id": "", "name": "Home", "subscribed": true },
                            { "platform": "discord", "chat_id": "2", "thread_id": "", "name": "Ops", "subscribed": false }
                        ] }""",
                    ),
            )
            val channels = api.getHomeChannels(taskId = "t_1", board = "dev").body()!!.homeChannels
            assertEquals(listOf("telegram", "discord"), channels.map { it.platform })
            assertEquals(listOf(true, false), channels.map { it.subscribed })
            assertEquals("Ops", channels[1].name)
            assertEquals("/api/plugins/kanban/home-channels?task_id=t_1&board=dev", mockServer.takeRequest().path)

            mockServer.enqueue(MockResponse().setResponseCode(200).setBody("""{ "ok": true }"""))
            assertTrue(api.subscribeHomeChannel("t_1", "telegram", "dev").isSuccessful)
            val subscribe = mockServer.takeRequest()
            assertEquals("POST", subscribe.method)
            assertEquals("/api/plugins/kanban/tasks/t_1/home-subscribe/telegram?board=dev", subscribe.path)

            mockServer.enqueue(MockResponse().setResponseCode(200).setBody("""{ "ok": true }"""))
            assertTrue(api.unsubscribeHomeChannel("t_1", "telegram", "dev").isSuccessful)
            val unsubscribe = mockServer.takeRequest()
            assertEquals("DELETE", unsubscribe.method)
            assertEquals("/api/plugins/kanban/tasks/t_1/home-subscribe/telegram?board=dev", unsubscribe.path)
        }

    @Test
    fun testBoardSettingsSendEmptyTextToClearIt() =
        runBlocking {
            mockServer.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

            api.updateBoard("dev", boardSettingsBody(" Dev ", description = " ", defaultWorkdir = "", projectId = null))

            assertEquals(
                """{"name":"Dev","description":"","default_workdir":"","project_id":""}""",
                mockServer.takeRequest().body.readUtf8(),
            )
        }
}
