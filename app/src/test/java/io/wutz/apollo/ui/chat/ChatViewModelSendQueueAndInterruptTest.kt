package io.wutz.apollo.ui.chat

import android.content.ContentResolver
import android.net.Uri
import io.mockk.*
import io.wutz.apollo.data.model.BusySendMode
import io.wutz.apollo.data.model.PaginationInfo
import io.wutz.apollo.data.model.SessionMessage
import io.wutz.apollo.data.model.SessionMessagesResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.ws.JsonRpcError
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.WsMethods
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

/** ChatViewModel behaviour: busy mode, redirect, durable queue drain, interrupts and stale receipt guards. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelSendQueueAndInterruptTest : ChatViewModelTestBase() {
    @Test
    fun testSendMessageRedirectWhenStreaming() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()

            // First send starts streaming
            viewModel.sendMessage("Hello Hermes")
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isAgentTyping)

            // Second send while streaming triggers redirect
            viewModel.sendMessage("Wait, correction")
            advanceUntilIdle()

            verify { wsClient.sendRedirect(sessionId, "Wait, correction", any()) }
        }

    @Test
    fun rejectedRedirectRemovesGhostAndQueuesRecoverableText() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            var redirectId = ""
            every { wsClient.sendRedirect(sessionId, any(), any()) } answers {
                redirectId = "rejected-redirect"
                arg<((String) -> Unit)?>(2)?.invoke(redirectId)
                redirectId
            }

            viewModel.sendMessage("First turn")
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.sendMessage("Correction")
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult(redirectId, mapOf("status" to "rejected")))
            advanceUntilIdle()

            assertFalse(
                viewModel.uiState.value.messages
                    .any { it.content == "Correction" },
            )
            assertFalse(fakeRepo.loadMessages(sessionId).any { it.content == "Correction" })
            assertTrue(
                viewModel.uiState.value.pendingSends
                    .any { it.text == "Correction" },
            )
            assertTrue(viewModel.uiState.value.isAgentTyping)
        }

    @Test
    fun rejectedRedirectFallsBackToQueueAndRestHistoryRecoversOneUserRow() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            var redirectId = ""
            var queuedId = ""
            var historyHasCorrection = false
            every { wsClient.sendRedirect(sessionId, any(), any()) } answers {
                redirectId = "redirect-for-history"
                arg<((String) -> Unit)?>(2)?.invoke(redirectId)
                redirectId
            }
            every { wsClient.sendMessage(sessionId, "Correction", any(), true) } answers {
                queuedId = "queued-for-history"
                arg<((String) -> Unit)?>(2)?.invoke(queuedId)
                queuedId
            }
            coEvery {
                ApiClient.hermesApi.getSessionMessages(sessionId, any(), any(), any(), any())
            } answers {
                retrofit2.Response.success(
                    SessionMessagesResponse(
                        messages =
                            if (historyHasCorrection) {
                                listOf(
                                    SessionMessage(
                                        id = 12,
                                        role = "user",
                                        content = JsonPrimitive("Correction"),
                                        timestamp = JsonPrimitive(System.currentTimeMillis()),
                                    ),
                                )
                            } else {
                                emptyList()
                            },
                        pagination = PaginationInfo(order = "latest"),
                    ),
                )
            }

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.sendMessage("Correction")
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult(redirectId, mapOf("status" to "rejected")))
            advanceUntilIdle()
            assertFalse(
                viewModel.uiState.value.messages
                    .any { it.content == "Correction" },
            )

            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            assertEquals("queued-for-history", queuedId)
            mockEventsFlow.emit(WsEvent.RpcResult(queuedId, mapOf("status" to "queued")))
            advanceUntilIdle()
            assertEquals(
                PendingSendState.ACCEPTED,
                viewModel.uiState.value.pendingSends
                    .single()
                    .state,
            )

            historyHasCorrection = true
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            mockEventsFlow.emit(WsEvent.MessageComplete("Answered", sessionId))
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.pendingSends
                    .isEmpty(),
            )
            assertEquals(
                1,
                viewModel.uiState.value.messages
                    .count { it.content == "Correction" },
            )
            assertTrue(
                viewModel.uiState.value.messages
                    .any { it.content == "Correction" && it.canonicalRestId != null },
            )
        }

    @Test
    fun busyQueueWaitsForCompletionAndUsesQueuedSubmit() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()

            assertTrue(viewModel.sendMessage("Next turn", BusySendMode.QUEUE))
            advanceUntilIdle()
            assertEquals(
                PendingSendState.QUEUED,
                viewModel.uiState.value.pendingSends
                    .single()
                    .state,
            )
            verify(exactly = 0) { wsClient.sendMessage(any(), "Next turn", any(), any()) }

            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Next turn", any(), true) }
        }

    @Test
    fun queueTapAfterTurnCompletionSubmitsNormally() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()

            assertTrue(viewModel.sendMessage("Late queue tap", BusySendMode.QUEUE))
            advanceUntilIdle()

            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Late queue tap", any(), false) }
            assertFalse(
                viewModel.uiState.value.pendingSends
                    .any { it.text == "Late queue tap" && it.state == PendingSendState.QUEUED },
            )
        }

    @Test
    fun queueDrainKeepsOwnershipWhileFirstReceiptPersistenceIsSuspended() =
        runTest {
            fakeRepo = spyk(fakeRepo)
            val releasePersistence = CompletableDeferred<Unit>()
            var holdPersistence = false
            var preparationCount = 0
            coEvery { fakeRepo.persistMessage(match { it.content == "FIFO first" }, any()) } coAnswers {
                if (holdPersistence) {
                    preparationCount++
                    releasePersistence.await()
                }
                Unit
            }
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.sendMessage("FIFO first", BusySendMode.QUEUE)
            viewModel.sendMessage("FIFO second", BusySendMode.QUEUE)
            advanceUntilIdle()

            holdPersistence = true
            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            assertEquals(1, preparationCount)
            // A duplicate completion must not start another drain during pre-enqueue IO.
            mockEventsFlow.emit(WsEvent.MessageComplete("Done again", sessionId))
            advanceUntilIdle()
            val preparationsBeforeRelease = preparationCount
            releasePersistence.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, preparationsBeforeRelease)
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "FIFO first", any(), true) }
            verify(exactly = 0) { wsClient.sendMessage(sessionId, "FIFO second", any(), any()) }
        }

    @Test
    fun slashQueueSharesDurableLocalQueueWhileBusy() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.sendMessage("/queue after tools")
            advanceUntilIdle()
            assertEquals(
                PendingSendState.QUEUED,
                viewModel.uiState.value.pendingSends
                    .single()
                    .state,
            )
            verify(exactly = 0) { wsClient.sendMessage(any(), "after tools", any(), any()) }

            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "after tools", any(), true) }
        }

    @Test
    fun busyAttachmentIsSnapshottedAndQueuedWithoutRedirect() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var snapshotFile: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse("content://queued/photo") } returns sourceUri
            every { Uri.parse("file://queued-copy") } returns snapshotUri
            every { Uri.fromFile(any()) } answers {
                snapshotFile = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://queued-copy"
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers { byteArrayOf(1, 2, 3).inputStream() }
            every { resolver.openInputStream(snapshotUri) } answers { snapshotFile.inputStream() }
            io.mockk.mockkConstructor(android.util.Base64OutputStream::class)
            every {
                anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any())
            } returns Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            every { wsClient.request(WsMethods.IMAGE_ATTACH_BYTES, any(), any()) } returns
                CompletableDeferred<Any?>(mapOf("attached" to true))

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.addAttachment("content://queued/photo", "photo.png", "image/png", 3)
            viewModel.sendMessage("See photo")
            assertTrue("The receipt must not exist before the private snapshot completes", store.all().isEmpty())
            advanceUntilIdle()
            assertEquals(
                PendingSendState.QUEUED,
                viewModel.uiState.value.pendingSends
                    .single()
                    .state,
            )
            assertTrue(snapshotFile.exists())
            assertEquals(
                "file://queued-copy",
                store
                    .all()
                    .single()
                    .attachments
                    .single()
                    .uri,
            )
            verify(exactly = 0) { wsClient.sendRedirect(any(), any(), any()) }

            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "See photo", any(), true) }
        }

    @Test
    fun interruptAttachmentReceiptIsPrivateBeforeInterruptRequest() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            mockkStatic(Uri::class)
            every { Uri.parse("content://interrupt/note") } returns sourceUri
            every { Uri.fromFile(any()) } returns snapshotUri
            every { snapshotUri.toString() } returns "file://private-interrupt-copy"
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers { byteArrayOf(4, 5, 6).inputStream() }

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.addAttachment("content://interrupt/note", "note.txt", "text/plain", 3)
            assertTrue(viewModel.sendMessage("Replace with file", BusySendMode.INTERRUPT))
            assertTrue(store.all().isEmpty())
            advanceUntilIdle()

            assertEquals(
                "file://private-interrupt-copy",
                store
                    .all()
                    .single()
                    .attachments
                    .single()
                    .uri,
            )
            verify(exactly = 1) { wsClient.send(WsMethods.SESSION_INTERRUPT, any(), any()) }
            verify(exactly = 0) { wsClient.sendMessage(any(), "Replace with file", any(), any()) }
        }

    @Test
    fun busyAttachmentSnapshotFailureRestoresDraftWithoutReceiptOrGhost() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val sourceUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            mockkStatic(Uri::class)
            every { Uri.parse("content://queued/missing") } returns sourceUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } returns null

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.addAttachment("content://queued/missing", "missing.txt", "text/plain", 4)

            assertTrue(viewModel.sendMessage("Keep my draft", BusySendMode.QUEUE))
            advanceUntilIdle()

            assertTrue(store.all().isEmpty())
            assertEquals("Keep my draft", viewModel.uiState.value.composerTextToRestore)
            assertEquals(
                "content://queued/missing",
                viewModel.uiState.value.pendingAttachments
                    .single()
                    .uri,
            )
            assertFalse(
                viewModel.uiState.value.messages
                    .any { it.content == "Keep my draft" },
            )
            verify(exactly = 0) { wsClient.sendMessage(any(), "Keep my draft", any(), any()) }
        }

    @Test
    fun busyAttachmentSnapshotFinishingAfterSessionSwitchDoesNotCommitOrSubmit() =
        runTest {
            stubSession456Rests(success = true)
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var stagedFile: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse("content://queued/session-switch") } returns sourceUri
            every { Uri.fromFile(any()) } answers {
                stagedFile = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://stale-copy"
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers {
                viewModel.switchSession("session-456")
                byteArrayOf(1, 2, 3).inputStream()
            }

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.addAttachment(
                "content://queued/session-switch",
                "switch.txt",
                "text/plain",
                3,
            )
            assertTrue(viewModel.sendMessage("Old session queued", BusySendMode.QUEUE))
            assertFalse(
                viewModel.uiState.value.messages
                    .any { it.content == "Old session queued" },
            )

            advanceUntilIdle()

            assertEquals("session-456", viewModel.uiState.value.currentSessionId)
            // Never submitted, but kept in its own chat: the composer was already cleared.
            val kept = store.all().single()
            assertEquals(sessionId, kept.sessionId)
            assertEquals("Old session queued", kept.text)
            assertEquals(PendingSendState.REJECTED, kept.state)
            assertTrue(stagedFile.exists())
            assertTrue(
                viewModel.uiState.value.pendingSends
                    .isEmpty(),
            )
            verify(exactly = 0) { wsClient.sendMessage(any(), "Old session queued", any(), any()) }
        }

    @Test
    fun stalePromptAckAfterSessionSwitchKeepsOldReceiptAndCurrentSessionClear() =
        runTest {
            stubSession456Rests(success = true)
            val sendStore = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = sendStore)
            val requestId = "old-prompt"
            every { wsClient.sendMessage(sessionId, "Old session", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke(requestId)
                requestId
            }
            viewModel.sendMessage("Old session")
            advanceUntilIdle()
            viewModel.switchSession("session-456")
            advanceUntilIdle()

            mockEventsFlow.emit(WsEvent.RpcResult(requestId, mapOf("status" to "streaming")))
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.pendingSends
                    .isEmpty(),
            )
            // The exact old RPC ACK belongs to its original receipt, not the new chat.
            assertEquals(PendingSendState.ACCEPTED, sendStore.all().single().state)
            assertTrue(sendStore.all().single().requiresExactReconciliation)
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Old session", any(), any()) }
        }

    @Test
    fun lateRpcErrorCannotOverwriteNewerReceiptAttempt() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            every { wsClient.sendMessage(sessionId, "Retry me", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("attempt-one")
                "attempt-one"
            }
            assertTrue(viewModel.sendMessage("Retry me"))
            advanceUntilIdle()
            val receipt = store.all().single()
            store.update(receipt.id) { it.copy(attempts = it.attempts + 1, state = PendingSendState.ACCEPTED) }

            mockEventsFlow.emit(WsEvent.RpcError("attempt-one", JsonRpcError(4010, "old failure")))
            advanceUntilIdle()
            assertEquals(PendingSendState.ACCEPTED, store.all().single().state)
            assertEquals(receipt.attempts + 1, store.all().single().attempts)
        }

    @Test
    fun lateAckForReplacedSameSessionReceiptCannotConfirmNewAttemptOrMessage() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            every { wsClient.sendMessage(sessionId, "Replaced ACK", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("old-ack")
                "old-ack"
            }
            assertTrue(viewModel.sendMessage("Replaced ACK"))
            advanceUntilIdle()
            val original = store.all().single()
            val replacement = original.copy(attempts = original.attempts + 1, state = PendingSendState.SENDING)
            store.put(replacement)
            val messages = viewModel.uiState.value.messages

            mockEventsFlow.emit(WsEvent.RpcResult("old-ack", mapOf("status" to "streaming", "user_row_id" to 991)))
            advanceUntilIdle()

            assertEquals(replacement, store.all().single())
            assertEquals(messages, viewModel.uiState.value.messages)
            assertNull(
                viewModel.uiState.value.messages
                    .single { it.id == original.id }
                    .serverRowId,
            )
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Replaced ACK", any(), any()) }
        }

    @Test
    fun lateErrorForReplacedSameSessionReceiptCannotRejectNewAttemptOrClearMessages() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            every { wsClient.sendMessage(sessionId, "Replaced error", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("old-error")
                "old-error"
            }
            assertTrue(viewModel.sendMessage("Replaced error"))
            advanceUntilIdle()
            val original = store.all().single()
            val replacement = original.copy(attempts = original.attempts + 1, state = PendingSendState.SENDING)
            store.put(replacement)
            val messages = viewModel.uiState.value.messages
            val errorMessage = viewModel.uiState.value.errorMessage

            mockEventsFlow.emit(WsEvent.RpcError("old-error", JsonRpcError(4001, "stale rejection")))
            advanceUntilIdle()

            assertEquals(replacement, store.all().single())
            assertEquals(messages, viewModel.uiState.value.messages)
            assertEquals(errorMessage, viewModel.uiState.value.errorMessage)
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Replaced error", any(), any()) }
        }

    @Test
    fun expiredRequestForReplacedSameSessionReceiptCannotQuarantineNewAttempt() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            every { wsClient.sendMessage(sessionId, "Replaced timeout", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("old-timeout")
                "old-timeout"
            }
            assertTrue(viewModel.sendMessage("Replaced timeout"))
            advanceUntilIdle()
            val original = store.all().single()
            val replacement = original.copy(attempts = original.attempts + 1, state = PendingSendState.SENDING)
            store.put(replacement)
            val messages = viewModel.uiState.value.messages

            viewModel.expireOutgoingRequest("old-timeout")
            advanceUntilIdle()

            assertEquals(replacement, store.all().single())
            assertEquals(messages, viewModel.uiState.value.messages)
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Replaced timeout", any(), any()) }
        }

    @Test
    fun expiredHardInterruptForReplacedSameSessionReceiptCannotQuarantineNewAttempt() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            assertTrue(viewModel.sendMessage("Replaced interrupt", BusySendMode.INTERRUPT))
            advanceUntilIdle()
            val interruptId = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            val original = store.all().single()
            val replacement = original.copy(attempts = original.attempts + 1, state = PendingSendState.SENDING)
            store.put(replacement)
            val messages = viewModel.uiState.value.messages

            viewModel.expireOutgoingRequest(interruptId)
            advanceUntilIdle()

            assertEquals(replacement, store.all().single())
            assertEquals(messages, viewModel.uiState.value.messages)
            verify(exactly = 0) { wsClient.sendMessage(any(), "Replaced interrupt", any(), any()) }
        }

    @Test
    fun lateHardInterruptAckCannotDispatchReplacedSameSessionAttempt() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            assertTrue(viewModel.sendMessage("Interrupt replacement", BusySendMode.INTERRUPT))
            advanceUntilIdle()
            val id = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            val receipt = store.all().single()
            val replacement = receipt.copy(attempts = receipt.attempts + 1, state = PendingSendState.SENDING)
            store.put(replacement)
            val before = viewModel.uiState.value
            val streamBefore = viewModel.streamingState.value

            mockEventsFlow.emit(WsEvent.RpcResult(id, mapOf("status" to "interrupted")))
            advanceUntilIdle()

            assertEquals(replacement, store.all().single())
            assertEquals(before.messages, viewModel.uiState.value.messages)
            assertEquals(before, viewModel.uiState.value)
            assertEquals(streamBefore, viewModel.streamingState.value)
            verify(exactly = 0) { wsClient.sendMessage(any(), "Interrupt replacement", any(), any()) }
        }

    @Test
    fun lateHardInterruptErrorCannotRejectReplacedSameSessionAttempt() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            assertTrue(viewModel.sendMessage("Interrupt replacement", BusySendMode.INTERRUPT))
            advanceUntilIdle()
            val id = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            val receipt = store.all().single()
            val replacement = receipt.copy(attempts = receipt.attempts + 1, state = PendingSendState.SENDING)
            store.put(replacement)
            val before = viewModel.uiState.value
            val streamBefore = viewModel.streamingState.value

            mockEventsFlow.emit(WsEvent.RpcError(id, JsonRpcError(4001, "old interrupt")))
            advanceUntilIdle()

            assertEquals(replacement, store.all().single())
            assertEquals(before.messages, viewModel.uiState.value.messages)
            assertEquals(before, viewModel.uiState.value)
            assertEquals(streamBefore, viewModel.streamingState.value)
            verify(exactly = 0) { wsClient.sendMessage(any(), "Interrupt replacement", any(), any()) }
        }

    @Test
    fun lateHardInterruptAckCannotQuarantineReplacedStaleSessionAttempt() =
        runTest {
            stubSession456Rests(success = true)
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            assertTrue(viewModel.sendMessage("Interrupt replacement", BusySendMode.INTERRUPT))
            advanceUntilIdle()
            val id = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            viewModel.switchSession("session-456")
            advanceUntilIdle()
            val receipt = store.all().single()
            val replacement = receipt.copy(attempts = receipt.attempts + 1, state = PendingSendState.SENDING)
            store.put(replacement)
            val before = viewModel.uiState.value
            val streamBefore = viewModel.streamingState.value

            mockEventsFlow.emit(WsEvent.RpcResult(id, mapOf("status" to "interrupted")))
            advanceUntilIdle()

            assertEquals(replacement, store.all().single())
            assertEquals(before.messages, viewModel.uiState.value.messages)
            assertEquals(before, viewModel.uiState.value)
            assertEquals(streamBefore, viewModel.streamingState.value)
            verify(exactly = 0) { wsClient.sendMessage(any(), "Interrupt replacement", any(), any()) }
        }

    @Test
    fun lateHardInterruptErrorCannotQuarantineReplacedStaleSessionAttempt() =
        runTest {
            stubSession456Rests(success = true)
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            assertTrue(viewModel.sendMessage("Interrupt replacement", BusySendMode.INTERRUPT))
            advanceUntilIdle()
            val id = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            viewModel.switchSession("session-456")
            advanceUntilIdle()
            val receipt = store.all().single()
            val replacement = receipt.copy(attempts = receipt.attempts + 1, state = PendingSendState.SENDING)
            store.put(replacement)
            val before = viewModel.uiState.value
            val streamBefore = viewModel.streamingState.value

            mockEventsFlow.emit(WsEvent.RpcError(id, JsonRpcError(4001, "old interrupt")))
            advanceUntilIdle()

            assertEquals(replacement, store.all().single())
            assertEquals(before.messages, viewModel.uiState.value.messages)
            assertEquals(before, viewModel.uiState.value)
            assertEquals(streamBefore, viewModel.streamingState.value)
            verify(exactly = 0) { wsClient.sendMessage(any(), "Interrupt replacement", any(), any()) }
        }

    @Test
    fun staleSessionRpcErrorCannotOverwriteReceiptFromOldSession() =
        runTest {
            stubSession456Rests(success = true)
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            every { wsClient.sendMessage(sessionId, "Old session error", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("old-error")
                "old-error"
            }
            assertTrue(viewModel.sendMessage("Old session error"))
            advanceUntilIdle()
            viewModel.switchSession("session-456")
            advanceUntilIdle()
            val receipt = store.all().single()
            store.update(receipt.id) { it.copy(state = PendingSendState.ACCEPTED) }

            mockEventsFlow.emit(WsEvent.RpcError("old-error", JsonRpcError(4001, "old failure")))
            advanceUntilIdle()
            assertEquals(PendingSendState.ACCEPTED, store.all().single().state)
        }

    @Test
    fun busyGuideUsesSteerAndUnsupportedFallsBackToQueueWithoutInterrupt() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()

            viewModel.sendMessage("Keep the tests", BusySendMode.GUIDE)
            advanceUntilIdle()
            val id = sentRequestMethods.last { it.first == WsMethods.SESSION_STEER }.second
            mockEventsFlow.emit(WsEvent.RpcError(id, JsonRpcError(4010, "steer unsupported")))
            advanceUntilIdle()

            assertEquals(
                PendingSendState.QUEUED,
                viewModel.uiState.value.pendingSends
                    .single()
                    .state,
            )
            verify(exactly = 0) { wsClient.send(WsMethods.SESSION_INTERRUPT, any(), any()) }
        }

    @Test
    fun interruptWithUnknownDeliverySubmitsWithoutReplayingEarlierPrompt() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            every { wsClient.sendMessage(sessionId, "Uncertain", any(), false) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("uncertain-submit")
                "uncertain-submit"
            }

            viewModel.sendMessage("Uncertain")
            advanceUntilIdle()
            viewModel.expireOutgoingRequest("uncertain-submit")
            advanceUntilIdle()

            viewModel.sendMessage("Replacement", BusySendMode.INTERRUPT)
            advanceUntilIdle()

            val replacement =
                viewModel.uiState.value.pendingSends
                    .single { it.text == "Replacement" }
            assertEquals(BusySendMode.CORRECT, replacement.mode)
            assertEquals(PendingSendState.SENDING, replacement.state)
            assertEquals(
                PendingSendState.UNKNOWN,
                viewModel.uiState.value.pendingSends
                    .single { it.text == "Uncertain" }
                    .state,
            )
            verify(exactly = 0) { wsClient.send(WsMethods.SESSION_INTERRUPT, any(), any()) }
            verify(exactly = 1) { wsClient.sendMessage(any(), "Replacement", any(), any()) }
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Uncertain", any(), any()) }
        }

    @Test
    fun interruptWithAcceptedDeliverySubmitsWithoutReplayingEarlierPrompt() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            every { wsClient.sendMessage(sessionId, "Accepted", any(), false) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("accepted-submit")
                "accepted-submit"
            }

            viewModel.sendMessage("Accepted")
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult("accepted-submit", mapOf("status" to "streaming")))
            advanceUntilIdle()

            viewModel.sendMessage("Replacement", BusySendMode.INTERRUPT)
            advanceUntilIdle()

            val replacement =
                viewModel.uiState.value.pendingSends
                    .single { it.text == "Replacement" }
            assertEquals(BusySendMode.CORRECT, replacement.mode)
            assertEquals(PendingSendState.SENDING, replacement.state)
            assertEquals(
                PendingSendState.ACCEPTED,
                viewModel.uiState.value.pendingSends
                    .single { it.text == "Accepted" }
                    .state,
            )
            verify(exactly = 0) { wsClient.send(WsMethods.SESSION_INTERRUPT, any(), any()) }
            verify(exactly = 1) { wsClient.sendMessage(any(), "Replacement", any(), any()) }
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Accepted", any(), any()) }
        }

    @Test
    fun interruptAfterCompletedTurnSubmitsNormally() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()

            viewModel.sendMessage("Fresh turn", BusySendMode.INTERRUPT)
            advanceUntilIdle()

            verify(exactly = 0) { wsClient.send(WsMethods.SESSION_INTERRUPT, any(), any()) }
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Fresh turn", any(), false) }
        }

    @Test
    fun lateCompletionAfterInterruptUpdatesSealedReplyInPlace() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            mockEventsFlow.emit(WsEvent.MessageToken("partial reply", sessionId))
            advanceUntilIdle()
            val originalId =
                viewModel.streamingState.value.streamingMessage!!
                    .id

            viewModel.interruptSession()
            advanceUntilIdle()
            val id = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            mockEventsFlow.emit(WsEvent.RpcResult(id, mapOf("status" to "interrupted")))
            advanceUntilIdle()
            assertNull(viewModel.streamingState.value.streamingMessage)

            mockEventsFlow.emit(WsEvent.MessageToken("late tail", sessionId))
            advanceUntilIdle()
            assertNull(viewModel.streamingState.value.streamingMessage)
            mockEventsFlow.emit(WsEvent.MessageComplete("partial reply with final tail", sessionId))
            advanceUntilIdle()

            val messages = viewModel.uiState.value.messages
            val replies = messages.filter { it.role == MessageRole.ASSISTANT }
            assertEquals(1, replies.size)
            assertEquals(originalId, replies.single().id)
            assertEquals("partial reply with final tail", replies.single().content)
            assertTrue(
                messages.indexOf(replies.single()) < messages.indexOfFirst { it.content == "Session interrupted" },
            )
            assertNull(viewModel.streamingState.value.interruptedMessage)
        }

    @Test
    fun hardInterruptWaitsForAckBeforeSubmitting() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()

            viewModel.sendMessage("Urgent", BusySendMode.INTERRUPT)
            advanceUntilIdle()
            verify(exactly = 0) { wsClient.sendMessage(any(), "Urgent", any(), any()) }
            val id = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            mockEventsFlow.emit(WsEvent.RpcResult(id, mapOf("status" to "interrupted")))
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Urgent", any(), true) }
        }

    @Test
    fun notInterruptedQueuesKnownUnsentReplacementAndSubmitsExactlyOnce() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()

            viewModel.sendMessage("Replacement", BusySendMode.INTERRUPT)
            advanceUntilIdle()
            val interruptId = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second

            mockEventsFlow.emit(WsEvent.RpcResult(interruptId, mapOf("status" to "not_interrupted")))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult(interruptId, mapOf("status" to "not_interrupted")))
            advanceUntilIdle()

            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Replacement", any(), true) }
            assertEquals(
                PendingSendState.SENDING,
                viewModel.uiState.value.pendingSends
                    .single { it.text == "Replacement" }
                    .state,
            )
        }

    @Test
    fun lateNotInterruptedDoesNotClearOrRaceANewerSameSessionTurn() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.sendMessage("Replacement", BusySendMode.INTERRUPT)
            advanceUntilIdle()
            val interruptId = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            mockEventsFlow.emit(WsEvent.MessageToken("new turn", sessionId))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult(interruptId, mapOf("status" to "not_interrupted")))
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.isMainTurnBusy)
            assertEquals(
                "new turn",
                viewModel.streamingState.value.streamingMessage
                    ?.content,
            )
            assertEquals(
                PendingSendState.QUEUED,
                viewModel.uiState.value.pendingSends
                    .single { it.text == "Replacement" }
                    .state,
            )
            verify(exactly = 0) { wsClient.sendMessage(any(), "Replacement", any(), any()) }

            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Replacement", any(), true) }
        }

    @Test
    fun lateInterruptedDoesNotClearOrDispatchAcrossANewerSameSessionTurn() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.sendMessage("Replacement", BusySendMode.INTERRUPT)
            advanceUntilIdle()
            val interruptId = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            mockEventsFlow.emit(WsEvent.MessageToken("new turn", sessionId))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult(interruptId, mapOf("status" to "interrupted")))
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.isMainTurnBusy)
            assertEquals(
                "new turn",
                viewModel.streamingState.value.streamingMessage
                    ?.content,
            )
            assertEquals(
                PendingSendState.QUEUED,
                viewModel.uiState.value.pendingSends
                    .single { it.text == "Replacement" }
                    .state,
            )
            verify(exactly = 0) { wsClient.sendMessage(any(), "Replacement", any(), any()) }

            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Replacement", any(), true) }
        }

    @Test
    fun attachmentInterruptUsesTurnCapturedAtClickAndQueuesIfCopyOutlivesIt() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var snapshotFile: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse("content://interrupt/slow") } returns sourceUri
            every { Uri.fromFile(any()) } answers {
                snapshotFile = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://private-slow-copy"
            every { Uri.parse("file://private-slow-copy") } returns snapshotUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers {
                mockEventsFlow.tryEmit(WsEvent.MessageStart(sessionId))
                byteArrayOf(1, 2, 3).inputStream()
            }
            every { resolver.openInputStream(snapshotUri) } answers { snapshotFile.inputStream() }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            every { wsClient.request(WsMethods.FILE_ATTACH, any(), any()) } returns
                CompletableDeferred<Any?>(mapOf("ref_text" to "@file:slow.txt"))

            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.addAttachment("content://interrupt/slow", "slow.txt", "text/plain", 3)
            assertTrue(viewModel.sendMessage("Captured turn", BusySendMode.INTERRUPT))
            advanceUntilIdle()

            val receipt = store.all().single()
            assertEquals(PendingSendState.QUEUED, receipt.state)
            assertEquals(BusySendMode.QUEUE, receipt.mode)
            verify(exactly = 0) { wsClient.send(WsMethods.SESSION_INTERRUPT, any(), any()) }
            verify(exactly = 0) { wsClient.sendMessage(any(), any(), any(), any()) }

            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            verify(
                exactly = 1,
            ) { wsClient.sendMessage(sessionId, "@file:slow.txt\n\nCaptured turn", any(), true) }
        }

    @Test
    fun stopParksLocalQueueAndSendNowUnparksIt() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.sendMessage("Later", BusySendMode.QUEUE)
            advanceUntilIdle()
            val queuedId =
                viewModel.uiState.value.pendingSends
                    .single()
                    .id

            viewModel.interruptSession()
            advanceUntilIdle()
            assertEquals(
                PendingSendState.PARKED,
                viewModel.uiState.value.pendingSends
                    .single()
                    .state,
            )
            val stopId = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            mockEventsFlow.emit(WsEvent.RpcResult(stopId, mapOf("status" to "interrupted")))
            advanceUntilIdle()
            verify(exactly = 0) { wsClient.sendMessage(any(), "Later", any(), any()) }

            viewModel.sendQueuedNow(queuedId)
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Later", any(), true) }
        }

    @Test
    fun acceptedReceiptReleasesNextQueuedSubmissionWithoutWaitingForHistory() =
        runTest {
            val (viewModel, sessionId) = createViewModelWithSession()
            every { wsClient.sendMessage(sessionId, "First", any(), true) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("first-queued-submit")
                "first-queued-submit"
            }
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.sendMessage("First", BusySendMode.QUEUE)
            viewModel.sendMessage("Second", BusySendMode.QUEUE)
            advanceUntilIdle()

            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            mockEventsFlow.emit(WsEvent.RpcResult("first-queued-submit", mapOf("status" to "queued")))
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            val second =
                viewModel.uiState.value.pendingSends
                    .single { it.text == "Second" }
            viewModel.sendQueuedNow(second.id)
            advanceUntilIdle()

            assertEquals(
                PendingSendState.SENDING,
                viewModel.uiState.value.pendingSends
                    .single { it.id == second.id }
                    .state,
            )
            verify(exactly = 0) { wsClient.send(WsMethods.SESSION_INTERRUPT, any(), any()) }
            verify(exactly = 1) { wsClient.sendMessage(sessionId, "Second", any(), true) }
        }
}
