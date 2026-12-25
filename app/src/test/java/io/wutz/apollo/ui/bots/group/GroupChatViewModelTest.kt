package io.wutz.apollo.ui.bots.group

import android.util.Log
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkObject
import io.mockk.unmockkStatic
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.model.BotAvatarMeta
import io.wutz.apollo.data.model.BotRosterMeta
import io.wutz.apollo.data.model.GroupChatRoomMeta
import io.wutz.apollo.data.model.GroupChatSyncFrom
import io.wutz.apollo.data.model.GroupChatSyncLogEntry
import io.wutz.apollo.data.model.GroupChatSyncSnapshot
import io.wutz.apollo.data.model.ProfileInfo
import io.wutz.apollo.data.model.ProfilesResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.ws.HermesWsConnection
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.testWsConnectionSpy
import io.wutz.apollo.data.ws.toJsonElement
import io.wutz.apollo.testutil.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
class GroupChatViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()
    private val testDispatcher = mainDispatcherRule.dispatcher
    private lateinit var mockApi: HermesApiService
    private lateinit var mockWs: HermesWsConnection
    private lateinit var wsScope: CoroutineScope
    private val eventsFlow = MutableSharedFlow<WsEvent>()
    private val json = Json { ignoreUnknownKeys = true }

    private val botA =
        ProfileInfo(
            name = "scout",
            ui_meta =
                mapOf(
                    "hermes-bots" to
                        json.encodeToJsonElement(
                            BotRosterMeta(
                                title = "Scout Bot",
                                groups = listOf("Dev Team"),
                                avatar = BotAvatarMeta(icon = "science"),
                            ),
                        ),
                ),
        )

    private val botB =
        ProfileInfo(
            name = "coder",
            ui_meta =
                mapOf(
                    "hermes-bots" to
                        json.encodeToJsonElement(
                            BotRosterMeta(
                                title = "Dev Bot",
                                groups = listOf("Dev Team"),
                                avatar = BotAvatarMeta(icon = "code"),
                            ),
                        ),
                ),
        )

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0

        mockkObject(ApiClient)
        mockApi = mockk(relaxed = true)
        every { ApiClient.hermesApi } returns mockApi

        coEvery { mockApi.getProfiles() } returns
            Response.success(
                ProfilesResponse(
                    profiles = listOf(botA, botB),
                ),
            )

        wsScope = CoroutineScope(SupervisorJob() + testDispatcher)
        mockWs = testWsConnectionSpy(wsScope)
        every { mockWs.events } returns eventsFlow
        every { mockWs.send(any<String>(), any(), any()) } returns "req-1"
        every { mockWs.sendMessage(any(), any(), any()) } returns "req-msg"

        val createDeferred = CompletableDeferred<Any?>()
        createDeferred.complete(mapOf("session_id" to "session-scout-1"))
        every { mockWs.request(any(), any(), any(), any()) } returns createDeferred
    }

    @After
    fun tearDown() {
        if (::wsScope.isInitialized) wsScope.cancel()
        unmockkObject(ApiClient)
        unmockkStatic(Log::class)
    }

    @Test
    fun testLoadGroup_resolvesMembers() =
        runTest(testDispatcher) {
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertNull(state.errorMessage)
            assertEquals(2, state.members.size)
            assertEquals("scout", state.members[0].name)
            assertEquals("coder", state.members[1].name)
        }

    @Test
    fun testLoadGroup_hydratesFromSyncSnapshot() =
        runTest(testDispatcher) {
            val syncSnapshot =
                GroupChatSyncSnapshot(
                    version = 3,
                    updatedAt = 1724000000L,
                    rooms =
                        mapOf(
                            "name:Dev Team" to
                                GroupChatRoomMeta(
                                    name = "Dev Team",
                                    members = listOf(JsonPrimitive("scout"), JsonPrimitive("coder")),
                                    log =
                                        listOf(
                                            GroupChatSyncLogEntry(
                                                id = "msg-prev-1",
                                                from = GroupChatSyncFrom(kind = "user", name = "You"),
                                                text = "Initial design spec",
                                                at = 1724000000L,
                                            ),
                                            GroupChatSyncLogEntry(
                                                id = "msg-prev-2",
                                                from = GroupChatSyncFrom(kind = "member", name = "scout"),
                                                text = "Looks solid, ready to build.",
                                                at = 1724000010L,
                                            ),
                                        ),
                                ),
                        ),
                )

            val defaultProfileWithSnapshot =
                ProfileInfo(
                    name = "default",
                    is_default = true,
                    ui_meta = mapOf("hermes-bots-groups" to json.encodeToJsonElement(syncSnapshot)),
                )

            coEvery { mockApi.getProfiles() } returns
                Response.success(
                    ProfilesResponse(
                        profiles = listOf(defaultProfileWithSnapshot, botA, botB),
                    ),
                )

            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(2, state.messages.size)
            assertEquals("msg-prev-1", state.messages[0].id)
            assertTrue(state.messages[0].isUser)
            assertEquals("Initial design spec", state.messages[0].text)

            assertEquals("msg-prev-2", state.messages[1].id)
            assertFalse(state.messages[1].isUser)
            assertEquals("scout", state.messages[1].senderName)
            assertEquals("Looks solid, ready to build.", state.messages[1].text)
        }

    @Test
    fun testSendMessage_streamsTokensAndCompletes() =
        runTest(testDispatcher) {
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            testScheduler.runCurrent()

            // Send message targeting only @scout
            viewModel.sendMessage("@scout what's the status?")
            testScheduler.runCurrent()

            // State should contain user message
            val userMsg =
                viewModel.uiState.value.messages
                    .first()
            assertTrue(userMsg.isUser)
            assertEquals("@scout what's the status?", userMsg.text)

            // Stream tokens
            eventsFlow.emit(WsEvent.MessageToken(token = "Building ", sessionId = "session-scout-1"))
            testScheduler.runCurrent()

            val streamingMsg =
                viewModel.uiState.value.messages
                    .last()
            assertFalse(streamingMsg.isUser)
            assertEquals("scout", streamingMsg.senderName)
            assertEquals("Building ", streamingMsg.text)
            assertTrue(streamingMsg.isStreaming)

            eventsFlow.emit(WsEvent.MessageToken(token = "the APK...", sessionId = "session-scout-1"))
            testScheduler.runCurrent()

            val updatedStreaming =
                viewModel.uiState.value.messages
                    .last()
            assertEquals("Building the APK...", updatedStreaming.text)

            // Complete turn
            eventsFlow.emit(
                WsEvent.MessageComplete(
                    text = "Building the APK now! Everything looks green.",
                    sessionId = "session-scout-1",
                ),
            )
            testScheduler.runCurrent()

            val finalState = viewModel.uiState.value
            assertEquals(2, finalState.messages.size)
            val botMsg = finalState.messages[1]
            assertEquals("Building the APK now! Everything looks green.", botMsg.text)
            assertFalse(botMsg.isStreaming)
            assertNull(finalState.activeSpeaker)
        }

    @Test
    fun testSendMessage_filtersOutPass() =
        runTest(testDispatcher) {
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            testScheduler.runCurrent()

            viewModel.sendMessage("@scout any updates?")
            testScheduler.runCurrent()

            eventsFlow.emit(
                WsEvent.MessageComplete(
                    text = "(pass)",
                    sessionId = "session-scout-1",
                ),
            )
            testScheduler.runCurrent()

            val finalState = viewModel.uiState.value
            // User message plus the visual pass indicator
            assertEquals(2, finalState.messages.size)
            assertTrue(finalState.messages.first().isUser)
            val passMsg = finalState.messages.last()
            assertTrue(passMsg.isSystem)
            assertTrue(passMsg.isPass)
            assertEquals("Scout Bot", passMsg.senderDisplayName)
            assertEquals("Scout Bot passed", passMsg.text)

            // LLM prompt history only considers non-system messages
            assertEquals(1, finalState.messages.filter { !it.isSystem }.size)
        }

    @Test
    fun testSendMessage_reactiveContinuationHandoff() =
        runTest(testDispatcher) {
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            testScheduler.runCurrent()

            // User prompts scout
            viewModel.sendMessage("@scout please review the specs")
            testScheduler.runCurrent()

            // Scout finishes turn and tags @coder
            eventsFlow.emit(
                WsEvent.MessageComplete(
                    text = "Specs look good, @coder please implement this!",
                    sessionId = "session-scout-1",
                ),
            )
            testScheduler.runCurrent()

            assertEquals(2, viewModel.uiState.value.messages.size)
            assertEquals(
                "scout",
                viewModel.uiState.value.messages[1]
                    .senderName,
            )

            // Continuation pass triggers coder
            eventsFlow.emit(
                WsEvent.MessageComplete(
                    text = "On it! Writing unit tests now.",
                    sessionId = "session-scout-1",
                ),
            )
            testScheduler.runCurrent()

            val messages = viewModel.uiState.value.messages
            assertEquals(3, messages.size)
            assertEquals("coder", messages[2].senderName)
            assertEquals("On it! Writing unit tests now.", messages[2].text)
        }

    @Test
    fun testLoadGroup_loadsCustomPerGroupLimits() =
        runTest(testDispatcher) {
            val customLimitsSnapshot =
                GroupChatSyncSnapshot(
                    version = 3,
                    rooms =
                        mapOf(
                            "name:Dev Team" to
                                GroupChatRoomMeta(
                                    name = "Dev Team",
                                    members = listOf(JsonPrimitive("scout"), JsonPrimitive("coder")),
                                    maxBotMessages = 12,
                                    maxContinuationPasses = 5,
                                    systemPrompt = "You are elite software architects.",
                                ),
                        ),
                )

            val defaultProfileWithCustomLimits =
                ProfileInfo(
                    name = "default",
                    is_default = true,
                    ui_meta = mapOf("hermes-bots-groups" to json.encodeToJsonElement(customLimitsSnapshot)),
                )

            coEvery { mockApi.getProfiles() } returns
                Response.success(
                    ProfilesResponse(
                        profiles = listOf(defaultProfileWithCustomLimits, botA, botB),
                    ),
                )

            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(12, state.maxBotMessages)
            assertEquals(5, state.maxContinuationPasses)
            assertEquals("You are elite software architects.", state.systemPrompt)
        }

    @Test
    fun testUpdateGroupLimits_updatesStateAndClamps() =
        runTest(testDispatcher) {
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            advanceUntilIdle()

            viewModel.updateGroupLimits(
                maxMessages = 15,
                maxPasses = 4,
                systemPrompt = "Custom instructions for this group",
            )
            testScheduler.runCurrent()

            assertEquals(15, viewModel.uiState.value.maxBotMessages)
            assertEquals(4, viewModel.uiState.value.maxContinuationPasses)
            assertEquals("Custom instructions for this group", viewModel.uiState.value.systemPrompt)

            // Extended limits within new range
            viewModel.updateGroupLimits(
                maxMessages = 45,
                maxPasses = 18,
            )
            testScheduler.runCurrent()
            assertEquals(45, viewModel.uiState.value.maxBotMessages)
            assertEquals(18, viewModel.uiState.value.maxContinuationPasses)

            // Exceeding ceiling clamps to MAX_ALLOWED_BOT_MESSAGES (50) and MAX_ALLOWED_CONTINUATION_PASSES (20)
            viewModel.updateGroupLimits(
                maxMessages = 999,
                maxPasses = 999,
            )
            testScheduler.runCurrent()
            assertEquals(MAX_ALLOWED_BOT_MESSAGES, viewModel.uiState.value.maxBotMessages)
            assertEquals(MAX_ALLOWED_CONTINUATION_PASSES, viewModel.uiState.value.maxContinuationPasses)

            // Under floor clamps to 1 and 0
            viewModel.updateGroupLimits(
                maxMessages = -10,
                maxPasses = -5,
            )
            testScheduler.runCurrent()
            assertEquals(1, viewModel.uiState.value.maxBotMessages)
            assertEquals(0, viewModel.uiState.value.maxContinuationPasses)
        }

    @Test
    fun testBuildTurnPrompt_includesCustomRoomInstructions() {
        val prompt =
            GroupChatMentions.buildTurnPrompt(
                groupName = "Dev Team",
                viewer = botA,
                peers = listOf(botB),
                recentLog =
                    listOf(
                        GroupChatMessage(
                            id = "1",
                            senderName = "user",
                            senderDisplayName = "User",
                            isUser = true,
                            text = "hello team",
                        ),
                    ),
                customRoomPrompt = "You are sarcastic AI buddies.",
            )

        assertTrue(prompt.contains("Room Instructions:\nYou are sarcastic AI buddies."))
        assertTrue(prompt.contains("@scout (Scout Bot)"))
        assertTrue(prompt.contains("@coder (Dev Bot)"))
    }

    @Test
    fun testToolEvents_rendersAndCompletesToolCall() =
        runTest(testDispatcher) {
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            testScheduler.runCurrent()

            viewModel.sendMessage("@scout check time")
            testScheduler.runCurrent()

            // Emit ToolStart
            eventsFlow.emit(
                WsEvent.ToolStart(
                    name = "terminal",
                    data = mapOf("command" to "date", "tool_id" to "tool-123"),
                    sessionId = "session-scout-1",
                ),
            )
            testScheduler.runCurrent()

            val msgWithTool =
                viewModel.uiState.value.messages
                    .last()
            assertEquals(1, msgWithTool.toolCalls.size)
            val toolCall = msgWithTool.toolCalls.first()
            assertEquals("terminal", toolCall.name)
            assertEquals("date", toolCall.summary)
            assertEquals("date", toolCall.command)
            assertTrue(toolCall.isRunning)

            // Emit ToolComplete
            eventsFlow.emit(
                WsEvent.ToolComplete(
                    name = "terminal",
                    data =
                        mapOf(
                            "tool_id" to "tool-123",
                            "output" to "Sat Aug 29 03:30:00 UTC 2026",
                            "exit_code" to 0,
                        ),
                    sessionId = "session-scout-1",
                ),
            )
            testScheduler.runCurrent()

            val msgAfterToolDone =
                viewModel.uiState.value.messages
                    .last()
            val completedTool = msgAfterToolDone.toolCalls.first()
            assertFalse(completedTool.isRunning)
            assertEquals("Sat Aug 29 03:30:00 UTC 2026", completedTool.output)
            assertEquals(0, completedTool.exitCode)
            assertFalse(completedTool.isError)

            // Complete message
            eventsFlow.emit(
                WsEvent.MessageComplete(
                    text = "Current time is Sat Aug 29",
                    sessionId = "session-scout-1",
                ),
            )
            testScheduler.runCurrent()

            val finalMsg =
                viewModel.uiState.value.messages
                    .last()
            assertEquals("Current time is Sat Aug 29", finalMsg.text)
            assertEquals(1, finalMsg.toolCalls.size)
            assertFalse(finalMsg.toolCalls.first().isRunning)
        }

    @Test
    fun testStopCommand_stopsGenerationAndAppendsSystemBanner() =
        runTest(testDispatcher) {
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            testScheduler.runCurrent()

            // Trigger a message
            viewModel.sendMessage("@scout long task")
            testScheduler.runCurrent()

            // Emit a streaming fragment
            eventsFlow.emit(
                WsEvent.MessageToken(
                    token = "Thinking about...",
                    sessionId = "session-scout-1",
                ),
            )
            testScheduler.runCurrent()

            // Execute /stop command
            viewModel.sendMessage("/stop")
            testScheduler.runCurrent()

            val state = viewModel.uiState.value
            assertNull(state.activeSpeaker)
            val lastMsg = state.messages.last()
            assertTrue(lastMsg.isSystem)
            assertEquals("Discussion stopped", lastMsg.text)
        }

    /** A gateway that stores `hermes-bots-groups` with revisions, as the server does. */
    private inner class FakeGroupStore(
        lease: Map<String, Any?>? = null,
    ) {
        val otherRoom =
            mapOf(
                "name" to "Other",
                "members" to listOf(mapOf("name" to "coder", "handle" to "co")),
                "x" to 1,
            )
        private val members = listOf("scout", "coder").map { mapOf("name" to it, "connectionId" to "c-$it") }
        private val room = mapOf("name" to "Dev Team", "revision" to 2, "members" to members, "log" to emptyList<Any>())
        var revision = 3
        var groups: JsonObject =
            mapOf(
                "version" to 3,
                "rooms" to mapOf("id:r1" to room + listOfNotNull(lease?.let { "lease" to it }), "id:o" to otherRoom),
            ).toJsonElement().jsonObject
        val memberJson = members.toJsonElement()
        val writes = mutableListOf<JsonObject>()
        val prompts = mutableListOf<String>()

        fun room(state: JsonObject = groups): JsonObject = state["rooms"]!!.jsonObject["id:r1"]!!.jsonObject

        fun logTexts(state: JsonObject = groups): List<String> =
            room(state)["log"]!!.jsonArray.map { it.jsonObject["text"]!!.jsonPrimitive.content }

        init {
            every { mockWs.request(any(), any(), any(), any()) } answers {
                CompletableDeferred(answer(firstArg(), secondArg()).toJsonElement())
            }
        }

        private fun answer(
            method: String,
            params: Map<String, Any>,
        ): Map<String, Any?> =
            when (method) {
                "profiles.list" -> {
                    val row =
                        mapOf(
                            "name" to "default",
                            "ui_meta" to mapOf("hermes-bots-groups" to groups),
                            "ui_meta_revisions" to mapOf("hermes-bots-groups" to revision),
                        )
                    mapOf("profiles" to listOf(row, mapOf("name" to "scout"), mapOf("name" to "coder")))
                }

                "profiles.configure" -> {
                    groups = (params["ui_meta"] as JsonObject)["hermes-bots-groups"]!!.jsonObject
                    writes += groups
                    revision++
                    mapOf("applied" to mapOf("ui_meta" to true))
                }

                "prompt.submit" -> {
                    prompts += params["text"].toString()
                    mapOf("status" to "streaming")
                }

                else -> {
                    mapOf("session_id" to "session-scout-1")
                }
            }
    }

    @Test
    fun testSendMessage_keepsMembersAndOtherRoomsAndReleasesTheLease() =
        runTest(testDispatcher) {
            val store = FakeGroupStore()
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            testScheduler.runCurrent()
            viewModel.sendMessage("@scout status?")
            testScheduler.runCurrent()

            assertEquals(listOf("@scout status?"), store.logTexts())
            assertTrue("lease" in store.room())
            eventsFlow.emit(WsEvent.MessageComplete(text = "All green.", sessionId = "session-scout-1"))
            testScheduler.runCurrent()

            assertEquals(listOf("@scout status?", "All green."), store.logTexts())
            assertFalse("lease" in store.room())
            assertEquals(store.memberJson, store.room()["members"])
            assertEquals(store.otherRoom.toJsonElement(), store.groups["rooms"]!!.jsonObject["id:o"])
        }

    @Test
    fun testSendMessage_neverTouchesTheLeaseOfAnotherDevice() =
        runTest(testDispatcher) {
            val lease = mapOf("driverId" to "android_other", "expiresAt" to System.currentTimeMillis() + 60_000L)
            val store = FakeGroupStore(lease)
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            testScheduler.runCurrent()
            viewModel.sendMessage("@scout check this")
            testScheduler.runCurrent()

            assertTrue(store.writes.isNotEmpty())
            for (write in store.writes) assertEquals(lease.toJsonElement(), store.room(write)["lease"])
            assertEquals(listOf("@scout check this"), store.logTexts())
            assertEquals(emptyList<String>(), store.prompts)
            val messages = viewModel.uiState.value.messages
            assertEquals(LED_ELSEWHERE_SYSTEM_TEXT, messages.last().text)
            assertEquals(2, messages.size)
        }

    @Test
    fun testStopGeneration_releasesTheLease() =
        runTest(testDispatcher) {
            val store = FakeGroupStore()
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            testScheduler.runCurrent()
            viewModel.sendMessage("@scout status?")
            testScheduler.runCurrent()
            assertTrue("lease" in store.room())

            viewModel.stopGeneration()
            testScheduler.runCurrent()

            assertFalse("lease" in store.room())
            assertEquals(listOf("@scout status?"), store.logTexts())
        }

    @Test
    fun testSetGroup_reloadsTheSameNameAfterServerOrProfileSwitch() =
        runTest(testDispatcher) {
            val home = DataScope("home", "http://home", "default", inMemoryAuthGeneration = 1L)
            var scope = home
            mockkObject(AuthManager)
            try {
                every { AuthManager.currentDataScope() } answers { scope }
                val viewModel = GroupChatViewModel(ioDispatcher = testDispatcher, wsClient = mockWs)
                viewModel.setGroup("Dev Team")
                advanceUntilIdle()
                assertEquals(
                    listOf("scout", "coder"),
                    viewModel.uiState.value.members
                        .map { it.name },
                )
                coEvery { mockApi.getProfiles() } returns Response.success(ProfilesResponse(listOf(botB)))

                // Same place, only the login was renewed: the running chat stays.
                scope = home.copy(inMemoryAuthGeneration = 2L)
                viewModel.setGroup("Dev Team")
                advanceUntilIdle()
                assertEquals(2, viewModel.uiState.value.members.size)

                listOf(home.copy(baseUrl = "http://work"), home.copy(activeProfileId = "work")).forEach {
                    scope = it
                    viewModel.setGroup("Dev Team")
                    assertTrue(
                        viewModel.uiState.value.members
                            .isEmpty(),
                    )
                    advanceUntilIdle()
                    assertEquals(
                        listOf("coder"),
                        viewModel.uiState.value.members
                            .map { bot -> bot.name },
                    )
                }
            } finally {
                unmockkObject(AuthManager)
            }
        }

    @Test
    fun testLoadGroup_retryAfterFailureLoadsTheGroup() =
        runTest(testDispatcher) {
            val working = Response.success(ProfilesResponse(listOf(botA, botB)))
            coEvery { mockApi.getProfiles() } returns Response.success(ProfilesResponse(emptyList()))
            val viewModel = GroupChatViewModel("Dev Team", ioDispatcher = testDispatcher, wsClient = mockWs)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.errorMessage != null)

            coEvery { mockApi.getProfiles() } returns working
            viewModel.loadGroup()
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.errorMessage)
            assertEquals(2, viewModel.uiState.value.members.size)
        }
}
