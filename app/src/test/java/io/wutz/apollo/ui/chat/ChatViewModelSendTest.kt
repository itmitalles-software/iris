package io.wutz.apollo.ui.chat

import android.content.ContentResolver
import android.net.Uri
import io.mockk.*
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.Attachment
import io.wutz.apollo.data.model.BusySendMode
import io.wutz.apollo.data.model.PaginationInfo
import io.wutz.apollo.data.model.SessionMessage
import io.wutz.apollo.data.model.SessionMessagesResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.session.ActiveSessionHolder
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.notification.TurnCorrelationTracker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/** ChatViewModel behaviour: core send, attachment validation, session-create queuing, turn boundaries and acceptance folding. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelSendTest : ChatViewModelTestBase() {
    @Test
    fun sendMessage_mixedAttachmentsWithOversizedFileAreRejectedBeforeReading() =
        runTest {
            val (viewModel, _) = createViewModelWithSession()
            val contentResolver = mockk<ContentResolver>()
            every { app.contentResolver } returns contentResolver

            viewModel.addAttachment(
                uri = "content://image/photo",
                name = "photo.jpg",
                mimeType = "image/jpeg",
                size = 1024,
            )
            viewModel.addAttachment(
                uri = "content://oversized/archive",
                name = "archive.zip",
                mimeType = "application/zip",
                size = MAX_CHAT_ATTACHMENT_BYTES + 1,
            )

            assertFalse(viewModel.sendMessage("Inspect this archive"))
            advanceUntilIdle()

            assertEquals(2, viewModel.uiState.value.pendingAttachments.size)
            assertNull(viewModel.uiState.value.composerTextToRestore)
            assertTrue(
                viewModel.uiState.value.errorMessage
                    ?.en()
                    ?.contains("too large") == true,
            )
            verify(exactly = 0) { contentResolver.openInputStream(any()) }
        }

    @Test
    fun sendMessage_unknownSizeOversizedAttachmentRestoresComposerWithoutGhostMessage() =
        runTest {
            val (viewModel, _) = createViewModelWithSession()
            val uriString = "content://unknown/large-file"
            val mockUri = mockk<Uri>()
            val contentResolver = mockk<ContentResolver>()
            val oversizedStream =
                object : java.io.InputStream() {
                    private var remaining = MAX_CHAT_ATTACHMENT_BYTES + 1

                    override fun read(): Int = if (remaining-- > 0) 0 else -1

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        if (remaining <= 0) return -1
                        val count = minOf(length.toLong(), remaining).toInt()
                        remaining -= count
                        return count
                    }
                }
            mockkStatic(Uri::class)
            every { Uri.parse(uriString) } returns mockUri
            every { app.contentResolver } returns contentResolver
            every { contentResolver.openInputStream(mockUri) } returns oversizedStream

            viewModel.addAttachment(
                uri = uriString,
                name = "unknown-size.bin",
                mimeType = "application/octet-stream",
                size = 0,
            )

            viewModel.sendMessage("Inspect this file")
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.pendingAttachments.size)
            assertEquals("Inspect this file", viewModel.uiState.value.composerTextToRestore)
            assertFalse(
                viewModel.uiState.value.messages
                    .any { it.content == "Inspect this file" },
            )
            assertTrue(
                viewModel.uiState.value.errorMessage
                    ?.en()
                    ?.contains("too large") == true,
            )
        }

    @Test
    fun sendMessage_oversizedDuringSnapshotLeavesNoPersistedGhostMessage() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            val persistedBeforeSend = fakeRepo.dao.count()
            val uriString = "content://unknown/growing-file"
            val mockUri = mockk<Uri>()
            val contentResolver = mockk<ContentResolver>()
            val oversizedStream =
                object : java.io.InputStream() {
                    private var remaining = MAX_CHAT_ATTACHMENT_BYTES + 1

                    override fun read(): Int = if (remaining-- > 0) 0 else -1

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        if (remaining <= 0) return -1
                        val count = minOf(length.toLong(), remaining).toInt()
                        remaining -= count
                        return count
                    }
                }
            mockkStatic(Uri::class)
            every { Uri.parse(uriString) } returns mockUri
            every { app.contentResolver } returns contentResolver
            every { contentResolver.openInputStream(mockUri) } returns oversizedStream

            viewModel.addAttachment(
                uri = uriString,
                name = "growing-file.bin",
                mimeType = "application/octet-stream",
                size = 0,
            )

            viewModel.sendMessage("Inspect changing file")
            advanceUntilIdle()

            assertFalse(viewModel.streamingState.value.turnUsageBaselineCaptured)
            assertEquals(persistedBeforeSend, fakeRepo.dao.count())
            assertFalse(
                fakeRepo.dao
                    .getMessagesForSession("session-123")
                    .any { it.content == "Inspect changing file" },
            )
            assertEquals(1, viewModel.uiState.value.pendingAttachments.size)
            assertFalse(
                viewModel.uiState.value.messages
                    .any { it.content == "Inspect changing file" },
            )

            mockEventsFlow.emit(
                WsEvent.SessionUsage(
                    data = mapOf("usage" to mapOf("output" to 1300L)),
                    sessionId = sessionId,
                ),
            )
            advanceUntilIdle()
            viewModel.removeAttachment(0)
            viewModel.sendMessage("Retry without attachment")
            advanceUntilIdle()

            assertEquals(
                1300L,
                viewModel.streamingState.value.turnUsageBaseline
                    ?.outputTokens,
            )
            assertTrue(viewModel.streamingState.value.turnUsageBaselineCaptured)
        }

    @Test
    fun sendMessage_persistenceFailureRestoresComposerAndDoesNotDispatch() =
        runTest {
            fakeRepo = spyk(fakeRepo)
            coEvery {
                fakeRepo.persistMessage(match { it.content == "keep this prompt" }, any())
            } throws IllegalStateException("disk full")
            val (viewModel, _) = createViewModelWithSession()

            viewModel.sendMessage("keep this prompt")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.messages.any { it.content == "keep this prompt" })
            assertEquals("keep this prompt", state.composerTextToRestore)
            assertTrue(state.errorMessage?.en()?.contains("save") == true)
            assertFalse(state.isAgentTyping)
            verify(exactly = 0) { wsClient.sendMessage(any(), any(), any(), any()) }
        }

    @Test
    fun sendMessage_rawJsonFileAttachmentRetainsReference() =
        runTest {
            val (viewModel, _) = createViewModelWithSession()
            val uriString = "content://test/note"
            val uri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var snapshotFile: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse(uriString) } returns uri
            every { Uri.fromFile(any()) } answers {
                snapshotFile = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://private-note-copy"
            every { Uri.parse("file://private-note-copy") } returns snapshotUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(uri) } answers { "hello".byteInputStream() }
            every { resolver.openInputStream(snapshotUri) } answers { snapshotFile.inputStream() }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            every { wsClient.request(WsMethods.FILE_ATTACH, any(), any()) } returns
                CompletableDeferred<Any?>(
                    buildJsonObject {
                        put("attached", true)
                        put("ref_text", "@file:attachments/note.txt")
                    },
                )
            viewModel.addAttachment(uriString, "note.txt", "text/plain", 5)

            viewModel.sendMessage("Inspect file")
            advanceUntilIdle()

            verify {
                wsClient.sendMessage(any(), "@file:attachments/note.txt\n\nInspect file", any(), any())
            }
        }

    @Test
    fun sendMessage_laterGrowingAttachmentDoesNotPartiallyUploadEarlierAttachments() =
        runTest {
            val (viewModel, _) = createViewModelWithSession()
            val imageUriString = "content://image/valid"
            val growingUriString = "content://unknown/growing-file"
            val imageUri = mockk<Uri>()
            val growingUri = mockk<Uri>()
            val contentResolver = mockk<ContentResolver>()
            val oversizedStream =
                object : java.io.InputStream() {
                    private var remaining = MAX_CHAT_ATTACHMENT_BYTES + 1

                    override fun read(): Int = if (remaining-- > 0) 0 else -1

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        if (remaining <= 0) return -1
                        val count = minOf(length.toLong(), remaining).toInt()
                        remaining -= count
                        return count
                    }
                }
            mockkStatic(Uri::class)
            every { Uri.parse(imageUriString) } returns imageUri
            every { Uri.parse(growingUriString) } returns growingUri
            every { app.contentResolver } returns contentResolver
            every { contentResolver.openInputStream(imageUri) } returns
                java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
            every { contentResolver.openInputStream(growingUri) } returns oversizedStream

            viewModel.addAttachments(
                listOf(
                    Attachment(imageUriString, "photo.jpg", "image/jpeg", 4),
                    Attachment(growingUriString, "growing.bin", "application/octet-stream", 0),
                ),
            )

            viewModel.sendMessage("Inspect both")
            advanceUntilIdle()

            verify(exactly = 0) {
                wsClient.request(
                    match { it == WsMethods.IMAGE_ATTACH_BYTES || it == WsMethods.FILE_ATTACH },
                    any(),
                    any(),
                )
            }
            assertEquals(2, viewModel.uiState.value.pendingAttachments.size)
        }

    @Test
    fun sendMessage_oversizeResultAfterSessionSwitchDoesNotMutateNewSession() =
        runTest {
            stubSession456Rests(success = true)
            val (viewModel, _) = createViewModelWithSession()
            val uriString = "content://unknown/session-switch-large-file"
            val mockUri = mockk<Uri>()
            val contentResolver = mockk<ContentResolver>()
            val oversizedStream =
                object : java.io.InputStream() {
                    private var remaining = MAX_CHAT_ATTACHMENT_BYTES + 1

                    override fun read(): Int = if (remaining-- > 0) 0 else -1

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        if (remaining <= 0) return -1
                        val count = minOf(length.toLong(), remaining).toInt()
                        java.util.Arrays.fill(buffer, offset, offset + count, 0.toByte())
                        remaining -= count
                        return count
                    }
                }

            mockkStatic(Uri::class)
            every { Uri.parse(uriString) } returns mockUri
            every { app.contentResolver } returns contentResolver
            every { contentResolver.openInputStream(mockUri) } answers {
                viewModel.switchSession("session-456")
                oversizedStream
            }

            viewModel.addAttachment(
                uri = uriString,
                name = "large.bin",
                mimeType = "application/octet-stream",
                size = 0,
            )

            viewModel.sendMessage("Inspect in the old session")
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals("session-456", state.currentSessionId)
            assertTrue(state.pendingAttachments.isEmpty())
            assertNull(state.composerTextToRestore)
            assertNull(state.errorMessage)
        }

    @Test
    fun sendMessage_promptErrorAfterSessionSwitchDoesNotMutateNewSession() =
        runTest {
            stubSession456Rests(success = true)
            val (viewModel, oldSessionId) = createViewModelWithSession()
            val uriString = "content://file/session-switch-valid-file"
            val mockUri = mockk<Uri>()
            val contentResolver = mockk<ContentResolver>()
            val promptRequestId = "old-session-prompt"

            mockkStatic(Uri::class)
            every { Uri.parse(uriString) } returns mockUri
            every { app.contentResolver } returns contentResolver
            every { contentResolver.openInputStream(mockUri) } answers {
                viewModel.switchSession("session-456")
                java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
            }
            every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke(promptRequestId)
                promptRequestId
            }

            viewModel.addAttachment(
                uri = uriString,
                name = "valid.bin",
                mimeType = "application/octet-stream",
                size = 4,
            )

            viewModel.sendMessage("Send in the old session")
            advanceUntilIdle()

            verify(exactly = 0) {
                wsClient.sendMessage(
                    oldSessionId,
                    match { it.contains("Send in the old session") },
                    any(),
                    any(),
                )
            }
            assertFalse(viewModel.streamingState.value.turnUsageBaselineCaptured)

            val state = viewModel.uiState.value
            assertEquals("session-456", state.currentSessionId)
            assertNull(state.errorMessage)

            val resumeRequestId = sentRequestMethods.last { it.first == WsMethods.SESSION_RESUME }.second
            mockEventsFlow.emit(
                WsEvent.RpcResult(
                    resumeRequestId,
                    mapOf("session_id" to "session-456"),
                ),
            )
            advanceUntilIdle()
            mockEventsFlow.emit(
                WsEvent.SessionUsage(
                    data = mapOf("usage" to mapOf("output" to 9000L)),
                    sessionId = "session-456",
                ),
            )
            advanceUntilIdle()
            viewModel.sendMessage("Send in the new session")
            advanceUntilIdle()

            assertEquals(
                9000L,
                viewModel.streamingState.value.turnUsageBaseline
                    ?.outputTokens,
            )
            assertTrue(viewModel.streamingState.value.turnUsageBaselineCaptured)
            verify {
                wsClient.sendMessage(
                    "session-456",
                    match { it.contains("Send in the new session") },
                    any(),
                    any(),
                )
            }
        }

    @Test
    fun testSendMessage() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            ActiveSessionHolder.set(sessionId, "stale-session")

            viewModel.sendMessage("Hello Hermes")
            advanceUntilIdle()

            assertEquals(2, viewModel.uiState.value.messages.size)
            assertEquals(
                "Hello Hermes",
                viewModel.uiState.value.messages[1]
                    .content,
            )
            assertEquals(
                MessageRole.USER,
                viewModel.uiState.value.messages[1]
                    .role,
            )
            assertTrue(viewModel.uiState.value.isSending)
            assertEquals(sessionId, ActiveSessionHolder.resolveStoredSessionId(sessionId))

            verify { wsClient.sendMessage(sessionId, "Hello Hermes", any()) }
        }

    @Test
    fun idleAttachmentReceiptIsCommittedOnlyWithPrivateSnapshotUri() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var snapshotFile: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse("content://idle/photo") } returns sourceUri
            every { Uri.fromFile(any()) } answers {
                snapshotFile = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://private-idle-copy"
            every { Uri.parse("file://private-idle-copy") } returns snapshotUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers { byteArrayOf(1, 2, 3).inputStream() }
            every { resolver.openInputStream(snapshotUri) } answers { snapshotFile.inputStream() }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            every { wsClient.request(WsMethods.IMAGE_ATTACH_BYTES, any(), any()) } returns
                CompletableDeferred<Any?>(mapOf("attached" to true))

            viewModel.addAttachment("content://idle/photo", "photo.png", "image/png", 3)
            assertTrue(viewModel.sendMessage("Idle attachment"))
            assertTrue(store.all().isEmpty())
            advanceUntilIdle()

            assertTrue(snapshotFile.exists())
            assertEquals(
                "file://private-idle-copy",
                store
                    .all()
                    .single()
                    .attachments
                    .single()
                    .uri,
            )
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Idle attachment", any(), false) }
        }

    @Test
    fun retiredReceiptKeepsStagedImageReadableWhileBubbleStillReferencesIt() =
        runTest {
            // #1459: retiring the delivery receipt deleted the only file the visible bubble could load.
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var snapshotFile: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse("content://retire/photo") } returns sourceUri
            every { Uri.fromFile(any()) } answers {
                snapshotFile = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://private-retire-copy"
            every { Uri.parse("file://private-retire-copy") } returns snapshotUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers { byteArrayOf(1, 2, 3).inputStream() }
            every { resolver.openInputStream(snapshotUri) } answers { snapshotFile.inputStream() }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            every { wsClient.request(WsMethods.IMAGE_ATTACH_BYTES, any(), any()) } returns
                CompletableDeferred<Any?>(mapOf("attached" to true))
            every { wsClient.sendMessage(sessionId, "Retire me", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("retire-submit")
                "retire-submit"
            }

            viewModel.addAttachment("content://retire/photo", "photo.png", "image/png", 3)
            assertTrue(viewModel.sendMessage("Retire me"))
            advanceUntilIdle()
            mockEventsFlow.emit(
                WsEvent.RpcResult("retire-submit", mapOf("status" to "streaming", "user_row_id" to 91)),
            )
            advanceUntilIdle()
            assertTrue(snapshotFile.exists())

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            mockEventsFlow.emit(
                WsEvent.MessageComplete(
                    "Reply",
                    sessionId,
                    rawPayload =
                        mapOf(
                            "persisted_turn" to
                                mapOf("row_ids" to listOf(91, 92), "complete" to true, "user_row_id" to 91),
                        ),
                ),
            )
            advanceUntilIdle()

            assertTrue("The delivery receipt must retire", store.all().isEmpty())
            val bubble =
                viewModel.uiState.value.messages
                    .single { it.role == MessageRole.USER }
            assertEquals("file://private-retire-copy", bubble.attachments?.single()?.uri)
            assertTrue("The bubble's only image source was deleted at receipt retirement", snapshotFile.exists())
        }

    @Test
    fun slowAttachmentPrecommitKeepsLaterTextBehindItsReceipt() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var snapshotFile: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse("content://slow/first") } returns sourceUri
            every { Uri.fromFile(any()) } answers {
                snapshotFile = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://private-first-copy"
            every { Uri.parse("file://private-first-copy") } returns snapshotUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers {
                assertTrue(viewModel.sendMessage("Later text"))
                byteArrayOf(1, 2, 3).inputStream()
            }
            every { resolver.openInputStream(snapshotUri) } answers { snapshotFile.inputStream() }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            every { wsClient.request(WsMethods.IMAGE_ATTACH_BYTES, any(), any()) } returns
                CompletableDeferred<Any?>(mapOf("attached" to true))

            viewModel.addAttachment("content://slow/first", "first.png", "image/png", 3)
            assertTrue(viewModel.sendMessage("First attachment"))
            advanceUntilIdle()

            assertEquals(listOf("First attachment", "Later text"), store.all().map { it.text })
            assertTrue(store.all().zipWithNext().all { (a, b) -> a.createdAt < b.createdAt })
            assertEquals(PendingSendState.SENDING, store.all()[0].state)
            assertEquals(PendingSendState.QUEUED, store.all()[1].state)
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "First attachment", any(), false) }
            verify(exactly = 0) { wsClient.sendMessage(any(), "Later text", any(), any()) }
        }

    @Test
    fun idleIgnoresBusyModeAndSubmitsNormally() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            assertTrue(viewModel.sendMessage("Idle", BusySendMode.GUIDE))
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Idle", any(), false) }
            verify(exactly = 0) { wsClient.send(WsMethods.SESSION_STEER, any(), any()) }
        }

    @Test
    fun subagentActivityAloneDoesNotTurnAnIdleMainSessionBusy() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(
                WsEvent.SubagentEvent(
                    type = "subagent.progress",
                    payload = mapOf("subagent_id" to "child-1", "status" to "running"),
                    sessionId = sessionId,
                ),
            )
            advanceUntilIdle()
            viewModel.sendMessage("Main prompt", BusySendMode.GUIDE)
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Main prompt", any(), false) }
            verify(exactly = 0) { wsClient.send(WsMethods.SESSION_STEER, any(), any()) }
        }

    @Test
    fun toolStartMarksMainTurnBusyEvenWithoutMessageStart() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.ToolStart("shell", emptyMap(), sessionId))
            advanceUntilIdle()
            viewModel.sendMessage("Guide", BusySendMode.GUIDE)
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.send(WsMethods.SESSION_STEER, any(), any()) }
            verify(exactly = 0) { wsClient.sendMessage(sessionId, "Guide", any(), any()) }
        }

    @Test
    fun refreshSettingsPicksUpChangedSavedBusyMode() =
        runTest {
            var savedMode = BusySendMode.CORRECT
            every { AuthManager.getBusySendMode() } answers { savedMode }
            val viewModel = createViewModel()
            advanceUntilIdle()
            assertEquals(BusySendMode.CORRECT, viewModel.uiState.value.busySendMode)

            savedMode = BusySendMode.GUIDE
            viewModel.refreshSettings()
            advanceUntilIdle()
            assertEquals(BusySendMode.GUIDE, viewModel.uiState.value.busySendMode)
        }

    @Test
    fun rapidDuplicateTapCreatesOneReceiptAndOneRpc() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            assertTrue(viewModel.sendMessage("One tap"))
            assertFalse(viewModel.sendMessage("One tap"))
            advanceUntilIdle()
            assertEquals(1, viewModel.uiState.value.pendingSends.size)
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "One tap", any(), any()) }
        }

    @Test
    fun completePersistedTurnRetiresOnlyTheReceiptBoundToItsUserRow() =
        runTest {
            val sendStore = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = sendStore)
            every { wsClient.sendMessage(sessionId, "Durable", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("durable-submit")
                "durable-submit"
            }
            viewModel.sendMessage("Durable")
            advanceUntilIdle()
            mockEventsFlow.emit(
                WsEvent.RpcResult("durable-submit", mapOf("status" to "streaming", "user_row_id" to 77)),
            )
            advanceUntilIdle()

            val receipt = sendStore.all().single()
            assertEquals(77L, receipt.userRowId)
            assertEquals(
                77L,
                viewModel.uiState.value.messages
                    .single { it.id == receipt.id }
                    .serverRowId,
            )

            // Partial and foreign receipts never retire the local turn.
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            mockEventsFlow.emit(
                WsEvent.MessageComplete(
                    "Reply",
                    sessionId,
                    rawPayload =
                        mapOf(
                            "persisted_turn" to
                                mapOf(
                                    "row_ids" to listOf(77),
                                    "complete" to false,
                                    "user_row_id" to 77,
                                ),
                        ),
                ),
            )
            advanceUntilIdle()
            assertEquals(listOf(receipt.id), sendStore.all().map { it.id })
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            mockEventsFlow.emit(
                WsEvent.MessageComplete(
                    "Reply",
                    sessionId,
                    rawPayload =
                        mapOf(
                            "persisted_turn" to mapOf("row_ids" to listOf(78), "complete" to true, "user_row_id" to 78),
                        ),
                ),
            )
            advanceUntilIdle()
            assertEquals(listOf(receipt.id), sendStore.all().map { it.id })

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            mockEventsFlow.emit(
                WsEvent.MessageComplete(
                    "Reply",
                    sessionId,
                    rawPayload =
                        mapOf(
                            "persisted_turn" to
                                mapOf(
                                    "row_ids" to listOf(77, 79),
                                    "complete" to true,
                                    "user_row_id" to 77,
                                    "final_assistant_row_id" to 79,
                                ),
                        ),
                ),
            )
            advanceUntilIdle()
            assertTrue(sendStore.all().isEmpty())
            assertTrue(
                viewModel.uiState.value.messages
                    .any { it.id == receipt.id },
            )
        }

    @Test
    fun submitAckWithoutUserRowIdLeavesReceiptUnproven() =
        runTest {
            val sendStore = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = sendStore)
            every { wsClient.sendMessage(sessionId, "Legacy", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("legacy-submit")
                "legacy-submit"
            }
            viewModel.sendMessage("Legacy")
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult("legacy-submit", mapOf("status" to "streaming")))
            advanceUntilIdle()

            val receipt = sendStore.all().single()
            assertNull(receipt.userRowId)
            assertEquals(PendingSendState.ACCEPTED, receipt.state)
            assertTrue(
                viewModel.uiState.value.messages
                    .any { it.id == receipt.id && it.serverRowId == null },
            )
        }

    @Test
    fun `sendMessage while session create is in flight queues prompt and dispatches on SESSION_CREATE`() =
        runTest {
            val vm = createViewModel()
            advanceUntilIdle()

            mockConnectionStatus.value = ConnectionStatus.CONNECTED
            mockEventsFlow.emit(WsEvent.GatewayReady(null))
            advanceUntilIdle()

            val sentPrompts = mutableListOf<String>()
            every { wsClient.sendMessage(any(), capture(sentPrompts), any(), any()) } returns "req-send-1"

            vm.sendMessage("My super important long prompt")
            advanceUntilIdle()

            // Optimistic UI state has the user message immediately
            assertTrue(
                vm.uiState.value.messages
                    .any { it.content == "My super important long prompt" },
            )
            assertTrue(vm.uiState.value.isSending)
            // But wsClient.sendMessage not dispatched yet because session_id was null
            assertTrue(sentPrompts.isEmpty())

            // Now emit SESSION_CREATE result for the active session request
            val createReqId = sentRequestMethods.last { it.first == WsMethods.SESSION_CREATE }.second
            mockEventsFlow.emit(
                WsEvent.RpcResult(
                    createReqId,
                    mapOf("session_id" to "session-969", "stored_session_id" to "session-storage-969"),
                ),
            )
            advanceUntilIdle()

            // Prompt should be dispatched automatically!
            assertEquals(listOf("My super important long prompt"), sentPrompts)
            assertEquals("session-storage-969", vm.uiState.value.currentSessionId)
            assertTrue(
                vm.uiState.value.messages
                    .any { it.content == "My super important long prompt" },
            )
        }

    /**
     * The REST high-watermark must be read BEFORE prompt.submit leaves the
     * device. Capturing it afterwards lets a fast turn persist its assistant row
     * first, and a lower bound that already contains the reply can never exclude
     * a historical duplicate.
     */

    @Test
    fun sendMessage_readsTurnBoundaryBeforeSubmittingPrompt() =
        runTest {
            TurnCorrelationTracker.resetForTest()
            stubActiveProfile()
            val (viewModel, sessionId) = createViewModelWithSession()
            val events = mutableListOf<String>()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            coEvery { api.getSessionMessages(any(), any(), any(), any(), any(), any()) } answers {
                // Only the boundary probe asks for a single newest row.
                if (arg<Int?>(1) == 1 && arg<String?>(3) == "latest") events += "boundary"
                retrofit2.Response.success(
                    SessionMessagesResponse(
                        messages = listOf(SessionMessage(id = 41, role = "user", content = JsonPrimitive("hi"))),
                        pagination = PaginationInfo(limit = 1, offset = 0, order = "latest", returned = 1),
                    ),
                )
            }
            every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
                events += "submit"
                reqCount++
                val id = "req-msg-$reqCount"
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            viewModel.sendMessage("hello there")
            advanceUntilIdle()

            assertEquals(listOf("boundary", "submit"), events)
            assertEquals(41, TurnCorrelationTracker.boundaryFor("default", sessionId)?.beforeMessageId)
        }

    @Test
    fun sendMessage_stillSubmitsWhenBoundaryReadFails() =
        runTest {
            TurnCorrelationTracker.resetForTest()
            stubActiveProfile()
            val (viewModel, sessionId) = createViewModelWithSession()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            coEvery { api.getSessionMessages(any(), any(), any(), any(), any(), any()) } returns
                retrofit2.Response.error(500, "boom".toResponseBody())
            var submits = 0
            every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
                submits++
                reqCount++
                val id = "req-msg-$reqCount"
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            viewModel.sendMessage("hello there")
            advanceUntilIdle()

            assertEquals("REST health must never block sending chat", 1, submits)
            assertNull(TurnCorrelationTracker.boundaryFor("default", sessionId))
        }

    /**
     * A gateway that ignores `order=latest` answers a `limit=1` probe with the
     * OLDEST row; trusting that number would arm a boundary that is far too low
     * and let historical duplicates win. Without the pagination proof the turn is
     * left uncorrelatable, and the prompt still goes out.
     */

    @Test
    fun sendMessage_leavesTurnUncorrelatableWhenGatewayCannotConfirmOrder() =
        runTest {
            TurnCorrelationTracker.resetForTest()
            stubActiveProfile()
            val (viewModel, sessionId) = createViewModelWithSession()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            coEvery { api.getSessionMessages(any(), any(), any(), any(), any(), any()) } answers {
                retrofit2.Response.success(
                    SessionMessagesResponse(
                        messages = listOf(SessionMessage(id = 1, role = "user", content = JsonPrimitive("oldest"))),
                    ),
                )
            }
            var submits = 0
            every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
                submits++
                reqCount++
                val id = "req-msg-$reqCount"
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            viewModel.sendMessage("hello there")
            advanceUntilIdle()

            assertEquals(1, submits)
            assertNull(
                "Unconfirmed row order must not produce a boundary",
                TurnCorrelationTracker.boundaryFor("default", sessionId),
            )
        }

    /**
     * `AuthManager.activeProfileId` is null until a server profile is explicitly
     * selected, and the rest of AuthManager treats that as
     * [AuthManager.DEFAULT_PROFILE_ID]. A raw `.orEmpty()` made the whole feature
     * a no-op on a normal install: no boundary armed, so no reply notification
     * could ever be REST-auto-dismissed.
     */

    @Test
    fun sendMessage_nullActiveProfileArmsBoundaryUnderTheDefaultScope() =
        runTest {
            TurnCorrelationTracker.resetForTest()
            every { AuthManager.activeProfileId } returns MutableStateFlow<String?>(null)
            val (viewModel, sessionId) = createViewModelWithSession()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            coEvery { api.getSessionMessages(any(), any(), any(), any(), any(), any()) } answers {
                retrofit2.Response.success(
                    SessionMessagesResponse(
                        messages = listOf(SessionMessage(id = 41, role = "user", content = JsonPrimitive("hi"))),
                        pagination = PaginationInfo(limit = 1, offset = 0, order = "latest", returned = 1),
                    ),
                )
            }
            var submits = 0
            every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
                submits++
                reqCount++
                val id = "req-msg-$reqCount"
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            viewModel.sendMessage("hello there")
            advanceUntilIdle()

            assertEquals(1, submits)
            assertEquals(
                "A default-profile install must still be correlatable",
                41,
                TurnCorrelationTracker.boundaryFor(AuthManager.DEFAULT_PROFILE_ID, sessionId)?.beforeMessageId,
            )
        }

    /**
     * `pagination.order` is the only proof the gateway honoured `order=latest`.
     * A gateway that reports `oldest` answered the `limit=1` probe with the
     * OLDEST row, and that as a lower bound would sit below the whole transcript
     * — exactly what lets a historical duplicate win.
     */

    @Test
    fun sendMessage_leavesTurnUncorrelatableWhenGatewayReportsOldestOrder() =
        runTest {
            TurnCorrelationTracker.resetForTest()
            stubActiveProfile()
            val (viewModel, sessionId) = createViewModelWithSession()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            coEvery { api.getSessionMessages(any(), any(), any(), any(), any(), any()) } answers {
                retrofit2.Response.success(
                    SessionMessagesResponse(
                        messages = listOf(SessionMessage(id = 1, role = "user", content = JsonPrimitive("oldest"))),
                        pagination = PaginationInfo(limit = 1, offset = 0, order = "oldest", returned = 1),
                    ),
                )
            }
            var submits = 0
            every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
                submits++
                reqCount++
                val id = "req-msg-$reqCount"
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            viewModel.sendMessage("hello there")
            advanceUntilIdle()

            assertEquals(1, submits)
            assertNull(
                "An unproven row order must not produce a boundary",
                TurnCorrelationTracker.boundaryFor("default", sessionId),
            )
        }

    /**
     * A queued prompt runs behind a turn that is already in flight, so no clean
     * lower bound exists for it — it must not borrow the running turn's boundary.
     */

    @Test
    fun queuedPromptNeverArmsATurnBoundary() =
        runTest {
            TurnCorrelationTracker.resetForTest()
            stubActiveProfile()
            val (viewModel, sessionId) = createViewModelWithSession()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
                reqCount++
                val id = "req-msg-$reqCount"
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            viewModel.sendMessage("/queue do the thing")
            advanceUntilIdle()

            io.mockk.coVerify(exactly = 0) {
                api.getSessionMessages(any(), any(), any(), any(), any(), any())
            }
            assertNull(TurnCorrelationTracker.boundaryFor("default", sessionId))
        }

    @Test
    fun normalAcceptanceKeepsPromptVisibleBeforeAndDuringItsTurn() =
        runTest {
            val store = ChatSendStore()
            val (vm, session) = createViewModelWithSession(sendStore = store)
            every { wsClient.sendMessage(session, "live-prompt", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("live-submit")
                "live-submit"
            }
            assertTrue(vm.sendMessage("live-prompt"))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult("live-submit", mapOf("status" to "streaming", "user_row_id" to 10)))
            advanceUntilIdle()
            vm.syncCurrentSession()
            advanceUntilIdle()
            assertEquals(PendingSendState.ACCEPTED, store.all().single().state)
            assertEquals(
                "live-prompt",
                vm.transcriptState.value.messages
                    .single { it.role == MessageRole.USER }
                    .content,
            )
            mockEventsFlow.emit(WsEvent.MessageStart(session))
            mockEventsFlow.emit(WsEvent.MessageToken("Working", session))
            advanceUntilIdle()
            assertEquals(PendingSendState.ACCEPTED, store.all().single().state)
            assertTrue(
                vm.transcriptState.value.messages
                    .any { it.content == "live-prompt" },
            )
        }

    @Test
    fun gatewayQueuedAcceptanceStaysVisibleThroughPreviousTurnCompletion() =
        runTest {
            val store = ChatSendStore()
            val (vm, session) = createViewModelWithSession(sendStore = store)
            mockEventsFlow.emit(WsEvent.MessageStart(session))
            advanceUntilIdle()
            assertTrue(vm.sendMessage("guide-next", BusySendMode.GUIDE))
            advanceUntilIdle()
            val requestId = sentRequestMethods.last { it.first == WsMethods.SESSION_STEER }.second
            mockEventsFlow.emit(WsEvent.RpcResult(requestId, mapOf("status" to "queued", "user_row_id" to 10)))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.MessageComplete("Previous reply", session))
            advanceUntilIdle()
            vm.syncCurrentSession()
            advanceUntilIdle()

            assertEquals(PendingSendState.ACCEPTED, store.all().single().state)
            assertTrue(
                vm.transcriptState.value.messages
                    .any { it.content == "guide-next" },
            )
        }

    @Test
    fun changedReceiptIdentityDoesNotBlockNewPromptsOrFalselyConfirmDelivery() =
        runTest {
            val store = ChatSendStore()
            val (vm, session) = createViewModelWithSession(sendStore = store)
            every { wsClient.sendMessage(session, "probe-first", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("probe-submit")
                "probe-submit"
            }
            assertTrue(vm.sendMessage("probe-first"))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult("probe-submit", mapOf("status" to "streaming", "user_row_id" to 10)))
            advanceUntilIdle()
            coEvery { ApiClient.hermesApi.getSessionMessages(session, any(), any(), any(), any()) } returns
                Response.success(
                    SessionMessagesResponse(
                        messages =
                            listOf(
                                SessionMessage(id = 20, role = "user", content = JsonPrimitive("probe-first")),
                                SessionMessage(id = 21, role = "assistant", content = JsonPrimitive("probe-reply")),
                            ),
                        // Absolute-position backend: this case pins the legacy identity rules. With
                        // order=latest the complete newest page proves row 10 re-issued (#1520) and folds it.
                        pagination = PaginationInfo(),
                    ),
                )
            mockEventsFlow.emit(WsEvent.MessageStart(session))
            mockEventsFlow.emit(WsEvent.MessageComplete("probe-reply", session))
            advanceUntilIdle()
            vm.syncCurrentSession()
            advanceUntilIdle()
            assertEquals(
                2,
                vm.uiState.value.messages
                    .count { it.role == MessageRole.USER && it.content == "probe-first" },
            )
            assertEquals(
                "probe-first",
                vm.uiState.value.messages
                    .last()
                    .content,
            )
            // #1427: a mismatched history row cannot retire the gateway-confirmed receipt.
            assertEquals(PendingSendState.ACCEPTED, store.all().single().state)
            assertTrue(vm.uiState.value.isSessionReady)
            assertTrue(vm.sendMessage("probe-second"))
            advanceUntilIdle()
            assertTrue(
                vm.uiState.value.messages
                    .any { it.content == "probe-second" },
            )
            assertEquals(PendingSendState.SENDING, store.all().single { it.text == "probe-second" }.state)
            assertNull(vm.uiState.value.errorMessage)
            verify(exactly = 1) { wsClient.sendMessage(session, "probe-second", any(), any()) }
            verify(exactly = 1) { wsClient.sendMessage(session, "probe-first", any(), any()) }
            assertEquals(PendingSendState.ACCEPTED, store.all().single { it.text == "probe-first" }.state)
            // The accepted row 10 remains visible separately from the unrelated history row 20.
            assertEquals(
                2,
                vm.transcriptState.value.messages
                    .count { it.content == "probe-first" },
            )
        }

    @Test
    fun deliveredSendFoldsIntoCompactionReissuedRowOnSync() =
        runTest {
            val store = ChatSendStore()
            val (vm, _) = createViewModelWithSession(sendStore = store)
            val session = "session-456"

            fun page(vararg rows: SessionMessage) =
                Response.success(
                    SessionMessagesResponse(
                        rows.toList(),
                        pagination = PaginationInfo(limit = 150, offset = 0, order = "latest", returned = rows.size),
                    ),
                )
            val ts0 = JsonPrimitive(1_700_000_000.0)
            val older = SessionMessage(id = 5, role = "user", content = JsonPrimitive("first"), timestamp = ts0)
            val olderReply = SessionMessage(id = 6, role = "assistant", content = JsonPrimitive("ok"), timestamp = ts0)
            coEvery { ApiClient.hermesApi.getSessionMessages(session, any(), any(), any(), any()) } returns
                page(older, olderReply)
            vm.switchSession(session)
            advanceUntilIdle()
            val resumeId = sentRequestMethods.last { it.first == WsMethods.SESSION_RESUME }.second
            mockEventsFlow.emit(WsEvent.RpcResult(resumeId, mapOf("session_id" to "runtime-456", "resumed" to session)))
            advanceUntilIdle()
            every { wsClient.sendMessage(any(), "hello", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("hello-submit")
                "hello-submit"
            }
            assertTrue(vm.sendMessage("hello"))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult("hello-submit", mapOf("status" to "streaming", "user_row_id" to 10)))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.MessageStart(session))
            mockEventsFlow.emit(WsEvent.MessageComplete("reply", session))
            advanceUntilIdle()
            val sentAt =
                vm.uiState.value.messages
                    .single { it.content == "hello" }
                    .timestamp
            val ts = JsonPrimitive(sentAt / 1000.0)
            coEvery { ApiClient.hermesApi.getSessionMessages(session, any(), any(), any(), any()) } returns
                page(
                    older,
                    olderReply,
                    SessionMessage(id = 10, role = "user", content = JsonPrimitive("hello"), timestamp = ts),
                    SessionMessage(id = 11, role = "assistant", content = JsonPrimitive("reply"), timestamp = ts),
                )
            vm.syncCurrentSession()
            advanceUntilIdle()
            assertEquals(
                1,
                vm.uiState.value.messages
                    .count { it.content == "hello" },
            )
            coEvery { ApiClient.hermesApi.getSessionMessages(session, any(), any(), any(), any()) } returns
                page(
                    older,
                    olderReply,
                    SessionMessage(id = 20, role = "user", content = JsonPrimitive("hello"), timestamp = ts),
                    SessionMessage(id = 21, role = "assistant", content = JsonPrimitive("reply"), timestamp = ts),
                )
            vm.syncCurrentSession()
            advanceUntilIdle()
            // #1520: compaction re-issued the delivered send's row id (10 -> 20) without notice.
            val hello =
                vm.uiState.value.messages
                    .filter { it.content == "hello" }
            assertEquals(1, hello.size)
            assertEquals(20L, hello.single().serverRowId)
        }
}
