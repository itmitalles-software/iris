package io.wutz.apollo.ui.chat.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.util.Log
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.wutz.apollo.data.local.AuthManager
import io.wutz.apollo.data.model.VoiceCapabilities
import io.wutz.apollo.data.model.VoiceConfigResponse
import io.wutz.apollo.data.model.VoiceDirectionConfig
import io.wutz.apollo.data.remote.ApiClient
import io.wutz.apollo.data.remote.HermesApiService
import io.wutz.apollo.data.remote.NetworkError
import io.wutz.apollo.data.remote.NetworkResult
import io.wutz.apollo.data.repository.VoiceNoteRepository
import io.wutz.apollo.data.voice.TranscribeStreamSession
import io.wutz.apollo.testutil.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class AndroidVoiceEngineTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var context: Context
    private lateinit var audioManager: AudioManager
    private lateinit var listener: VoiceEngineListener
    private lateinit var voiceNotes: VoiceNoteRepository
    private lateinit var api: HermesApiService
    private lateinit var engine: AndroidVoiceEngine
    private val focusListenerSlot = slot<AudioManager.OnAudioFocusChangeListener>()
    private val focusRequestMock = mockk<AudioFocusRequest>(relaxed = true)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0

        api = mockk(relaxed = true)
        mockkObject(ApiClient)
        every { ApiClient.hermesApi } returns api
        mockkObject(AuthManager)
        every { AuthManager.activeProfileId } returns kotlinx.coroutines.flow.MutableStateFlow(null)

        audioManager = mockk(relaxed = true)
        every { audioManager.requestAudioFocus(any()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        every { audioManager.abandonAudioFocusRequest(any()) } returns AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        context = mockk(relaxed = true)
        every { context.applicationContext } returns context
        every { context.getSystemService(AudioManager::class.java) } returns audioManager

        mockkConstructor(AudioAttributes.Builder::class)
        every { anyConstructed<AudioAttributes.Builder>().setUsage(any()) } answers {
            self as AudioAttributes.Builder
        }
        every { anyConstructed<AudioAttributes.Builder>().setContentType(any()) } answers {
            self as AudioAttributes.Builder
        }
        every { anyConstructed<AudioAttributes.Builder>().build() } returns mockk(relaxed = true)

        mockkConstructor(AudioFocusRequest.Builder::class)
        every { anyConstructed<AudioFocusRequest.Builder>().setAudioAttributes(any()) } answers {
            self as AudioFocusRequest.Builder
        }
        every {
            anyConstructed<AudioFocusRequest.Builder>().setOnAudioFocusChangeListener(capture(focusListenerSlot))
        } answers {
            self as AudioFocusRequest.Builder
        }
        every { anyConstructed<AudioFocusRequest.Builder>().build() } returns focusRequestMock

        mockkConstructor(MicCapture::class)
        every { anyConstructed<MicCapture>().sampleRate } returns 16_000
        every { anyConstructed<MicCapture>().start() } returns true
        every { anyConstructed<MicCapture>().stopAsync(any()) } returns Unit

        mockkConstructor(TranscribeStreamSession::class)
        every { anyConstructed<TranscribeStreamSession>().open() } returns Unit
        every { anyConstructed<TranscribeStreamSession>().push(any()) } returns Unit
        every { anyConstructed<TranscribeStreamSession>().cancel() } returns Unit
        every { anyConstructed<TranscribeStreamSession>().hasFailed } returns false
        every { anyConstructed<TranscribeStreamSession>().wasRejected } returns false
        coEvery { anyConstructed<TranscribeStreamSession>().finish(any()) } returns null

        mockkConstructor(ReplySpeech::class)
        every { anyConstructed<ReplySpeech>().open() } returns Unit
        every { anyConstructed<ReplySpeech>().append(any()) } returns Unit
        every { anyConstructed<ReplySpeech>().finish() } returns Unit
        every { anyConstructed<ReplySpeech>().cancel() } returns Unit
        every { anyConstructed<ReplySpeech>().isAudible() } returns false

        listener = mockk(relaxed = true)
        voiceNotes = mockk(relaxed = true)
        engine = AndroidVoiceEngine(context, listener, voiceNotes)
    }

    @After
    fun tearDown() {
        runCatching { engine.release() }
        unmockkAll()
    }

    private fun feedSpeechFrames() {
        val onFrame =
            AndroidVoiceEngine::class.java
                .getDeclaredMethod("onFrame", ShortArray::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }
        val quiet = ShortArray(320) { 0 }
        val loud = ShortArray(320) { 12_000 }
        repeat(12) { onFrame.invoke(engine, quiet, quiet.size) }
        repeat(16) { onFrame.invoke(engine, loud, loud.size) }
    }

    @Test
    fun `resolveCapabilities parses success and returns UNKNOWN on error or exception`() =
        runTest {
            coEvery { api.getVoiceConfig() } returns
                Response.success(
                    VoiceConfigResponse(
                        ok = true,
                        stt = VoiceDirectionConfig(mode = "relay", streaming = false),
                    ),
                )
            assertEquals(
                VoiceCapabilities(sttAvailable = true, liveTranscription = false),
                engine.resolveCapabilities(),
            )

            coEvery { api.getVoiceConfig() } returns Response.error(500, "err".toResponseBody())
            assertEquals(VoiceCapabilities.UNKNOWN, engine.resolveCapabilities())

            coEvery { api.getVoiceConfig() } throws IOException("offline")
            assertEquals(VoiceCapabilities.UNKNOWN, engine.resolveCapabilities())
        }

    @Test
    fun `acquire returns false on mic failure and after release, and release is idempotent`() {
        every { anyConstructed<MicCapture>().start() } returns false
        assertFalse(engine.acquire(liveTranscription = false))
        verify(exactly = 0) { audioManager.requestAudioFocus(any()) }

        every { anyConstructed<MicCapture>().start() } returns true
        assertTrue(engine.acquire(liveTranscription = true))
        verify(exactly = 1) { audioManager.requestAudioFocus(focusRequestMock) }

        engine.openSpeech()
        engine.release()
        engine.release()
        verify(exactly = 1) { audioManager.abandonAudioFocusRequest(focusRequestMock) }
        verify(atLeast = 1) { anyConstructed<ReplySpeech>().cancel() }
        verify(exactly = 1) { anyConstructed<MicCapture>().stopAsync(any()) }

        assertFalse(engine.acquire(liveTranscription = false))
    }

    @Test
    fun `audio focus loss notifies listener only for loss events while active`() {
        assertTrue(engine.acquire(liveTranscription = false))
        val focusListener = focusListenerSlot.captured

        focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        verify(exactly = 0) { listener.onAudioFocusLost() }

        focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        verify(exactly = 2) { listener.onAudioFocusLost() }

        engine.release()
        focusListener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        verify(exactly = 2) { listener.onAudioFocusLost() }
    }

    @Test
    fun `endUtterance reports empty transcript without uploading when no PCM was captured`() =
        runTest {
            assertTrue(engine.acquire(liveTranscription = false))

            engine.endUtterance()
            advanceUntilIdle()

            verify(exactly = 1) { listener.onTranscribed("") }
            coVerify(exactly = 0) { voiceNotes.transcribe(any(), any()) }
        }

    @Test
    fun `endUtterance uses live STT result before falling back to upload`() =
        runTest {
            coEvery { anyConstructed<TranscribeStreamSession>().finish(any()) } returns "hello live"
            assertTrue(engine.acquire(liveTranscription = true))
            engine.listen(alreadySpeaking = false)
            feedSpeechFrames()

            engine.endUtterance()
            advanceUntilIdle()

            verify(exactly = 1) { listener.onTranscribed("hello live") }
            coVerify(exactly = 0) { voiceNotes.transcribe(any(), any()) }
        }

    @Test
    fun `endUtterance falls back to wav upload on live rejection and surfaces failures`() =
        runTest {
            every { anyConstructed<TranscribeStreamSession>().wasRejected } returns true
            coEvery { anyConstructed<TranscribeStreamSession>().finish(any()) } returns null

            val transcribedLatch = CountDownLatch(1)
            every { listener.onTranscribed("hello wav") } answers { transcribedLatch.countDown() }
            coEvery { voiceNotes.transcribe(any(), "audio/wav") } returns NetworkResult.Success("hello wav")

            assertTrue(engine.acquire(liveTranscription = true))
            engine.listen(alreadySpeaking = false)
            feedSpeechFrames()
            engine.endUtterance()
            awaitLatchWhileDrainingMain(transcribedLatch) { advanceUntilIdle() }
            verify(exactly = 1) { listener.onTranscribed("hello wav") }

            val failedLatch = CountDownLatch(1)
            every { listener.onTranscriptionFailed(any()) } answers { failedLatch.countDown() }
            coEvery { voiceNotes.transcribe(any(), "audio/wav") } returns
                NetworkResult.Failure(NetworkError.Unknown("upload failed", cause = IOException("upload failed")))

            engine.listen(alreadySpeaking = false)
            feedSpeechFrames()
            engine.endUtterance()
            awaitLatchWhileDrainingMain(failedLatch) { advanceUntilIdle() }
            verify(exactly = 1) { listener.onTranscriptionFailed(any()) }
        }

    private fun awaitLatchWhileDrainingMain(
        latch: CountDownLatch,
        drainMain: () -> Unit,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (latch.count > 0 && System.nanoTime() < deadline) {
            drainMain()
            if (latch.count > 0) latch.await(10, TimeUnit.MILLISECONDS)
        }
        assertTrue("timed out waiting for main-dispatcher callback after IO hop", latch.count == 0L)
    }

    @Test
    fun `speech methods delegate cleanly and are safe without an open speech`() {
        engine.appendSpeech("ignored")
        engine.finishSpeech()
        engine.cancelSpeech()

        engine.openSpeech()
        engine.appendSpeech("hi")
        engine.finishSpeech()
        engine.cancelSpeech()

        verify(exactly = 1) { anyConstructed<ReplySpeech>().open() }
        verify(exactly = 1) { anyConstructed<ReplySpeech>().append("hi") }
        verify(exactly = 1) { anyConstructed<ReplySpeech>().finish() }
        verify(exactly = 1) { anyConstructed<ReplySpeech>().cancel() }
    }
}
