package io.wutz.apollo.ui.chat.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class AndroidVoiceAudioTest {
    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any<String>(), any<String>()) } returns 0
        every { Log.w(any<String>(), any<String>(), any()) } returns 0

        mockkStatic(ContextCompat::class)
        mockkStatic(AudioRecord::class)
        mockkStatic(AudioTrack::class)
        mockkStatic(AcousticEchoCanceler::class)
        mockkStatic(NoiseSuppressor::class)
        mockkStatic(SystemClock::class)

        every { AcousticEchoCanceler.isAvailable() } returns false
        every { NoiseSuppressor.isAvailable() } returns false
        every { SystemClock.elapsedRealtime() } returns 1_000L
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun stubAudioTrackBuilders(track: AudioTrack) {
        every { AudioTrack.getMinBufferSize(any(), any(), any()) } returns 1024

        mockkConstructor(AudioAttributes.Builder::class)
        every { anyConstructed<AudioAttributes.Builder>().setUsage(any()) } answers {
            self as AudioAttributes.Builder
        }
        every { anyConstructed<AudioAttributes.Builder>().setContentType(any()) } answers {
            self as AudioAttributes.Builder
        }
        every { anyConstructed<AudioAttributes.Builder>().build() } returns mockk(relaxed = true)

        mockkConstructor(AudioFormat.Builder::class)
        every { anyConstructed<AudioFormat.Builder>().setEncoding(any()) } answers {
            self as AudioFormat.Builder
        }
        every { anyConstructed<AudioFormat.Builder>().setSampleRate(any()) } answers {
            self as AudioFormat.Builder
        }
        every { anyConstructed<AudioFormat.Builder>().setChannelMask(any()) } answers {
            self as AudioFormat.Builder
        }
        every { anyConstructed<AudioFormat.Builder>().build() } returns mockk(relaxed = true)

        mockkConstructor(AudioTrack.Builder::class)
        every { anyConstructed<AudioTrack.Builder>().setAudioAttributes(any()) } answers {
            self as AudioTrack.Builder
        }
        every { anyConstructed<AudioTrack.Builder>().setAudioFormat(any()) } answers {
            self as AudioTrack.Builder
        }
        every { anyConstructed<AudioTrack.Builder>().setBufferSizeInBytes(any()) } answers {
            self as AudioTrack.Builder
        }
        every { anyConstructed<AudioTrack.Builder>().setTransferMode(any()) } answers {
            self as AudioTrack.Builder
        }
        every { anyConstructed<AudioTrack.Builder>().build() } returns track
    }

    @Test
    fun `MicCapture fails cleanly without permission or valid buffer sizes`() {
        val context = mockk<Context>(relaxed = true)
        every { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) } returns
            PackageManager.PERMISSION_DENIED

        val mic = MicCapture(context, onFrame = { _, _ -> }, onError = {})
        assertFalse(mic.start())

        every { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) } returns
            PackageManager.PERMISSION_GRANTED
        every { AudioRecord.getMinBufferSize(any(), any(), any()) } returns -1
        assertFalse(mic.start())
    }

    @Test
    fun `MicCapture releases recorder when uninitialized or startRecording throws`() {
        val context = mockk<Context>(relaxed = true)
        every { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) } returns
            PackageManager.PERMISSION_GRANTED
        every { AudioRecord.getMinBufferSize(any(), any(), any()) } returns 640

        mockkConstructor(AudioRecord::class)
        every { anyConstructed<AudioRecord>().release() } returns Unit
        every { anyConstructed<AudioRecord>().state } returns AudioRecord.STATE_UNINITIALIZED

        val mic = MicCapture(context, onFrame = { _, _ -> }, onError = {})
        assertFalse(mic.start())
        verify(atLeast = 1) { anyConstructed<AudioRecord>().release() }

        every { anyConstructed<AudioRecord>().state } returns AudioRecord.STATE_INITIALIZED
        every { anyConstructed<AudioRecord>().startRecording() } throws IllegalStateException("busy")
        assertFalse(mic.start())

        every { anyConstructed<AudioRecord>().startRecording() } throws SecurityException("revoked")
        assertFalse(mic.start())
    }

    @Test
    fun `MicCapture reads frames reports errors and releases recorder and effects on stopAsync`() {
        val context = mockk<Context>(relaxed = true)
        every { ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) } returns
            PackageManager.PERMISSION_GRANTED
        every { AudioRecord.getMinBufferSize(16_000, any(), any()) } returns 640

        val aec = mockk<AcousticEchoCanceler>(relaxed = true)
        val ns = mockk<NoiseSuppressor>(relaxed = true)
        every { AcousticEchoCanceler.isAvailable() } returns true
        every { AcousticEchoCanceler.create(77) } returns aec
        every { NoiseSuppressor.isAvailable() } returns true
        every { NoiseSuppressor.create(77) } returns ns

        val readCalls = AtomicInteger(0)
        val frameLatch = CountDownLatch(1)
        val errorLatch = CountDownLatch(1)
        val receivedCount = AtomicInteger(0)

        mockkConstructor(AudioRecord::class)
        every { anyConstructed<AudioRecord>().state } returns AudioRecord.STATE_INITIALIZED
        every { anyConstructed<AudioRecord>().audioSessionId } returns 77
        every { anyConstructed<AudioRecord>().startRecording() } returns Unit
        every { anyConstructed<AudioRecord>().stop() } returns Unit
        every { anyConstructed<AudioRecord>().release() } returns Unit
        every { anyConstructed<AudioRecord>().read(any<ShortArray>(), any(), any()) } answers {
            if (readCalls.getAndIncrement() == 0) {
                thirdArg<Int>()
            } else {
                AudioRecord.ERROR_DEAD_OBJECT
            }
        }

        val mic =
            MicCapture(
                context = context,
                onFrame = { _, count ->
                    receivedCount.set(count)
                    frameLatch.countDown()
                },
                onError = { errorLatch.countDown() },
            )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            assertTrue(mic.start())
            assertEquals(16_000, mic.sampleRate)
            assertTrue(mic.start()) // idempotent
            assertTrue("frame should arrive", frameLatch.await(5, TimeUnit.SECONDS))
            assertEquals(320, receivedCount.get())
            assertTrue("error should arrive", errorLatch.await(5, TimeUnit.SECONDS))

            mic.stopAsync(scope)
            runBlocking { withTimeout(5_000) { scope.coroutineContext[Job]!!.children.forEach { it.join() } } }
            verify(exactly = 1) { anyConstructed<AudioRecord>().stop() }
            verify(exactly = 1) { anyConstructed<AudioRecord>().release() }
            verify(exactly = 1) { aec.release() }
            verify(exactly = 1) { ns.release() }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `AudioTrackPcmSink plays aligned audio reports drained true and releases`() {
        val track = mockk<AudioTrack>(relaxed = true)
        stubAudioTrackBuilders(track)
        every { track.write(any<ByteArray>(), any(), any()) } answers { thirdArg<Int>() }
        every { track.playbackHeadPosition } returns 1_000_000

        val drained = AtomicReference<Boolean?>(null)
        val done = CountDownLatch(1)
        val sink =
            AudioTrackPcmSink(sampleRate = 16_000, channels = 1) {
                drained.set(it)
                done.countDown()
            }
        try {
            assertFalse(sink.isAudible())
            sink.write(ByteArray(640))
            sink.finish()
            assertTrue("onDrained must fire", done.await(5, TimeUnit.SECONDS))
            assertEquals(true, drained.get())
            verify(exactly = 1) { track.play() }
            verify(exactly = 1) { track.release() }
        } finally {
            sink.stop()
        }
    }

    @Test
    fun `AudioTrackPcmSink suppresses callback on stop and reports audible during playback`() {
        val track = mockk<AudioTrack>(relaxed = true)
        stubAudioTrackBuilders(track)
        val writeEntered = CountDownLatch(1)
        val allowWrite = CountDownLatch(1)
        every { track.write(any<ByteArray>(), any(), any()) } answers {
            writeEntered.countDown()
            allowWrite.await(5, TimeUnit.SECONDS)
            thirdArg<Int>()
        }
        every { track.playbackHeadPosition } returns 0

        val drained = AtomicInteger(0)
        val sink = AudioTrackPcmSink(sampleRate = 16_000, channels = 1) { drained.incrementAndGet() }
        try {
            sink.write(ByteArray(640))
            assertTrue(writeEntered.await(5, TimeUnit.SECONDS))
            // Stop while blocked inside write: suppresses callback and marks non-audible.
            sink.stop()
            assertFalse(sink.isAudible())
            allowWrite.countDown()
            sink.finish()
            verify(timeout = 5_000) { track.release() }
            assertEquals(0, drained.get())
        } finally {
            allowWrite.countDown()
            sink.stop()
        }
    }

    @Test
    fun `AudioTrackPcmSink reports drained false when track write fails`() {
        val track = mockk<AudioTrack>(relaxed = true)
        stubAudioTrackBuilders(track)
        every { track.write(any<ByteArray>(), any(), any()) } returns AudioTrack.ERROR_DEAD_OBJECT

        val drained = AtomicReference<Boolean?>(null)
        val done = CountDownLatch(1)
        val sink =
            AudioTrackPcmSink(sampleRate = 16_000, channels = 1) {
                drained.set(it)
                done.countDown()
            }
        try {
            sink.write(ByteArray(640))
            assertTrue("onDrained(false) must fire", done.await(5, TimeUnit.SECONDS))
            assertEquals(false, drained.get())
            verify(exactly = 1) { track.release() }
        } finally {
            sink.stop()
        }
    }

    @Test
    fun `AudioTrackPcmSink isAudible returns true when framesWritten exceeds playbackHeadPosition`() {
        val track = mockk<AudioTrack>(relaxed = true)
        stubAudioTrackBuilders(track)
        val secondWriteEntered = CountDownLatch(1)
        val releaseSecondWrite = CountDownLatch(1)
        val writes = AtomicInteger(0)
        every { track.write(any<ByteArray>(), any(), any()) } answers {
            if (writes.incrementAndGet() == 2) {
                secondWriteEntered.countDown()
                releaseSecondWrite.await(5, TimeUnit.SECONDS)
            }
            thirdArg<Int>()
        }
        every { track.playbackHeadPosition } returns 0

        val sink = AudioTrackPcmSink(sampleRate = 16_000, channels = 1) {}
        try {
            sink.write(ByteArray(640))
            sink.write(ByteArray(640))
            assertTrue(secondWriteEntered.await(5, TimeUnit.SECONDS))
            assertTrue(sink.isAudible())
        } finally {
            releaseSecondWrite.countDown()
            sink.stop()
        }
    }
}
