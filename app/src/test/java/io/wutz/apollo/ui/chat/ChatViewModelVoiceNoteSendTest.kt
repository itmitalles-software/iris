package io.wutz.apollo.ui.chat

import io.mockk.*
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.local.DataScope
import io.wutz.apollo.data.local.VoiceNoteStore
import io.wutz.apollo.data.model.AudioTranscriptionResponse
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.ws.ConnectionStatus
import io.wutz.apollo.data.ws.ModelCatalogStore
import io.wutz.apollo.notification.TurnCorrelationTracker
import io.wutz.apollo.util.UiText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.util.concurrent.Executor

/** ChatViewModel behaviour: voice-note transcription, retention, retry/discard and scope-switch guards. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatViewModelVoiceNoteSendTest : ChatViewModelTestBase() {
    @Test
    fun sendVoiceNote_transcribesViaServerAndSubmitsTranscript() =
        runTest {
            TurnCorrelationTracker.resetForTest()
            stubActiveProfile()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            every { ApiClient.transcriptionService(any()) } returns api
            coEvery { api.transcribeAudio(any()) } returns
                Response.success(
                    AudioTranscriptionResponse(ok = true, transcript = "hello from voice"),
                )
            val (viewModel, _) = createViewModelWithSession()

            val submittedTexts = mutableListOf<String>()
            every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
                reqCount++
                val id = "req-msg-$reqCount"
                submittedTexts += arg<String>(1)
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            val voiceFile =
                java.io.File(attachmentCacheDir, "voice_note.m4a").apply {
                    writeBytes(byteArrayOf(1, 2, 3))
                }
            viewModel.sendVoiceNote(voiceFile)
            advanceUntilIdle()

            assertEquals("hello from voice", submittedTexts.lastOrNull())
            assertFalse(voiceFile.exists())
            assertNull(viewModel.uiState.value.errorMessage)
            assertFalse(viewModel.uiState.value.isTranscribingVoiceNote)
        }

    @Test
    fun sendVoiceNote_reportsTranscriptionFailureAndKeepsTheClipForARetry() =
        runTest {
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            every { ApiClient.transcriptionService(any()) } returns api
            coEvery { api.transcribeAudio(any()) } returns
                Response.error(500, "transcribe failed".toResponseBody("text/plain".toMediaType()))
            val (viewModel, _) = createViewModelWithSession()

            val voiceFile =
                java.io.File(attachmentCacheDir, "voice_fail.m4a").apply {
                    writeBytes(byteArrayOf(9))
                }
            viewModel.sendVoiceNote(voiceFile)
            advanceUntilIdle()

            assertTrue(
                viewModel.uiState.value.errorMessage
                    ?.en()
                    ?.contains("Voice note transcription failed") == true,
            )
            assertFalse(viewModel.uiState.value.isTranscribingVoiceNote)
            assertEquals(1, viewModel.uiState.value.keptVoiceNotes)

            coEvery { api.transcribeAudio(any()) } returns
                Response.success(AudioTranscriptionResponse(ok = true, transcript = "said once"))
            viewModel.retryVoiceNote()
            advanceUntilIdle()

            // Back in the input field, not sent: the clip may belong to another chat.
            assertEquals("said once", viewModel.uiState.value.composerTextToRestore)
            verify(exactly = 0) { wsClient.sendMessage(any(), any(), any(), any()) }
            assertEquals(0, viewModel.uiState.value.keptVoiceNotes)
            assertEquals(emptyList<java.io.File>(), VoiceNoteStore(attachmentFilesDir).list(null))
        }

    @Test
    fun keptVoiceNotesAreReadableWhileTheViewModelIsStillBeingCreated() =
        runTest {
            val clip = java.io.File(attachmentCacheDir, "voice_early.m4a").apply { writeBytes(byteArrayOf(5)) }
            VoiceNoteStore(attachmentFilesDir).keep(clip, null)

            // Runs the IO work of the init block at once, as a fast background thread can do on a phone.
            val viewModel = createViewModel(ioDispatcher = Executor { it.run() }.asCoroutineDispatcher())
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.keptVoiceNotes)
        }

    @Test
    fun keptVoiceNotesSurviveANewViewModelAndCanBeDiscarded() =
        runTest {
            val clip = java.io.File(attachmentCacheDir, "voice_old.m4a").apply { writeBytes(byteArrayOf(4)) }
            VoiceNoteStore(attachmentFilesDir).keep(clip, null)
            val viewModel = createViewModel()
            advanceUntilIdle()
            assertEquals(1, viewModel.uiState.value.keptVoiceNotes)

            viewModel.discardVoiceNotes()
            advanceUntilIdle()

            assertEquals(0, viewModel.uiState.value.keptVoiceNotes)
        }

    @Test
    fun sendVoiceNote_emptyTranscriptShowsNoSpeechAndDoesNotSubmit() =
        runTest {
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            every { ApiClient.transcriptionService(any()) } returns api
            coEvery { api.transcribeAudio(any()) } returns
                Response.success(AudioTranscriptionResponse(ok = true, transcript = "   "))
            val (viewModel, _) = createViewModelWithSession()

            val voiceFile =
                java.io.File(attachmentCacheDir, "voice_silent.m4a").apply {
                    writeBytes(byteArrayOf(0))
                }
            viewModel.sendVoiceNote(voiceFile)
            advanceUntilIdle()

            assertEquals(
                UiText.res(io.wutz.apollo.R.string.chat_msg_voice_note_empty),
                viewModel.uiState.value.errorMessage,
            )
            verify(exactly = 0) { wsClient.sendMessage(any(), any(), any(), any()) }
        }

    @Test
    fun sendVoiceNote_whileDisconnectedKeepsTheClipWithoutUploading() =
        runTest {
            val viewModel = createViewModel()
            advanceUntilIdle()

            val voiceFile =
                java.io.File(attachmentCacheDir, "voice_offline.m4a").apply {
                    writeBytes(byteArrayOf(1))
                }
            viewModel.sendVoiceNote(voiceFile)
            advanceUntilIdle()

            assertEquals(1, viewModel.uiState.value.keptVoiceNotes)
            assertEquals(
                UiText.res(io.wutz.apollo.R.string.chat_msg_voice_note_offline),
                viewModel.uiState.value.errorMessage,
            )
        }

    @Test
    fun sendVoiceNote_whenSessionChangesMidTranscription_keepsTheTranscriptInTheComposer() =
        runTest {
            stubActiveProfile()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            every { ApiClient.transcriptionService(any()) } returns api
            val transcription = CompletableDeferred<Response<AudioTranscriptionResponse>>()
            coEvery { api.transcribeAudio(any()) } coAnswers { transcription.await() }
            val (viewModel, _) = createViewModelWithSession()

            val voiceFile =
                java.io.File(attachmentCacheDir, "voice_session_race.m4a").apply {
                    writeBytes(byteArrayOf(7))
                }
            viewModel.sendVoiceNote(voiceFile)
            advanceUntilIdle()

            // The user moves to a new session while STT is still running.
            viewModel.createNewSession()
            advanceUntilIdle()

            transcription.complete(
                Response.success(AudioTranscriptionResponse(ok = true, transcript = "late transcript")),
            )
            advanceUntilIdle()

            // The recording belonged to the old session: the transcript must
            // survive in the composer instead of landing in a session it was
            // never recorded for, or vanishing (review, PR #1250).
            assertEquals("late transcript", viewModel.uiState.value.composerTextToRestore)
            assertEquals(
                UiText.res(io.wutz.apollo.R.string.chat_msg_voice_note_unsent),
                viewModel.uiState.value.errorMessage,
            )
            verify(exactly = 0) { wsClient.sendMessage(any(), any(), any(), any()) }
            assertFalse(viewModel.uiState.value.isTranscribingVoiceNote)
            assertFalse(voiceFile.exists())
        }

    @Test
    fun sendVoiceNote_whenTheSendIsRejected_keepsTheTranscriptInTheComposer() =
        runTest {
            stubActiveProfile()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            every { ApiClient.transcriptionService(any()) } returns api
            coEvery { api.transcribeAudio(any()) } returns
                Response.success(AudioTranscriptionResponse(ok = true, transcript = "keep me"))
            val (viewModel, _) = createViewModelWithSession()

            val voiceFile =
                java.io.File(attachmentCacheDir, "voice_send_race.m4a").apply {
                    writeBytes(byteArrayOf(8))
                }
            viewModel.sendVoiceNote(voiceFile)
            // The connection drops while the transcript is being produced.
            mockConnectionStatus.value = ConnectionStatus.DISCONNECTED
            advanceUntilIdle()

            assertEquals("keep me", viewModel.uiState.value.composerTextToRestore)
            assertEquals(
                UiText.res(io.wutz.apollo.R.string.chat_msg_voice_note_unsent),
                viewModel.uiState.value.errorMessage,
            )
            verify(exactly = 0) { wsClient.sendMessage(any(), any(), any(), any()) }
        }

    @Test
    fun sendVoiceNote_whileATranscriptionIsInFlight_keepsTheSecondClip() =
        runTest {
            stubActiveProfile()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            every { ApiClient.transcriptionService(any()) } returns api
            val transcription = CompletableDeferred<Response<AudioTranscriptionResponse>>()
            coEvery { api.transcribeAudio(any()) } coAnswers { transcription.await() }
            val (viewModel, _) = createViewModelWithSession()

            val submittedTexts = mutableListOf<String>()
            every { wsClient.sendMessage(any(), any(), any(), any()) } answers {
                reqCount++
                val id = "req-msg-$reqCount"
                submittedTexts += arg<String>(1)
                arg<((String) -> Unit)?>(2)?.invoke(id)
                id
            }

            val firstFile =
                java.io.File(attachmentCacheDir, "voice_first.m4a").apply { writeBytes(byteArrayOf(1)) }
            val secondFile =
                java.io.File(attachmentCacheDir, "voice_second.m4a").apply { writeBytes(byteArrayOf(2)) }
            viewModel.sendVoiceNote(firstFile)
            advanceUntilIdle()

            viewModel.sendVoiceNote(secondFile)
            advanceUntilIdle()

            // Single-flight: the second clip waits without a second upload.
            assertEquals(1, viewModel.uiState.value.keptVoiceNotes)
            coVerify(exactly = 1) { api.transcribeAudio(any()) }

            transcription.complete(
                Response.success(AudioTranscriptionResponse(ok = true, transcript = "only once")),
            )
            advanceUntilIdle()

            assertEquals(listOf("only once"), submittedTexts)
            assertFalse(viewModel.uiState.value.isTranscribingVoiceNote)
        }

    @Test
    fun sendVoiceNote_whenDataScopeChangesDuringTranscription_doesNotSendIntoNewScope() =
        runTest {
            stubActiveProfile()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            every { ApiClient.transcriptionService(any()) } returns api
            val transcription = CompletableDeferred<Response<AudioTranscriptionResponse>>()
            coEvery { api.transcribeAudio(any()) } coAnswers { transcription.await() }

            every { AuthManager.currentDataScope() } returns
                DataScope(
                    connectionProfileId = "alpha",
                    baseUrl = "http://alpha.test/",
                    activeProfileId = AuthManager.DEFAULT_PROFILE_ID,
                )

            val viewModel = createViewModel()
            advanceUntilIdle()

            mockConnectionStatus.value = ConnectionStatus.CONNECTED
            // A pending SESSION_CREATE is all this test needs; skipping the
            // gateway preload keeps the shared ModelCatalogStore out of it.
            viewModel.createNewSession()
            advanceUntilIdle()

            // SESSION_CREATE is still pending, so the storage session ID is
            // null — exactly the window where the session-ID snapshot alone
            // cannot detect a scope move.
            assertNull(viewModel.uiState.value.currentSessionId)

            val voiceFile =
                java.io.File(attachmentCacheDir, "voice_scope_switch.m4a").apply {
                    writeBytes(byteArrayOf(1, 2, 3))
                }
            viewModel.sendVoiceNote(voiceFile)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isTranscribingVoiceNote)

            // The user switches to another server/profile while STT runs; the
            // replacement session create is pending as well, so both session
            // IDs can stay null/null and only the data scope moves.
            every { AuthManager.currentDataScope() } returns
                DataScope(
                    connectionProfileId = "beta",
                    baseUrl = "http://beta.test/",
                    activeProfileId = AuthManager.DEFAULT_PROFILE_ID,
                )
            advanceUntilIdle()

            transcription.complete(
                Response.success(
                    AudioTranscriptionResponse(ok = true, transcript = "do not send this to the new server"),
                ),
            )
            advanceUntilIdle()

            // The transcript must not become the initial prompt of the new
            // scope; it stays in the composer instead (review, PR #1250).
            verify(exactly = 0) {
                wsClient.sendMessage(any(), "do not send this to the new server", any(), any())
            }
            assertEquals(
                "do not send this to the new server",
                viewModel.uiState.value.composerTextToRestore,
            )
            assertEquals(
                UiText.res(io.wutz.apollo.R.string.chat_msg_voice_note_unsent),
                viewModel.uiState.value.errorMessage,
            )
            assertFalse(viewModel.uiState.value.isTranscribingVoiceNote)
            assertFalse(voiceFile.exists())
        }

    @Test
    fun sendVoiceNote_whenServerProfileChangesDuringTranscription_doesNotSendIntoNewScope() =
        runTest {
            stubActiveProfile()
            val api = mockk<io.wutz.apollo.data.remote.HermesApiService>(relaxed = true)
            every { ApiClient.hermesApi } returns api
            every { ApiClient.transcriptionService(any()) } returns api
            val transcription = CompletableDeferred<Response<AudioTranscriptionResponse>>()
            coEvery { api.transcribeAudio(any()) } coAnswers { transcription.await() }

            every { AuthManager.currentDataScope() } returns
                DataScope(
                    connectionProfileId = "alpha",
                    baseUrl = "http://alpha.test/",
                    activeProfileId = "default",
                )

            val viewModel = createViewModel()
            advanceUntilIdle()

            mockConnectionStatus.value = ConnectionStatus.CONNECTED
            // A pending SESSION_CREATE is all this test needs; skipping the
            // gateway preload keeps the shared ModelCatalogStore out of it.
            viewModel.createNewSession()
            advanceUntilIdle()

            val voiceFile =
                java.io.File(attachmentCacheDir, "voice_profile_switch.m4a").apply {
                    writeBytes(byteArrayOf(4, 5, 6))
                }
            viewModel.sendVoiceNote(voiceFile)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isTranscribingVoiceNote)

            // Same server, different server-side Hermes profile: the session
            // IDs cannot see this change either, so the scope must.
            every { AuthManager.currentDataScope() } returns
                DataScope(
                    connectionProfileId = "alpha",
                    baseUrl = "http://alpha.test/",
                    activeProfileId = "work",
                )
            advanceUntilIdle()

            transcription.complete(
                Response.success(
                    AudioTranscriptionResponse(ok = true, transcript = "profile-scoped transcript"),
                ),
            )
            advanceUntilIdle()

            verify(exactly = 0) {
                wsClient.sendMessage(any(), "profile-scoped transcript", any(), any())
            }
            assertEquals(
                "profile-scoped transcript",
                viewModel.uiState.value.composerTextToRestore,
            )
            assertEquals(
                UiText.res(io.wutz.apollo.R.string.chat_msg_voice_note_unsent),
                viewModel.uiState.value.errorMessage,
            )
            assertFalse(viewModel.uiState.value.isTranscribingVoiceNote)
            assertFalse(voiceFile.exists())
        }
}
