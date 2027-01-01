package io.wutz.apollo.ui.chat.voice

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Exercises real Android AudioTrack buffering and drain handling at 22.05 kHz with unaligned chunks (#205). */
@RunWith(AndroidJUnit4::class)
class AudioTrack22kHzDeviceTest {
    @Test
    fun playbackAt22050HzHandlesUnalignedChunksAndDrains() {
        val drained = CountDownLatch(1)
        val played = AtomicBoolean(false)
        val sink =
            AudioTrackPcmSink(
                sampleRate = 22_050,
                channels = 1,
                onDrained = { didPlay ->
                    played.set(didPlay)
                    drained.countDown()
                },
            )
        try {
            sink.write(ByteArray(101))
            sink.write(ByteArray(333))
            sink.write(ByteArray(2_000))
            sink.finish()

            assertTrue("22.05 kHz AudioTrack did not drain in time", drained.await(5, TimeUnit.SECONDS))
            assertTrue("22.05 kHz AudioTrack reported played=false", played.get())
        } finally {
            sink.stop()
        }
    }
}
