package io.wutz.apollo.ui.chat.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MicCaptureTeardownTest {
    private val steps: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @Test
    fun readerThatExitsOnStopIsJoinedBeforeRelease() {
        val stopped = CountDownLatch(1)
        val reader = thread { stopped.await(5, TimeUnit.SECONDS) }

        val exited =
            stopCapture(
                stopRecord = {
                    steps += "stop"
                    stopped.countDown()
                },
                reader = reader,
                joinMs = 2_000L,
                release = { steps += if (reader.isAlive) "release-while-reading" else "release" },
            )

        assertTrue(exited)
        assertEquals(listOf("stop", "release"), steps)
    }

    @Test
    fun readerThatOnlyExitsOnInterruptIsInterruptedThenReleased() {
        val reader =
            thread {
                try {
                    Thread.sleep(60_000L)
                } catch (_: InterruptedException) {
                    // Leaves on interrupt only.
                }
            }

        val exited = stopCapture(stopRecord = {}, reader = reader, joinMs = 50L, release = { steps += "release" })

        assertTrue(exited)
        assertFalse(reader.isAlive)
        assertEquals(listOf("release"), steps)
    }

    @Test
    fun stuckReaderStillGetsTheRecorderReleasedWithinTheJoinBound() {
        val unblock = CountDownLatch(1)
        val reader = thread { awaitIgnoringInterrupts(unblock) }
        try {
            val startedAt = System.nanoTime()
            val exited =
                stopCapture(
                    stopRecord = { steps += "stop" },
                    reader = reader,
                    joinMs = 50L,
                    release = { steps += "release" },
                )
            val tookMs = (System.nanoTime() - startedAt) / 1_000_000L

            assertFalse(exited)
            assertTrue(reader.isAlive)
            // Before the fix the recorder (and the microphone) stayed held when the reader hung.
            assertEquals(listOf("stop", "release"), steps)
            assertTrue("teardown took $tookMs ms", tookMs < 5_000L)
        } finally {
            unblock.countDown()
            reader.join(5_000L)
        }
    }

    @Test
    fun failingStopStillReleases() {
        val exited =
            stopCapture(
                stopRecord = { throw IllegalStateException("not recording") },
                reader = null,
                joinMs = 50L,
                release = { steps += "release" },
            )

        assertTrue(exited)
        assertEquals(listOf("release"), steps)
    }

    @Test
    fun gateIsIdleWithoutPendingTeardowns() {
        assertTrue(CaptureTeardownGate().awaitIdle(0L))
    }

    @Test
    fun gateTimesOutWhileATeardownIsPending() {
        val gate = CaptureTeardownGate()
        gate.begin()

        assertFalse(gate.awaitIdle(30L))

        gate.end()
        assertTrue(gate.awaitIdle(0L))
    }

    @Test
    fun restartWaitsUntilThePreviousTeardownReleasedTheRecorder() {
        val gate = CaptureTeardownGate()
        val released = AtomicBoolean(false)
        val releaseNow = CountDownLatch(1)
        gate.begin()
        val teardown =
            thread {
                releaseNow.await(5, TimeUnit.SECONDS)
                released.set(true)
                gate.end()
            }

        val waiter = CountDownLatch(1)
        var idle = false
        var releasedWhenIdle = false
        val restart =
            thread {
                idle = gate.awaitIdle(5_000L)
                releasedWhenIdle = released.get()
                waiter.countDown()
            }

        assertFalse("restart must wait for the old teardown", waiter.await(100L, TimeUnit.MILLISECONDS))
        releaseNow.countDown()
        assertTrue(waiter.await(5L, TimeUnit.SECONDS))
        restart.join(5_000L)
        teardown.join(5_000L)
        assertTrue(idle)
        assertTrue(releasedWhenIdle)
    }

    private fun thread(block: () -> Unit): Thread =
        Thread(block, "mic-teardown-test").apply {
            isDaemon = true
            start()
        }

    private fun awaitIgnoringInterrupts(latch: CountDownLatch) {
        while (true) {
            try {
                latch.await()
                return
            } catch (_: InterruptedException) {
                // A reader stuck in native code does not react to interrupts either.
            }
        }
    }
}
