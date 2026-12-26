package io.wutz.apollo.ui.chat

import android.content.ContentResolver
import android.content.SharedPreferences
import android.net.Uri
import io.mockk.*
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.Attachment
import io.wutz.apollo.data.model.BusySendMode
import io.wutz.apollo.data.ws.WsEvent
import io.wutz.apollo.data.ws.WsMethods
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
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

/** ChatViewModel behaviour: manual retries, legacy URI quarantine, timeouts and unknown/acknowledged pending sends. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelSendRetryAndRecoveryTest : ChatViewModelTestBase() {
    @Test
    fun manualAttachmentRetryCannotOverlapActiveQueuePreparation() =
        runTest {
            fakeRepo = spyk(fakeRepo)
            val releasePersistence = CompletableDeferred<Unit>()
            var holdPersistence = false
            var preparations = 0
            coEvery { fakeRepo.persistMessage(match { it.content == "Queued attachment" }, any()) } coAnswers {
                if (holdPersistence) {
                    preparations++
                    releasePersistence.await()
                }
                Unit
            }
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var snapshot: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse("content://queue/overlap") } returns sourceUri
            every { Uri.fromFile(any()) } answers {
                snapshot = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://queue-overlap"
            every { Uri.parse("file://queue-overlap") } returns snapshotUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers { byteArrayOf(1, 2, 3).inputStream() }
            every { resolver.openInputStream(snapshotUri) } answers { snapshot.inputStream() }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            every { wsClient.request(WsMethods.FILE_ATTACH, any(), any()) } returns
                CompletableDeferred<Any?>(mapOf("ref_text" to "@file:overlap.txt"))
            mockEventsFlow.emit(WsEvent.MessageStart(sessionId))
            advanceUntilIdle()
            viewModel.addAttachment("content://queue/overlap", "overlap.txt", "text/plain", 3)
            viewModel.sendMessage("Queued attachment", BusySendMode.QUEUE)
            advanceUntilIdle()
            val receipt = store.all().single()
            holdPersistence = true
            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            assertEquals(1, preparations)

            viewModel.sendQueuedNow(receipt.id)
            viewModel.sendQueuedNow(receipt.id)
            advanceUntilIdle()
            val preparationsBeforeRelease = preparations
            releasePersistence.complete(Unit)
            advanceUntilIdle()

            assertEquals(1, preparationsBeforeRelease)
            assertEquals(1, store.all().size)
            assertEquals(PendingSendState.SENDING, store.all().single().state)
            verify(exactly = 1) { wsClient.request(WsMethods.FILE_ATTACH, any(), any()) }
            verify(exactly = 1) {
                wsClient.sendMessage(sessionId, "@file:overlap.txt\n\nQueued attachment", any(), true)
            }
            verify(exactly = 0) {
                wsClient.sendMessage(sessionId, "@file:overlap.txt\n\nQueued attachment", any(), false)
            }
        }

    @Test
    fun manualRetryRecommitsAttachmentOnlyAfterPrivateStaging() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val scope =
                listOf(
                    AuthManager.getBaseUrl(),
                    AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
                    AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
                ).joinToString("\u001f")
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var snapshotFile: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse("content://retry/note") } returns sourceUri
            every { Uri.fromFile(any()) } answers {
                snapshotFile = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://private-retry-copy"
            every { Uri.parse("file://private-retry-copy") } returns snapshotUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers { byteArrayOf(7, 8, 9).inputStream() }
            every { resolver.openInputStream(snapshotUri) } answers { snapshotFile.inputStream() }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            every { wsClient.request(WsMethods.FILE_ATTACH, any(), any()) } returns
                CompletableDeferred<Any?>(mapOf("ref_text" to "@file:note.txt"))
            store.put(
                PendingSend(
                    id = "legacy-retry",
                    scope = scope,
                    sessionId = sessionId,
                    text = "Retry attachment",
                    attachments = listOf(Attachment("content://retry/note", "note.txt", "text/plain", 3)),
                    mode = BusySendMode.QUEUE,
                    state = PendingSendState.REJECTED,
                ),
            )
            viewModel.refreshSettings()
            advanceUntilIdle()

            viewModel.sendQueuedNow("legacy-retry")
            viewModel.sendQueuedNow("legacy-retry")
            assertEquals(
                "content://retry/note",
                store
                    .all()
                    .single()
                    .attachments
                    .single()
                    .uri,
            )
            assertTrue(store.all().single().requiresAttachmentRecovery)
            advanceUntilIdle()

            assertEquals(
                "file://private-retry-copy",
                store
                    .all()
                    .single()
                    .attachments
                    .single()
                    .uri,
            )
            assertFalse(store.all().single().requiresAttachmentRecovery)
            verify(exactly = 1) {
                wsClient.sendMessage(sessionId, "@file:note.txt\n\nRetry attachment", any(), false)
            }
        }

    @Test
    fun acknowledgedAttachmentRetryTimeoutIsUnacknowledged() =
        runTest {
            val store = ChatSendStore()
            val (vm, session) = createViewModelWithSession(sendStore = store)
            val scope =
                listOf(
                    AuthManager.getBaseUrl(),
                    AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
                    AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
                ).joinToString("\u001f")
            val uri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            lateinit var snapshotFile: java.io.File
            mockkStatic(Uri::class)
            every { Uri.parse("content://retry/ack") } returns uri
            every { Uri.fromFile(any()) } answers {
                snapshotFile = firstArg()
                snapshotUri
            }
            every { snapshotUri.toString() } returns "file://private-ack-retry-copy"
            every { Uri.parse("file://private-ack-retry-copy") } returns snapshotUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(uri) } answers { "hello".byteInputStream() }
            every { resolver.openInputStream(snapshotUri) } answers { snapshotFile.inputStream() }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            val attachmentRequest = slot<Map<String, Any>>()
            every { wsClient.request(WsMethods.FILE_ATTACH, capture(attachmentRequest), any()) } returns
                CompletableDeferred<Any?>(mapOf("ref_text" to "@file:retry-ack.txt"))
            var submittedRequestId: String? = null
            every { wsClient.sendMessage(session, any(), any(), any()) } answers {
                "attachment-retry-submit".also { id ->
                    submittedRequestId = id
                    arg<((String) -> Unit)?>(2)?.invoke(id)
                }
            }
            store.put(
                PendingSend(
                    id = "attachment-ack",
                    scope = scope,
                    sessionId = session,
                    text = "again",
                    attachments = listOf(Attachment("content://retry/ack", "retry-ack.txt", "text/plain", 5)),
                    mode = BusySendMode.QUEUE,
                    state = PendingSendState.UNKNOWN,
                    userOrderingReleased = true,
                ),
            )
            vm.sendQueuedNow("attachment-ack")
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.request(WsMethods.FILE_ATTACH, any(), any()) }
            assertEquals(session, (attachmentRequest.captured["session_id"] as JsonPrimitive).content)
            verify(exactly = 1) {
                wsClient.sendMessage(session, "@file:retry-ack.txt\n\nagain", any(), false)
            }
            assertEquals("attachment-retry-submit", submittedRequestId)
            assertEquals(1, store.all().single().attempts)
            assertEquals(PendingSendState.SENDING, store.all().single().state)
            assertEquals(false, store.all().single().userOrderingReleased)
            vm.expireOutgoingRequest(requireNotNull(submittedRequestId))
            assertEquals(PendingSendState.UNKNOWN, store.all().single().state)
            assertEquals(false, store.all().single().userOrderingReleased)
        }

    @Test
    fun acknowledgedBusyTextRetryTimeoutIsUnacknowledged() =
        runTest {
            val store = ChatSendStore()
            val (vm, session) = createViewModelWithSession(sendStore = store)
            val scope =
                listOf(
                    AuthManager.getBaseUrl(),
                    AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
                    AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
                ).joinToString("\u001f")
            store.put(
                PendingSend(
                    id = "busy-ack",
                    scope = scope,
                    sessionId = session,
                    text = "busy retry",
                    mode = BusySendMode.QUEUE,
                    state = PendingSendState.UNKNOWN,
                    userOrderingReleased = true,
                ),
            )
            mockEventsFlow.emit(WsEvent.MessageStart(session))
            advanceUntilIdle()
            vm.sendQueuedNow("busy-ack")
            advanceUntilIdle()
            assertEquals(false, store.all().single().userOrderingReleased)
            val interruptId = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            vm.expireOutgoingRequest(interruptId)
            assertEquals(PendingSendState.UNKNOWN, store.all().single().state)
            assertEquals(false, store.all().single().userOrderingReleased)

            // The interrupt timeout above is not a prompt timeout. Retry the
            // uncertain receipt and complete the interrupt to reach prompt.submit.
            val attemptsAfterInterruptTimeout = store.all().single().attempts
            var submittedRequestId: String? = null
            every { wsClient.sendMessage(session, "busy retry", any(), true) } answers {
                "busy-retry-submit".also { id ->
                    submittedRequestId = id
                    arg<((String) -> Unit)?>(2)?.invoke(id)
                }
            }
            vm.sendQueuedNow("busy-ack")
            advanceUntilIdle()
            val retryInterruptId = sentRequestMethods.last { it.first == WsMethods.SESSION_INTERRUPT }.second
            assertTrue(retryInterruptId != interruptId)
            assertEquals(attemptsAfterInterruptTimeout + 1, store.all().single().attempts)
            assertEquals(false, store.all().single().userOrderingReleased)
            verify(exactly = 0) { wsClient.sendMessage(session, "busy retry", any(), any()) }

            mockEventsFlow.emit(WsEvent.RpcResult(retryInterruptId, mapOf("status" to "interrupted")))
            advanceUntilIdle()
            verify(exactly = 1) { wsClient.sendMessage(session, "busy retry", any(), true) }
            assertEquals("busy-retry-submit", submittedRequestId)
            assertEquals(PendingSendState.SENDING, store.all().single().state)
            vm.expireOutgoingRequest(requireNotNull(submittedRequestId))
            assertEquals(PendingSendState.UNKNOWN, store.all().single().state)
            assertEquals(false, store.all().single().userOrderingReleased)
        }

    @Test
    fun manualRetryPreparationOversizePreservesOriginalReceipt() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val scope =
                listOf(
                    AuthManager.getBaseUrl(),
                    AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
                    AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
                ).joinToString("\u001f")
            val sourceUri = mockk<Uri>()
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            mockkStatic(Uri::class)
            every { Uri.parse("content://retry/growing") } returns sourceUri
            every { Uri.fromFile(any()) } returns snapshotUri
            every { snapshotUri.toString() } returns "file://retry-growing-copy"
            every { Uri.parse("file://retry-growing-copy") } returns snapshotUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers { byteArrayOf(1).inputStream() }
            every { resolver.openInputStream(snapshotUri) } answers {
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
            }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            store.put(
                PendingSend(
                    id = "retry-growing",
                    scope = scope,
                    sessionId = sessionId,
                    text = "Keep recovery receipt",
                    attachments =
                        listOf(
                            Attachment("content://retry/growing", "growing.bin", "application/octet-stream", 1),
                        ),
                    mode = BusySendMode.QUEUE,
                    state = PendingSendState.REJECTED,
                ),
            )
            val original = store.all().single()
            viewModel.refreshSettings()
            advanceUntilIdle()
            viewModel.sendQueuedNow(original.id)
            advanceUntilIdle()

            assertEquals(listOf(original), store.all())
            assertTrue(
                viewModel.uiState.value.errorMessage
                    ?.en()
                    ?.contains("too large") == true,
            )
            verify(exactly = 0) { wsClient.request(WsMethods.FILE_ATTACH, any(), any()) }
            verify(exactly = 0) { wsClient.sendMessage(any(), "Keep recovery receipt", any(), any()) }
        }

    @Test
    fun manualRetryOwnerChangePreservesExistingPrivateSnapshot() =
        runTest {
            var baseUrl = "http://test.local/"
            every { AuthManager.getBaseUrl() } answers { baseUrl }
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val scope =
                listOf(
                    baseUrl,
                    AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
                    AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
                ).joinToString("\u001f")
            val snapshot = java.io.File(attachmentFilesDir, "chat-send/retry-existing/0")
            snapshot.parentFile.mkdirs()
            snapshot.writeBytes(byteArrayOf(1, 2, 3))
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            mockkStatic(Uri::class)
            every { Uri.parse("file://retry-existing") } returns snapshotUri
            every { Uri.fromFile(any()) } returns snapshotUri
            every { snapshotUri.toString() } returns "file://retry-existing"
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(snapshotUri) } answers {
                baseUrl = "http://other-profile.local/"
                snapshot.inputStream()
            }
            mockkConstructor(android.util.Base64OutputStream::class)
            every { anyConstructed<android.util.Base64OutputStream>().write(any<ByteArray>(), any(), any()) } returns
                Unit
            every { anyConstructed<android.util.Base64OutputStream>().close() } returns Unit
            val original =
                PendingSend(
                    id = "retry-existing",
                    scope = scope,
                    sessionId = sessionId,
                    text = "Keep existing snapshot",
                    attachments = listOf(Attachment("file://retry-existing", "note.txt", "text/plain", 3)),
                    mode = BusySendMode.QUEUE,
                    state = PendingSendState.UNKNOWN,
                )
            store.put(original)
            viewModel.sendQueuedNow(original.id)
            advanceUntilIdle()

            assertEquals(listOf(original), store.all())
            assertTrue("Rollback must retain the original receipt's private bytes", snapshot.exists())
            verify(exactly = 0) { wsClient.request(WsMethods.FILE_ATTACH, any(), any()) }
            verify(exactly = 0) { wsClient.sendMessage(any(), any(), any(), any()) }
        }

    @Test
    fun manualRetryUnreadablePreparationPreservesUnknownReceipt() =
        runTest {
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val scope =
                listOf(
                    AuthManager.getBaseUrl(),
                    AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
                    AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
                ).joinToString("\u001f")
            val snapshot = java.io.File(attachmentFilesDir, "chat-send/retry-unreadable/0")
            snapshot.parentFile.mkdirs()
            snapshot.writeBytes(byteArrayOf(1))
            val snapshotUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            mockkStatic(Uri::class)
            every { Uri.parse("file://retry-unreadable") } returns snapshotUri
            every { Uri.fromFile(any()) } returns snapshotUri
            every { snapshotUri.toString() } returns "file://retry-unreadable"
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(snapshotUri) } returns null
            val original =
                PendingSend(
                    id = "retry-unreadable",
                    scope = scope,
                    sessionId = sessionId,
                    text = "Keep unknown receipt",
                    attachments = listOf(Attachment("file://retry-unreadable", "note.txt", "text/plain", 1)),
                    mode = BusySendMode.QUEUE,
                    state = PendingSendState.UNKNOWN,
                )
            store.put(original)
            viewModel.sendQueuedNow(original.id)
            advanceUntilIdle()

            assertEquals(listOf(original), store.all())
            verify(exactly = 0) { wsClient.request(WsMethods.FILE_ATTACH, any(), any()) }
            verify(exactly = 0) { wsClient.sendMessage(any(), any(), any(), any()) }
        }

    @Test
    fun legacyContentUriReceiptIsQuarantinedUntilExplicitRecovery() =
        runTest {
            val store = ChatSendStore()
            val scope =
                listOf(
                    AuthManager.getBaseUrl(),
                    AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
                    AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
                ).joinToString("\u001f")
            store.put(
                PendingSend(
                    id = "legacy-auto-drain",
                    scope = scope,
                    sessionId = "session-123",
                    text = "Needs attachment recovery",
                    attachments = listOf(Attachment("content://legacy/lost", "lost.txt", "text/plain", 4)),
                    mode = BusySendMode.QUEUE,
                    state = PendingSendState.QUEUED,
                ),
            )
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)

            val receipt =
                viewModel.uiState.value.pendingSends
                    .single()
            assertEquals(PendingSendState.REJECTED, receipt.state)
            assertTrue(receipt.requiresAttachmentRecovery)
            assertEquals("Needs attachment recovery", receipt.text)
            assertEquals("lost.txt", receipt.attachments.single().name)

            mockEventsFlow.emit(WsEvent.MessageComplete("Done", sessionId))
            advanceUntilIdle()
            verify(exactly = 0) { wsClient.sendMessage(any(), "Needs attachment recovery", any(), any()) }
        }

    @Test
    fun manualAttachmentRetryKeepsOriginalReceiptAcrossSessionChange() =
        runTest {
            stubSession456Rests(success = true)
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val scope =
                listOf(
                    AuthManager.getBaseUrl(),
                    AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
                    AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
                ).joinToString("\u001f")
            val sourceUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            mockkStatic(Uri::class)
            every { Uri.parse("content://retry/session") } returns sourceUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers {
                viewModel.switchSession("session-456")
                byteArrayOf(1, 2, 3).inputStream()
            }
            store.put(
                PendingSend(
                    id = "retry-session",
                    scope = scope,
                    sessionId = sessionId,
                    text = "Keep old session receipt",
                    attachments = listOf(Attachment("content://retry/session", "session.txt", "text/plain", 3)),
                    mode = BusySendMode.QUEUE,
                    state = PendingSendState.UNKNOWN,
                ),
            )
            viewModel.refreshSettings()

            viewModel.sendQueuedNow("retry-session")
            advanceUntilIdle()

            val preserved = store.all().single { it.id == "retry-session" }
            assertEquals("content://retry/session", preserved.attachments.single().uri)
            assertEquals(PendingSendState.REJECTED, preserved.state)
            assertTrue(preserved.requiresAttachmentRecovery)
            verify(exactly = 0) { wsClient.sendMessage(any(), "Keep old session receipt", any(), any()) }
        }

    @Test
    fun manualAttachmentRetryKeepsOriginalReceiptAcrossProfileScopeChange() =
        runTest {
            var baseUrl = "http://test.local/"
            every { AuthManager.getBaseUrl() } answers { baseUrl }
            val store = ChatSendStore()
            val (viewModel, sessionId) = createViewModelWithSession(sendStore = store)
            val scope =
                listOf(
                    baseUrl,
                    AuthManager.getSelectedProfileId() ?: AuthManager.DEFAULT_PROFILE_ID,
                    AuthManager.activeProfileId.value ?: AuthManager.DEFAULT_PROFILE_ID,
                ).joinToString("\u001f")
            val sourceUri = mockk<Uri>()
            val resolver = mockk<ContentResolver>()
            mockkStatic(Uri::class)
            every { Uri.parse("content://retry/profile") } returns sourceUri
            every { app.contentResolver } returns resolver
            every { resolver.openInputStream(sourceUri) } answers {
                baseUrl = "http://other-profile.local/"
                byteArrayOf(1, 2, 3).inputStream()
            }
            store.put(
                PendingSend(
                    id = "retry-profile",
                    scope = scope,
                    sessionId = sessionId,
                    text = "Keep old profile receipt",
                    attachments = listOf(Attachment("content://retry/profile", "profile.txt", "text/plain", 3)),
                    mode = BusySendMode.QUEUE,
                    state = PendingSendState.UNKNOWN,
                ),
            )
            viewModel.refreshSettings()

            viewModel.sendQueuedNow("retry-profile")
            advanceUntilIdle()

            val preserved = store.all().single { it.id == "retry-profile" }
            assertEquals(scope, preserved.scope)
            assertEquals("content://retry/profile", preserved.attachments.single().uri)
            assertEquals(PendingSendState.REJECTED, preserved.state)
            assertTrue(preserved.requiresAttachmentRecovery)
            verify(exactly = 0) { wsClient.sendMessage(any(), "Keep old profile receipt", any(), any()) }
        }

    @Test
    fun timeoutReleasesQueuedPromptWithoutReplayingUncertainSend() =
        runTest {
            val store = ChatSendStore()
            val (vm, session) = createViewModelWithSession(sendStore = store)
            every { wsClient.sendMessage(session, "uncertain-first", any(), any()) } answers {
                arg<((String) -> Unit)?>(2)?.invoke("uncertain-submit")
                "uncertain-submit"
            }
            assertTrue(vm.sendMessage("uncertain-first"))
            advanceUntilIdle()
            assertTrue(vm.sendMessage("queued-second"))
            advanceUntilIdle()
            assertEquals(PendingSendState.QUEUED, store.all().single { it.text == "queued-second" }.state)
            vm.expireOutgoingRequest("uncertain-submit")
            advanceUntilIdle()

            assertEquals(PendingSendState.UNKNOWN, store.all().single { it.text == "uncertain-first" }.state)
            verify(exactly = 1) { wsClient.sendMessage(session, "queued-second", any(), true) }
            verify(exactly = 1) { wsClient.sendMessage(session, "uncertain-first", any(), any()) }
        }

    @Test
    fun discardUnknownPreservesConversationAndReceiptIncludingAcknowledgedState() =
        runTest {
            val store = ChatSendStore()
            val (vm, session) = createViewModelWithSession(sendStore = store)
            assertTrue(vm.sendMessage("dismiss-first"))
            advanceUntilIdle()
            val receipt = store.all().single()
            vm.discardPendingSend(receipt.id)
            assertEquals(PendingSendState.SENDING, store.all().single().state)
            store.update(receipt.id) { it.copy(state = PendingSendState.UNKNOWN) }
            for (acknowledged in listOf(false, true)) {
                store.update(receipt.id) { it.copy(userOrderingReleased = acknowledged) }
                val before = vm.uiState.value.messages
                vm.discardPendingSend(receipt.id)
                advanceUntilIdle()
                assertEquals(PendingSendState.UNKNOWN, store.all().single().state)
                assertEquals(acknowledged, store.all().single().userOrderingReleased)
                assertEquals(before, vm.uiState.value.messages)
                assertTrue(fakeRepo.dao.getMessagesForSession(session).any { it.id == receipt.id })
            }
            verify(exactly = 1) { wsClient.sendMessage(session, "dismiss-first", any(), any()) }
        }

    @Test
    fun acknowledgeUnknownPersistsOnlyMetadataWithoutSendingOrDrainingQueuedRows() =
        runTest {
            val store = ChatSendStore()
            val (vm, session) = createViewModelWithSession(sendStore = store)
            assertTrue(vm.sendMessage("ack-first"))
            advanceUntilIdle()
            val receipt = store.all().single().copy(state = PendingSendState.UNKNOWN)
            store.put(receipt)
            val queued =
                receipt.copy(
                    id = "queued-after-ack",
                    text = "queued-after-ack",
                    state = PendingSendState.QUEUED,
                )
            store.put(queued)
            val before = vm.uiState.value.messages

            vm.acknowledgePendingSend(receipt.id)
            advanceUntilIdle()

            assertEquals(receipt.copy(userOrderingReleased = true), store.all().first { it.id == receipt.id })
            assertEquals(queued, store.all().first { it.id == queued.id })
            assertEquals(before, vm.uiState.value.messages)
            assertNull(vm.uiState.value.errorMessage)
            verify(exactly = 1) { wsClient.sendMessage(session, "ack-first", any(), any()) }
            verify(exactly = 0) { wsClient.sendMessage(session, "queued-after-ack", any(), any()) }
        }

    @Test
    fun acknowledgeUnknownCommitFailureRetainsReceiptAndShowsErrorWithoutSending() =
        runTest {
            var saved: String? = null
            var staged: String? = null
            var writable = true
            val prefs = mockk<SharedPreferences>()
            val editor = mockk<SharedPreferences.Editor>()
            every { prefs.getString("rows", null) } answers { saved }
            every { prefs.edit() } returns editor
            every { editor.putString("rows", any()) } answers {
                staged = secondArg()
                editor
            }
            every { editor.commit() } answers {
                if (writable) saved = staged
                writable
            }
            val store = ChatSendStore(prefs)
            val (vm, session) = createViewModelWithSession(sendStore = store)
            assertTrue(vm.sendMessage("ack-failure"))
            advanceUntilIdle()
            val receipt = store.all().single().copy(state = PendingSendState.UNKNOWN)
            store.put(receipt)
            val persistedBefore = saved
            writable = false

            assertNull(runCatching { vm.acknowledgePendingSend(receipt.id) }.exceptionOrNull())
            advanceUntilIdle()
            assertEquals(listOf(receipt), store.all())
            assertEquals(persistedBefore, saved)
            assertEquals(
                UiText.res(io.wutz.apollo.R.string.chat_pending_acknowledge_failed),
                vm.uiState.value.errorMessage,
            )
            verify(exactly = 1) { wsClient.sendMessage(session, "ack-failure", any(), any()) }
        }

    @Test
    fun removeAcknowledgedPendingSendPreservesConversationAndAttachmentSnapshots() =
        runTest {
            val store = ChatSendStore()
            val (vm, session) = createViewModelWithSession(sendStore = store)
            assertTrue(vm.sendMessage("preserved"))
            advanceUntilIdle()
            val original = store.all().single()
            val file = java.io.File(attachmentFilesDir, "preserved.txt").apply { writeText("keep") }
            val attachment = Attachment(file.toURI().toString(), "preserved.txt", "text/plain", 4)
            val receipt =
                original.copy(
                    state = PendingSendState.UNKNOWN,
                    userOrderingReleased = true,
                    attachments = listOf(attachment),
                )
            store.put(receipt)
            val history = ChatMessage(receipt.id, MessageRole.USER, receipt.text, attachments = listOf(attachment))
            fakeRepo.persistMessage(history, session)
            val stateField = ChatViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val state = stateField.get(vm) as MutableStateFlow<ChatUiState>
            state.value =
                state.value.copy(
                    messages = state.value.messages.map { if (it.id == history.id) history else it },
                    pendingAttachments = listOf(attachment),
                )
            advanceUntilIdle()
            val messagesBefore = vm.uiState.value.messages
            assertEquals(1, messagesBefore.count { it.id == history.id })
            assertEquals(listOf(attachment), messagesBefore.single { it.id == history.id }.attachments)

            vm.removeAcknowledgedPendingSend(receipt)
            advanceUntilIdle()

            assertTrue(store.all().isEmpty())
            assertEquals(messagesBefore, vm.uiState.value.messages)
            assertTrue(fakeRepo.dao.getMessagesForSession(session).any { it.id == history.id })
            assertEquals(listOf(attachment), vm.uiState.value.pendingAttachments)
            assertTrue(file.exists())
            verify(exactly = 1) { wsClient.sendMessage(session, "preserved", any(), any()) }
        }

    @Test
    fun removeAcknowledgedPendingSendFailureKeepsReceiptAndReportsError() =
        runTest {
            var saved: String? = null
            var writable = true
            var staged: String? = null
            val prefs = mockk<SharedPreferences>()
            val editor = mockk<SharedPreferences.Editor>()
            every { prefs.getString("rows", null) } answers { saved }
            every { prefs.edit() } returns editor
            every { editor.putString("rows", any()) } answers {
                staged = secondArg()
                editor
            }
            every { editor.commit() } answers {
                if (writable) saved = staged
                writable
            }
            val store = ChatSendStore(prefs)
            val (vm, session) = createViewModelWithSession(sendStore = store)
            assertTrue(vm.sendMessage("disk-failure"))
            advanceUntilIdle()
            val receipt = store.all().single().copy(state = PendingSendState.UNKNOWN, userOrderingReleased = true)
            store.put(receipt)
            val persistedBefore = saved
            writable = false

            assertNull(runCatching { vm.removeAcknowledgedPendingSend(receipt) }.exceptionOrNull())
            advanceUntilIdle()
            assertEquals(listOf(receipt), store.all())
            assertEquals(persistedBefore, saved)
            assertEquals(
                UiText.res(io.wutz.apollo.R.string.chat_pending_remove_failed),
                vm.uiState.value.errorMessage,
            )
            verify(exactly = 1) { wsClient.sendMessage(session, "disk-failure", any(), any()) }
        }

    @Test
    fun removeAcknowledgedPendingSendRejectsOtherScopeSessionAndStates() =
        runTest {
            val store = ChatSendStore()
            val (vm, _) = createViewModelWithSession(sendStore = store)
            assertTrue(vm.sendMessage("scope-check"))
            advanceUntilIdle()
            val released = store.all().single().copy(state = PendingSendState.UNKNOWN, userOrderingReleased = true)
            store.put(released)
            every { AuthManager.getBaseUrl() } returns "http://other-account.test/"
            vm.removeAcknowledgedPendingSend(released)
            assertEquals(listOf(released), store.all())
            every { AuthManager.getBaseUrl() } returns "http://test.local/"
            for (row in listOf(
                released.copy(sessionId = "other-session"),
                released.copy(state = PendingSendState.ACCEPTED),
                released.copy(userOrderingReleased = false),
            )) {
                store.put(row)
                vm.removeAcknowledgedPendingSend(row)
                assertEquals(listOf(row), store.all())
            }
            store.put(released.copy(attempts = released.attempts + 1))
            vm.removeAcknowledgedPendingSend(released)
            assertEquals(released.attempts + 1, store.all().single().attempts)
        }
}
