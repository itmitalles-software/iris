package io.wutz.apollo.ui.cron

import androidx.lifecycle.viewModelScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import io.wutz.apollo.R
import io.wutz.apollo.data.model.CreateCronJobRequest
import io.wutz.apollo.data.model.CronBlueprint
import io.wutz.apollo.data.model.CronBlueprintField
import io.wutz.apollo.data.model.CronBlueprintListResponse
import io.wutz.apollo.data.model.CronJob
import io.wutz.apollo.data.model.CronJobFireError
import io.wutz.apollo.data.model.DeliveryTarget
import io.wutz.apollo.data.model.DeliveryTargetsResponse
import io.wutz.apollo.data.model.InstantiateBlueprintRequest
import io.wutz.apollo.data.model.UpdateCronJobRequest
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.testutil.MainDispatcherRule
import io.wutz.apollo.ui.common.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class CronJobsViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private val mockApi = mockk<HermesApiService>(relaxed = true)

    private val morningBrief =
        CronBlueprint(
            key = "morning-brief",
            title = "Morning briefing",
            description = "A short daily briefing.",
            fields =
                listOf(
                    CronBlueprintField(
                        name = "time",
                        type = "time",
                        label = "What time?",
                        default = JsonPrimitive("08:00"),
                        help = "24h local time, e.g. 08:00",
                    ),
                    CronBlueprintField(
                        name = "deliver",
                        type = "enum",
                        label = "Where to deliver?",
                        default = JsonPrimitive("origin"),
                        options = listOf("origin", "local", "telegram"),
                        strict = false,
                    ),
                ),
        )

    // refreshOnChange subscribes to the global ChangeEventHub; cancel every VM in tearDown so it cannot leak into
    // later test classes in the same JVM fork.
    private val createdViewModels = mutableListOf<CronJobsViewModel>()

    private fun createViewModel(): CronJobsViewModel {
        val vm = CronJobsViewModel()
        vm.ioDispatcher = testDispatcher
        createdViewModels += vm
        testDispatcher.scheduler.advanceUntilIdle()
        return vm
    }

    private fun settle() {
        testDispatcher.scheduler.advanceUntilIdle()
    }

    private fun stubEditorData() {
        coEvery { mockApi.getCronBlueprints() } returns
            Response.success(CronBlueprintListResponse(blueprints = listOf(morningBrief)))
        coEvery { mockApi.getCronDeliveryTargets() } returns
            Response.success(
                DeliveryTargetsResponse(
                    targets =
                        listOf(
                            DeliveryTarget(id = "local", name = "Local (save only)", home_target_set = true),
                            DeliveryTarget(id = "telegram", name = "Telegram", home_target_set = true),
                        ),
                ),
            )
        coEvery { mockApi.getCronJobs() } returns Response.success(emptyList())
    }

    @Before
    fun setUp() {
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns mockApi
        stubEditorData()
    }

    @After
    fun tearDown() {
        createdViewModels.forEach { it.viewModelScope.cancel() }
        createdViewModels.clear()
        testDispatcher.scheduler.advanceUntilIdle()
        unmockkAll()
    }

    @Test
    fun `openNewJobDialog loads blueprints and delivery targets`() {
        val vm = createViewModel()

        vm.openNewJobDialog()
        settle()

        val editor = vm.uiState.value.editorState
        assertTrue(editor.isOpen)
        assertTrue(editor.isNew)
        assertEquals(listOf("morning-brief"), editor.blueprints.map { it.key })
        assertEquals(listOf("local", "telegram"), editor.deliveryTargets.map { it.id })
        // origin first, then local + connected platforms
        assertEquals(listOf("origin", "local", "telegram"), editor.deliveryOptions)
    }

    @Test
    fun `selectBlueprint seeds slot defaults`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()

        vm.selectBlueprint("morning-brief")

        val editor = vm.uiState.value.editorState
        assertEquals("morning-brief", editor.selectedBlueprintKey)
        assertEquals(mapOf("time" to "08:00", "deliver" to "origin"), editor.blueprintValues)
        assertEquals("Morning briefing", editor.selectedBlueprint?.title)
    }

    @Test
    fun `selectBlueprint null returns to blank job`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()

        vm.selectBlueprint("morning-brief")
        vm.selectBlueprint(null)

        val editor = vm.uiState.value.editorState
        assertNull(editor.selectedBlueprintKey)
        assertTrue(editor.blueprintValues.isEmpty())
    }

    @Test
    fun `updateBlueprintValue overrides a seeded slot`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.selectBlueprint("morning-brief")

        vm.updateBlueprintValue("time", "09:30")

        assertEquals("09:30", vm.uiState.value.editorState.blueprintValues["time"])
    }

    @Test
    fun `saveEditor with blueprint instantiated`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.selectBlueprint("morning-brief")
        coEvery { mockApi.instantiateBlueprint(any()) } returns
            Response.success(CronJob(id = "j1", name = "Morning briefing"))
        coEvery { mockApi.getCronJobs() } returns Response.success(emptyList())

        vm.saveEditor()
        settle()

        val requestSlot = slot<InstantiateBlueprintRequest>()
        coVerify { mockApi.instantiateBlueprint(capture(requestSlot)) }
        assertEquals("morning-brief", requestSlot.captured.blueprint)
        assertEquals(mapOf("time" to "08:00", "deliver" to "origin"), requestSlot.captured.values)
        assertFalse(vm.uiState.value.editorState.isOpen)
    }

    @Test
    fun `saveEditor blueprint validation error surfaces backend detail`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.selectBlueprint("morning-brief")
        coEvery { mockApi.instantiateBlueprint(any()) } returns
            Response.error(422, """{"detail":"invalid time '25:00' - use HH:MM (24h)"}""".toResponseBody())

        vm.saveEditor()
        settle()

        assertEquals(
            UiText.failure(R.string.cron_msg_save_failed, UiText.raw("invalid time '25:00' - use HH:MM (24h)")),
            vm.uiState.value.editorState.toastMessage,
        )
        assertFalse(vm.uiState.value.editorState.isSaving)
    }

    @Test
    fun `saveEditor blank job still creates via createCronJob`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.updateEditorField("name", "Test job")
        vm.updateEditorField("schedule", "0 9 * * *")
        vm.updateEditorField("prompt", "Say hi")
        coEvery { mockApi.createCronJob(any()) } returns
            Response.success(CronJob(id = "j2", name = "Test job"))
        coEvery { mockApi.getCronJobs() } returns Response.success(emptyList())

        vm.saveEditor()
        settle()

        coVerify { mockApi.createCronJob(any()) }
        coVerify(exactly = 0) { mockApi.instantiateBlueprint(any()) }
        assertFalse(vm.uiState.value.editorState.isOpen)
    }

    @Test
    fun `requestDeleteJob sets the delete target without deleting`() {
        val vm = createViewModel()
        val job = CronJob(id = "j-del", name = "Doomed")

        vm.requestDeleteJob(job)

        assertEquals(job, vm.uiState.value.deleteTarget)
        coVerify(exactly = 0) { mockApi.deleteCronJob(any()) }
    }

    @Test
    fun `dismissDeleteDialog clears the target without deleting`() {
        val vm = createViewModel()
        vm.requestDeleteJob(CronJob(id = "j-del", name = "Doomed"))

        vm.dismissDeleteDialog()

        assertNull(vm.uiState.value.deleteTarget)
        coVerify(exactly = 0) { mockApi.deleteCronJob(any()) }
    }

    @Test
    fun `confirmDeleteJob clears the target and deletes the job`() {
        val vm = createViewModel()
        vm.requestDeleteJob(CronJob(id = "j-del", name = "Doomed"))

        vm.confirmDeleteJob()
        settle()

        assertNull(vm.uiState.value.deleteTarget)
        coVerify { mockApi.deleteCronJob("j-del") }
    }

    @Test
    fun `confirmDeleteJob without a target is a no-op`() {
        val vm = createViewModel()

        vm.confirmDeleteJob()
        settle()

        assertNull(vm.uiState.value.deleteTarget)
        coVerify(exactly = 0) { mockApi.deleteCronJob(any()) }
    }

    @Test
    fun `setMonitorMode switching source clears the other`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()

        vm.setMonitorMode("script")
        vm.updateEditorField("monitor_script", "check.sh")

        var editor = vm.uiState.value.editorState
        assertEquals("script", editor.monitorMode)
        assertEquals("check.sh", editor.monitor_script)

        vm.setMonitorMode("url")

        editor = vm.uiState.value.editorState
        assertEquals("url", editor.monitorMode)
        assertEquals("", editor.monitor_script)
    }

    @Test
    fun `setMonitorMode off clears both sources`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.setMonitorMode("url")
        vm.updateEditorField("monitor_url", "https://example.com/status")

        vm.setMonitorMode("off")

        val editor = vm.uiState.value.editorState
        assertEquals("off", editor.monitorMode)
        assertEquals("", editor.monitor_script)
        assertEquals("", editor.monitor_url)
    }

    @Test
    fun `toggleNoAgent clears monitor fields`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.setMonitorMode("script")
        vm.updateEditorField("monitor_script", "check.sh")

        vm.toggleNoAgent()

        val editor = vm.uiState.value.editorState
        assertTrue(editor.no_agent)
        assertEquals("off", editor.monitorMode)
        assertEquals("", editor.monitor_script)
        assertEquals("", editor.monitor_url)
    }

    @Test
    fun `new job with monitor mode applies it via follow-up update`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.updateEditorField("name", "Watch job")
        vm.updateEditorField("schedule", "every 10m")
        vm.updateEditorField("prompt", "Summarize changes")
        vm.setMonitorMode("script")
        vm.updateEditorField("monitor_script", "check.sh")
        val created = CronJob(id = "j3", name = "Watch job")
        coEvery { mockApi.createCronJob(any()) } returns Response.success(created)
        coEvery { mockApi.updateCronJob(eq("j3"), any()) } returns Response.success(created)
        coEvery { mockApi.getCronJobs() } returns Response.success(emptyList())

        vm.saveEditor()
        settle()

        coVerify(exactly = 1) { mockApi.createCronJob(any()) }
        val updateSlot = slot<UpdateCronJobRequest>()
        coVerify { mockApi.updateCronJob(eq("j3"), capture(updateSlot)) }
        assertEquals(JsonPrimitive("check.sh"), updateSlot.captured.updates["monitor_script"])
        assertFalse(vm.uiState.value.editorState.isOpen)
    }

    @Test
    fun `new job without monitor skips follow-up update`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.updateEditorField("name", "Plain job")
        vm.updateEditorField("schedule", "every 10m")
        val created = CronJob(id = "j4", name = "Plain job")
        coEvery { mockApi.createCronJob(any()) } returns Response.success(created)
        coEvery { mockApi.getCronJobs() } returns Response.success(emptyList())

        vm.saveEditor()
        settle()

        coVerify(exactly = 1) { mockApi.createCronJob(any()) }
        coVerify(exactly = 0) { mockApi.updateCronJob(any(), any()) }
        assertFalse(vm.uiState.value.editorState.isOpen)
    }

    @Test
    fun `monitor update failure rolls back the created job`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.updateEditorField("name", "Watch job")
        vm.updateEditorField("schedule", "every 10m")
        vm.setMonitorMode("url")
        vm.updateEditorField("monitor_url", "https://example.com/status")
        val created = CronJob(id = "j5", name = "Watch job")
        coEvery { mockApi.createCronJob(any()) } returns Response.success(created)
        coEvery { mockApi.updateCronJob(eq("j5"), any()) } returns
            Response.error(
                400,
                """{"detail":"monitor_script and monitor_url are mutually exclusive"}""".toResponseBody(),
            )
        coEvery { mockApi.deleteCronJob(eq("j5")) } returns Response.success(Unit)

        vm.saveEditor()
        settle()

        coVerify { mockApi.deleteCronJob("j5") }
        assertTrue(vm.uiState.value.editorState.isOpen)
        assertEquals(
            UiText.failure(
                R.string.cron_msg_save_failed,
                UiText.raw("monitor_script and monitor_url are mutually exclusive"),
            ),
            vm.uiState.value.editorState.toastMessage,
        )
    }

    @Test
    fun `openEditJobDialog prefills monitor fields and mode`() {
        val vm = createViewModel()
        coEvery { mockApi.getCronJob("j6") } returns
            Response.success(
                CronJob(
                    id = "j6",
                    name = "Monitored",
                    schedule = JsonPrimitive("every 10m"),
                    monitor_script = "check.sh",
                ),
            )

        vm.openEditJobDialog("j6")
        settle()

        val editor = vm.uiState.value.editorState
        assertEquals("script", editor.monitorMode)
        assertEquals("check.sh", editor.monitor_script)
        assertEquals("", editor.monitor_url)
    }

    @Test
    fun `edit save sends monitor fields in updates`() {
        val vm = createViewModel()
        coEvery { mockApi.getCronJob("j7") } returns
            Response.success(
                CronJob(
                    id = "j7",
                    name = "Monitored",
                    schedule = JsonPrimitive("every 10m"),
                    monitor_url = "https://example.com/status",
                ),
            )
        coEvery { mockApi.updateCronJob(eq("j7"), any()) } returns
            Response.success(CronJob(id = "j7", name = "Monitored"))
        coEvery { mockApi.getCronJobs() } returns Response.success(emptyList())

        vm.openEditJobDialog("j7")
        settle()
        vm.updateEditorField("name", "Renamed")
        vm.saveEditor()
        settle()

        val updateSlot = slot<UpdateCronJobRequest>()
        coVerify { mockApi.updateCronJob(eq("j7"), capture(updateSlot)) }
        assertEquals(JsonPrimitive("https://example.com/status"), updateSlot.captured.updates["monitor_url"])
        assertFalse(vm.uiState.value.editorState.isOpen)
    }

    @Test
    fun `edit save clears monitor when field emptied`() {
        val vm = createViewModel()
        coEvery { mockApi.getCronJob("j8") } returns
            Response.success(
                CronJob(
                    id = "j8",
                    name = "Monitored",
                    schedule = JsonPrimitive("every 10m"),
                    monitor_script = "check.sh",
                ),
            )
        coEvery { mockApi.updateCronJob(eq("j8"), any()) } returns
            Response.success(CronJob(id = "j8", name = "Monitored"))
        coEvery { mockApi.getCronJobs() } returns Response.success(emptyList())

        vm.openEditJobDialog("j8")
        settle()
        vm.updateEditorField("monitor_script", "")
        vm.saveEditor()
        settle()

        val updateSlot = slot<UpdateCronJobRequest>()
        coVerify { mockApi.updateCronJob(eq("j8"), capture(updateSlot)) }
        assertEquals(JsonNull, updateSlot.captured.updates["monitor_script"])
    }

    @Test
    fun `new job with run continuity sends context_from self in create`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.updateEditorField("name", "Daily digest")
        vm.updateEditorField("schedule", "every 1d")
        vm.toggleRunContinuity()
        val created = CronJob(id = "j9", name = "Daily digest")
        coEvery { mockApi.createCronJob(any()) } returns Response.success(created)
        coEvery { mockApi.getCronJobs() } returns Response.success(emptyList())

        vm.saveEditor()
        settle()

        val createSlot = slot<CreateCronJobRequest>()
        coVerify(exactly = 1) { mockApi.createCronJob(capture(createSlot)) }
        assertEquals(listOf("self"), createSlot.captured.context_from)
        assertFalse(vm.uiState.value.editorState.isOpen)
    }

    @Test
    fun `edit save preserves run continuity from loaded job`() {
        val vm = createViewModel()
        coEvery { mockApi.getCronJob("j10") } returns
            Response.success(
                CronJob(
                    id = "j10",
                    name = "Daily digest",
                    schedule = JsonPrimitive("every 1d"),
                    context_from = listOf("self"),
                ),
            )
        coEvery { mockApi.updateCronJob(eq("j10"), any()) } returns
            Response.success(CronJob(id = "j10", name = "Daily digest"))
        coEvery { mockApi.getCronJobs() } returns Response.success(emptyList())

        vm.openEditJobDialog("j10")
        settle()

        assertTrue(vm.uiState.value.editorState.runContinuity)

        vm.updateEditorField("name", "Renamed digest")
        vm.saveEditor()
        settle()

        val updateSlot = slot<UpdateCronJobRequest>()
        coVerify { mockApi.updateCronJob(eq("j10"), capture(updateSlot)) }
        assertEquals(
            kotlinx.serialization.json.JsonArray(
                listOf(JsonPrimitive("self")),
            ),
            updateSlot.captured.updates["context_from"],
        )
        assertFalse(vm.uiState.value.editorState.isOpen)
    }

    @Test
    fun `loadCronJobs surfaces last_fire_error on a job`() {
        val vm = createViewModel()
        coEvery { mockApi.getCronJobs() } returns
            Response.success(
                listOf(
                    CronJob(
                        id = "j11",
                        name = "Flaky job",
                        schedule = JsonPrimitive("every 1h"),
                        last_fire_error = CronJobFireError(at = "2026-08-18T09:00:00", detail = "gateway unreachable"),
                    ),
                ),
            )

        vm.loadCronJobs()
        settle()

        val job =
            vm.uiState.value.jobs
                .first()
        assertNotNull(job.last_fire_error)
        assertEquals("gateway unreachable", job.last_fire_error?.detail)
        assertEquals("2026-08-18T09:00:00", job.last_fire_error?.at)
    }

    @Test
    fun `resumeCronJob updates optimistic state to scheduled`() {
        val vm = createViewModel()
        val pausedJob = CronJob(id = "j-paused", name = "Test", state = "paused")
        coEvery { mockApi.getCronJobs() } returns Response.success(listOf(pausedJob))
        coEvery { mockApi.resumeCronJob("j-paused") } returns Response.success(Unit)

        vm.loadCronJobs()
        settle()
        assertEquals(
            "paused",
            vm.uiState.value.jobs
                .first()
                .state,
        )

        vm.resumeCronJob("j-paused")
        assertEquals(
            "scheduled",
            vm.uiState.value.jobs
                .first()
                .state,
        )

        settle()
        coVerify { mockApi.resumeCronJob("j-paused") }
    }

    @Test
    fun `pauseCronJob updates optimistic state to paused`() {
        val vm = createViewModel()
        val scheduledJob = CronJob(id = "j-sched", name = "Test", state = "scheduled")
        coEvery { mockApi.getCronJobs() } returns Response.success(listOf(scheduledJob))
        coEvery { mockApi.pauseCronJob("j-sched") } returns Response.success(Unit)

        vm.loadCronJobs()
        settle()
        assertEquals(
            "scheduled",
            vm.uiState.value.jobs
                .first()
                .state,
        )

        vm.pauseCronJob("j-sched")
        assertEquals(
            "paused",
            vm.uiState.value.jobs
                .first()
                .state,
        )

        settle()
        coVerify { mockApi.pauseCronJob("j-sched") }
    }

    // ── Edit job loading (review U11) ──

    private fun job(
        id: String,
        name: String,
    ) = CronJob(id = id, name = name, schedule = JsonPrimitive("0 8 * * *"), prompt = "prompt of $name")

    @Test
    fun `getCronJob failure closes the editor instead of leaving blank fields to save`() {
        coEvery { mockApi.getCronJob("j1") } returns Response.error(500, "{}".toResponseBody(null))
        val vm = createViewModel()

        vm.openEditJobDialog("j1")
        settle()

        assertFalse(vm.uiState.value.editorState.isOpen)
        assertNotNull(vm.uiState.value.toastMessage)

        vm.saveEditor()
        settle()
        coVerify(exactly = 0) { mockApi.updateCronJob(any(), any()) }
    }

    @Test
    fun `saveEditor is ignored while the job is still loading`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { mockApi.getCronJob("j1") } coAnswers {
            gate.await()
            Response.success(job("j1", "Job one"))
        }
        val vm = createViewModel()

        vm.openEditJobDialog("j1")
        settle()
        vm.updateEditorField("schedule", "0 9 * * *")
        vm.saveEditor()
        settle()

        coVerify(exactly = 0) { mockApi.updateCronJob(any(), any()) }
        gate.complete(Unit)
    }

    @Test
    fun `late job response does not reopen a closed editor`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { mockApi.getCronJob("j1") } coAnswers {
            gate.await()
            Response.success(job("j1", "Job one"))
        }
        val vm = createViewModel()

        vm.openEditJobDialog("j1")
        settle()
        vm.closeEditor()
        gate.complete(Unit)
        settle()

        assertFalse(vm.uiState.value.editorState.isOpen)
    }

    @Test
    fun `late job response does not replace another job's editor`() {
        val gate = CompletableDeferred<Unit>()
        coEvery { mockApi.getCronJob("j1") } coAnswers {
            gate.await()
            Response.success(job("j1", "Job one"))
        }
        coEvery { mockApi.getCronJob("j2") } returns Response.success(job("j2", "Job two"))
        coEvery { mockApi.updateCronJob(any(), any()) } returns Response.success(job("j2", "Job two"))
        val vm = createViewModel()

        vm.openEditJobDialog("j1")
        settle()
        vm.closeEditor()
        vm.openEditJobDialog("j2")
        settle()
        gate.complete(Unit)
        settle()

        val editor = vm.uiState.value.editorState
        assertTrue(editor.isOpen)
        assertEquals("j2", editor.jobId)
        assertEquals("Job two", editor.name)
        assertEquals("prompt of Job two", editor.prompt)

        vm.saveEditor()
        settle()
        coVerify(exactly = 1) { mockApi.updateCronJob("j2", any()) }
        coVerify(exactly = 0) { mockApi.updateCronJob("j1", any()) }
    }

    @Test
    fun `create payload trims skill lines and preserves nonblank optional values`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        mapOf(
            "name" to "  Morning brief  ",
            "schedule" to " 0 8 * * * ",
            "prompt" to "  Give me a summary  ",
            "deliver" to "telegram",
            "skills" to "  weather  \n\n news\r\n weather \n ",
            "model" to " model-id ",
            "provider" to " provider-id ",
            "base_url" to " https://example.com/v1 ",
            "script" to " check.sh ",
            "workdir" to " /tmp/work ",
        ).forEach { (field, value) -> vm.updateEditorField(field, value) }
        vm.toggleNoAgent()
        vm.toggleRunContinuity()
        coEvery { mockApi.createCronJob(any()) } returns Response.success(job("created", "Morning brief"))

        vm.saveEditor()
        settle()

        val request = slot<CreateCronJobRequest>()
        coVerify(exactly = 1) { mockApi.createCronJob(capture(request)) }
        assertEquals(
            CreateCronJobRequest(
                name = "  Morning brief  ",
                schedule = " 0 8 * * * ",
                prompt = "  Give me a summary  ",
                deliver = "telegram",
                skills = listOf("weather", "news", "weather"),
                model = " model-id ",
                provider = " provider-id ",
                base_url = " https://example.com/v1 ",
                script = " check.sh ",
                workdir = " /tmp/work ",
                no_agent = true,
                context_from = listOf("self"),
            ),
            request.captured,
        )
        coVerify(exactly = 0) { mockApi.updateCronJob(any(), any()) }
    }

    @Test
    fun `create payload retains empty name and clears blank optional values`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.updateEditorField("schedule", "every 1h")
        listOf("skills", "model", "provider", "base_url", "script", "workdir", "monitor_script", "monitor_url")
            .forEach { vm.updateEditorField(it, " \t ") }
        coEvery { mockApi.createCronJob(any()) } returns Response.success(job("created", ""))

        vm.saveEditor()
        settle()

        val request = slot<CreateCronJobRequest>()
        coVerify(exactly = 1) { mockApi.createCronJob(capture(request)) }
        assertEquals(CreateCronJobRequest(schedule = "every 1h", skills = emptyList()), request.captured)
        coVerify(exactly = 0) { mockApi.updateCronJob(any(), any()) }
    }

    @Test
    fun `update payload includes whitespace name and preserves nonblank optional values`() {
        val vm = createViewModel()
        coEvery { mockApi.getCronJob("requested") } returns Response.success(job("returned", "Original"))
        coEvery { mockApi.updateCronJob(any(), any()) } returns Response.success(job("returned", "Updated"))
        vm.openEditJobDialog("requested")
        settle()
        mapOf(
            "name" to "   ",
            "schedule" to " every 2h ",
            "prompt" to "  Summary  ",
            "deliver" to "telegram",
            "skills" to " a \n\n b\r\n a ",
            "model" to " model-id ",
            "provider" to " provider-id ",
            "base_url" to " https://example.com/v1 ",
            "script" to " check.sh ",
            "workdir" to " /tmp/work ",
            "monitor_url" to " https://example.com/status ",
        ).forEach { (field, value) -> vm.updateEditorField(field, value) }
        vm.toggleRunContinuity()

        vm.saveEditor()
        settle()

        val request = slot<UpdateCronJobRequest>()
        coVerify(exactly = 1) { mockApi.updateCronJob("requested", capture(request)) }
        assertEquals(
            mapOf(
                "name" to JsonPrimitive("   "),
                "schedule" to JsonPrimitive(" every 2h "),
                "prompt" to JsonPrimitive("  Summary  "),
                "deliver" to JsonPrimitive("telegram"),
                "skills" to JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"), JsonPrimitive("a"))),
                "model" to JsonPrimitive(" model-id "),
                "provider" to JsonPrimitive(" provider-id "),
                "base_url" to JsonPrimitive(" https://example.com/v1 "),
                "script" to JsonPrimitive(" check.sh "),
                "workdir" to JsonPrimitive(" /tmp/work "),
                "no_agent" to JsonPrimitive(false),
                "context_from" to JsonArray(listOf(JsonPrimitive("self"))),
                "monitor_script" to JsonNull,
                "monitor_url" to JsonPrimitive(" https://example.com/status "),
            ),
            request.captured.updates,
        )
        coVerify(exactly = 0) { mockApi.updateCronJob("returned", any()) }
    }

    @Test
    fun `update payload omits empty name and explicitly clears optional values`() {
        val vm = createViewModel()
        coEvery { mockApi.getCronJob("existing") } returns
            Response.success(
                job("existing", "Original").copy(
                    model = "old-model",
                    provider = "old-provider",
                    base_url = "https://example.com/v1",
                    script = "old.sh",
                    workdir = "/tmp/work",
                    context_from = listOf("self"),
                    monitor_script = "old-monitor.sh",
                    enabled = false,
                ),
            )
        coEvery { mockApi.updateCronJob(any(), any()) } returns Response.success(job("existing", "Original"))
        vm.openEditJobDialog("existing")
        settle()
        vm.updateEditorField("name", "")
        vm.updateEditorField("prompt", "")
        listOf("skills", "model", "provider", "base_url", "script", "workdir", "monitor_script", "monitor_url")
            .forEach { vm.updateEditorField(it, " \t ") }
        vm.toggleRunContinuity()

        vm.saveEditor()
        settle()

        val request = slot<UpdateCronJobRequest>()
        coVerify(exactly = 1) { mockApi.updateCronJob("existing", capture(request)) }
        assertEquals(
            mapOf(
                "prompt" to JsonPrimitive(""),
                "deliver" to JsonPrimitive("local"),
                "skills" to JsonArray(emptyList()),
                "model" to JsonNull,
                "provider" to JsonNull,
                "base_url" to JsonNull,
                "script" to JsonNull,
                "workdir" to JsonNull,
                "no_agent" to JsonPrimitive(false),
                "context_from" to JsonNull,
                "monitor_script" to JsonNull,
                "monitor_url" to JsonNull,
            ),
            request.captured.updates,
        )
    }

    @Test
    fun `editor schedule accepts raw value display and fallback forms`() {
        val vm = createViewModel()
        val cases =
            listOf(
                JsonPrimitive("raw schedule") to "raw schedule",
                JsonObject(
                    mapOf("value" to JsonPrimitive("editable value"), "display" to JsonPrimitive("display text")),
                ) to "editable value",
                JsonObject(
                    mapOf("expr" to JsonPrimitive("0 9 * * 1"), "display" to JsonPrimitive("every monday 9am")),
                ) to "0 9 * * 1",
                JsonObject(mapOf("display" to JsonPrimitive("display text"))) to "display text",
                JsonObject(emptyMap()) to "fallback text",
                JsonArray(emptyList()) to "fallback text",
                null to "fallback text",
            )
        cases.forEachIndexed { index, (schedule, expected) ->
            val id = "schedule-$index"
            coEvery { mockApi.getCronJob(id) } returns
                Response.success(job(id, "Scheduled").copy(schedule = schedule, schedule_display = "fallback text"))

            vm.openEditJobDialog(id)
            settle()

            assertEquals("schedule case $index", expected, vm.uiState.value.editorState.schedule)
        }
    }

    @Test
    fun `loaded editor retains requested identity delivery choices and optional fields`() {
        val vm = createViewModel()
        val responseGate = CompletableDeferred<Unit>()
        coEvery { mockApi.getCronJob("requested") } coAnswers {
            responseGate.await()
            Response.success(
                job("returned", "Configured").copy(
                    deliver = "telegram",
                    skills = listOf("first", "second"),
                    model = "model-id",
                    provider = "provider-id",
                    base_url = "https://example.com/v1",
                    script = "check.sh",
                    workdir = "/tmp/work",
                    enabled = false,
                    no_agent = true,
                    context_from = listOf("other", "self"),
                    monitor_script = "script.sh",
                    monitor_url = "https://example.com/status",
                ),
            )
        }
        vm.openEditJobDialog("requested")
        settle()
        val deliveryTargets = vm.uiState.value.editorState.deliveryTargets
        assertEquals(listOf("local", "telegram"), deliveryTargets.map { it.id })

        responseGate.complete(Unit)
        settle()

        assertEquals(
            CronJobEditorState(
                isOpen = true,
                jobId = "requested",
                name = "Configured",
                schedule = "0 8 * * *",
                loadedSchedule = "0 8 * * *",
                prompt = "prompt of Configured",
                deliver = "telegram",
                skills = "first\nsecond",
                model = "model-id",
                provider = "provider-id",
                base_url = "https://example.com/v1",
                script = "check.sh",
                workdir = "/tmp/work",
                enabled = false,
                no_agent = true,
                runContinuity = true,
                contextFrom = listOf("other", "self"),
                monitorMode = "script",
                monitor_script = "script.sh",
                monitor_url = "https://example.com/status",
                deliveryTargets = deliveryTargets,
            ),
            vm.uiState.value.editorState,
        )
    }

    @Test
    fun `monitor creation preserves initial whitespace and trims the follow-up update`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        vm.updateEditorField("schedule", "every 1h")
        vm.updateEditorField("monitor_script", "  check.sh  ")
        coEvery { mockApi.createCronJob(any()) } returns Response.success(job("created", "Monitored"))
        coEvery { mockApi.updateCronJob(any(), any()) } returns Response.success(job("created", "Monitored"))

        vm.saveEditor()
        settle()

        val create = slot<CreateCronJobRequest>()
        val update = slot<UpdateCronJobRequest>()
        coVerify(exactly = 1) { mockApi.createCronJob(capture(create)) }
        coVerify(exactly = 1) { mockApi.updateCronJob("created", capture(update)) }
        assertEquals("  check.sh  ", create.captured.monitor_script)
        assertEquals(mapOf("monitor_script" to JsonPrimitive("check.sh")), update.captured.updates)
    }

    // ── Unsaved changes ──

    @Test
    fun `new job has changes once something was entered`() {
        val vm = createViewModel()
        vm.openNewJobDialog()
        settle()
        assertFalse(vm.uiState.value.editorHasChanges)

        vm.updateEditorField("model", "gpt")
        assertTrue(vm.uiState.value.editorHasChanges)
        vm.updateEditorField("model", "")
        assertFalse(vm.uiState.value.editorHasChanges)

        vm.selectBlueprint("morning-brief")
        vm.updateBlueprintValue("time", "09:30")
        assertTrue(vm.uiState.value.editorHasChanges)
    }

    @Test
    fun `existing job has changes only when a value differs from the loaded one`() {
        coEvery { mockApi.getCronJob("j1") } returns Response.success(job("j1", "Daily"))
        val vm = createViewModel()
        vm.openEditJobDialog("j1")
        assertFalse(vm.uiState.value.editorHasChanges)
        settle()
        assertFalse(vm.uiState.value.editorHasChanges)

        vm.updateEditorField("name", "Weekly")
        assertTrue(vm.uiState.value.editorHasChanges)
        vm.updateEditorField("name", "Daily")
        assertFalse(vm.uiState.value.editorHasChanges)

        vm.closeEditor()
        assertFalse(vm.uiState.value.editorHasChanges)
    }

    // ── Links to other jobs ──

    private fun savedContextFrom(
        stored: List<String>?,
        edit: CronJobsViewModel.() -> Unit,
    ): JsonElement? {
        val vm = createViewModel()
        coEvery { mockApi.getCronJob("j1") } returns
            Response.success(job("j1", "Digest").copy(context_from = stored))
        val updates = mutableListOf<UpdateCronJobRequest>()
        coEvery { mockApi.updateCronJob("j1", capture(updates)) } returns Response.success(job("j1", "Digest"))
        vm.openEditJobDialog("j1")
        settle()
        vm.edit()
        vm.saveEditor()
        settle()
        return updates.single().updates["context_from"]
    }

    private fun ids(vararg ids: String) = JsonArray(ids.map(::JsonPrimitive))

    @Test
    fun `saving a job keeps its links to other jobs`() {
        assertEquals(
            ids("news", "self", "mail"),
            savedContextFrom(listOf("news", "self", "mail")) { updateEditorField("name", "Renamed") },
        )
    }

    @Test
    fun `run continuity only adds or removes the job itself`() {
        assertEquals(
            ids("news"),
            savedContextFrom(listOf("self", "news")) { updateEditorField("run_continuity", "false") },
        )
        assertEquals(
            ids("news", "self"),
            savedContextFrom(listOf("news")) { updateEditorField("run_continuity", "true") },
        )
    }

    @Test
    fun `editing a one-time job keeps its schedule out of the update until it is changed`() {
        val runAt = "2026-02-03T14:00:00+01:00"
        coEvery { mockApi.getCronJob("once") } returns
            Response.success(
                job("once", "Reminder").copy(
                    schedule =
                        JsonObject(
                            mapOf(
                                "kind" to JsonPrimitive("once"),
                                "run_at" to JsonPrimitive(runAt),
                                "display" to JsonPrimitive("once at 2026-02-03 14:00"),
                            ),
                        ),
                ),
            )
        coEvery { mockApi.updateCronJob(any(), any()) } returns Response.success(job("once", "Reminder"))
        val requests = mutableListOf<UpdateCronJobRequest>()
        val vm = createViewModel()

        listOf<String?>(null, "in 2h").forEach { newSchedule ->
            vm.openEditJobDialog("once")
            settle()
            assertEquals(runAt, vm.uiState.value.editorState.schedule)
            vm.updateEditorField("prompt", "Changed")
            newSchedule?.let { vm.updateEditorField("schedule", it) }
            vm.saveEditor()
            settle()
        }

        coVerify(exactly = 2) { mockApi.updateCronJob("once", capture(requests)) }
        assertEquals(JsonPrimitive("Changed"), requests[0].updates["prompt"])
        assertFalse("schedule" in requests[0].updates)
        assertEquals(JsonPrimitive("in 2h"), requests[1].updates["schedule"])
    }
}
