package io.wutz.apollo.ui.chat.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "VoiceAudio"

/** Audio attributes of spoken replies: assistant speech on the media stream. */
internal fun voiceReplyAudioAttributes(): AudioAttributes =
    AudioAttributes
        .Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

/**
 * Streams s16le PCM to an [AudioTrack] from a dedicated writer thread, so a blocking write never
 * stalls the WebSocket reader (OkHttp would miss its pong deadline on a long reply).
 */
class AudioTrackPcmSink(
    private val sampleRate: Int,
    channels: Int,
    private val onDrained: (played: Boolean) -> Unit,
) : PcmSink {
    private val frameBytes = PcmAudio.BYTES_PER_SAMPLE * channels
    private val aligner = PcmFrameAligner(frameBytes)
    private val queue = LinkedBlockingQueue<ByteArray>()
    private val track: AudioTrack
    private val bufferBytes: Int

    @Volatile
    private var stopped = false

    @Volatile
    private var released = false

    @Volatile
    private var framesWritten = 0L

    @Volatile
    private var playing = false

    init {
        val mask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuffer = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        bufferBytes = PcmAudio.playbackBufferBytes(minBuffer, sampleRate, frameBytes)
        track =
            AudioTrack
                .Builder()
                .setAudioAttributes(voiceReplyAudioAttributes())
                .setAudioFormat(
                    AudioFormat
                        .Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(mask)
                        .build(),
                ).setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        Thread(::writeLoop, "iris-voice-playback").apply { isDaemon = true }.start()
    }

    override fun write(bytes: ByteArray) {
        if (!stopped && bytes.isNotEmpty()) queue.put(bytes)
    }

    override fun finish() {
        queue.put(END)
    }

    private val trackLock = Any()

    override fun stop() {
        if (stopped) return
        stopped = true
        queue.clear()
        queue.put(END)
        synchronized(trackLock) {
            if (!released) {
                runCatching {
                    track.pause()
                    track.flush()
                }
            }
        }
    }

    override fun isAudible(): Boolean {
        if (stopped || released || !playing) return false
        return synchronized(trackLock) {
            if (released || stopped || !playing) {
                false
            } else {
                try {
                    framesWritten > track.playbackHeadPosition.toLong()
                } catch (_: IllegalStateException) {
                    false
                }
            }
        }
    }

    private fun writeLoop() {
        // Null: stopped (no callback); false: playback failed; true: everything played.
        var played: Boolean? = null
        try {
            var writeFailed = false
            while (!stopped) {
                val chunk = queue.take()
                if (chunk === END) break
                val aligned = aligner.align(chunk)
                if (aligned.isEmpty()) continue
                if (!playing) {
                    synchronized(trackLock) {
                        if (!released && !stopped) {
                            track.play()
                            playing = true
                        }
                    }
                    if (!playing) break
                }
                if (!writeFully(aligned)) {
                    writeFailed = !stopped
                    break
                }
                framesWritten += aligned.size / frameBytes
            }
            if (!stopped) {
                val complete = !writeFailed && drain()
                if (!stopped) played = complete
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Reply playback failed", e)
            if (!stopped) played = false
        } finally {
            synchronized(trackLock) {
                released = true
                runCatching {
                    track.pause()
                    track.flush()
                }
                track.release()
            }
        }
        played?.let(onDrained)
    }

    /** False when the track refused the data (e.g. `ERROR_DEAD_OBJECT`) or playback was stopped. */
    private fun writeFully(bytes: ByteArray): Boolean {
        var offset = 0
        while (offset < bytes.size && !stopped) {
            val written = track.write(bytes, offset, bytes.size - offset)
            if (written <= 0) {
                if (!stopped) Log.w(TAG, "Reply playback write failed: $written")
                return false
            }
            offset += written
        }
        return !stopped
    }

    /**
     * Plays out the buffered tail: pad with silence so short audio passes the start threshold.
     * False when the track failed while doing so.
     */
    private fun drain(): Boolean {
        if (!playing || framesWritten == 0L) return true
        if (!writeFully(ByteArray(bufferBytes - bufferBytes % frameBytes))) return false
        val target = framesWritten
        val remainingMs = (target - track.playbackHeadPosition.toLong()).coerceAtLeast(0) * 1_000 / sampleRate
        val deadline = SystemClock.elapsedRealtime() + remainingMs + DRAIN_SLACK_MS
        while (!stopped && track.playbackHeadPosition.toLong() < target && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(DRAIN_POLL_MS)
        }
        return true
    }

    private companion object {
        val END = ByteArray(0)
        const val DRAIN_SLACK_MS = 2_000L
        const val DRAIN_POLL_MS = 20L
    }
}

/**
 * Reads 20 ms mono PCM frames from the microphone on a dedicated thread. Uses the
 * voice-communication source with the platform echo canceler when available, so the spoken
 * reply is less likely to trigger barge-in on its own.
 */
class MicCapture(
    private val context: Context,
    private val onFrame: (samples: ShortArray, count: Int) -> Unit,
    private val onError: () -> Unit,
) {
    var sampleRate: Int = 0
        private set

    /** One running capture. Its own run flag keeps a lingering reader from acting for a later one. */
    private class Capture(
        val record: AudioRecord,
        val running: AtomicBoolean,
        val reader: Thread,
        val echoCanceler: AcousticEchoCanceler?,
        val noiseSuppressor: NoiseSuppressor?,
    )

    private val stateLock = Any()
    private var active: Capture? = null

    /**
     * Starts capturing; false when the permission is missing or no configuration works. Waits
     * (bounded) until the teardown of an earlier capture released its AudioRecord, so a quick
     * restart of voice mode does not race the previous microphone session.
     */
    fun start(): Boolean {
        synchronized(stateLock) { if (active != null) return true }
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        if (!TEARDOWNS.awaitIdle(TEARDOWN_WAIT_MS)) Log.w(TAG, "Previous microphone capture is still releasing")
        var created: Pair<AudioRecord, Int>? = null
        for (candidate in SAMPLE_RATES) {
            created = createRecord(candidate)
            if (created != null) break
        }
        val (audioRecord, rate) = created ?: return false
        try {
            audioRecord.startRecording()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Microphone start failed", e)
            audioRecord.release()
            return false
        } catch (e: SecurityException) {
            Log.w(TAG, "Microphone permission revoked", e)
            audioRecord.release()
            return false
        }
        sampleRate = rate
        val running = AtomicBoolean(true)
        val reader =
            Thread({ readLoop(audioRecord, rate / FRAMES_PER_SECOND, running) }, "iris-voice-mic")
                .apply { isDaemon = true }
        val capture =
            Capture(
                record = audioRecord,
                running = running,
                reader = reader,
                echoCanceler = createEchoCanceler(audioRecord.audioSessionId),
                noiseSuppressor = createNoiseSuppressor(audioRecord.audioSessionId),
            )
        synchronized(stateLock) { active = capture }
        reader.start()
        return true
    }

    /**
     * Stops capturing on [scope] (which must outlive the call) so the bounded reader joins never
     * block the caller. The teardown is registered before this returns: a following [start] of
     * any capture waits until the old AudioRecord is released.
     */
    fun stopAsync(scope: CoroutineScope) {
        val capture = synchronized(stateLock) { active.also { active = null } } ?: return
        capture.running.set(false)
        TEARDOWNS.begin()
        scope.launch {
            try {
                val readerExited =
                    stopCapture(
                        stopRecord = { capture.record.stop() },
                        reader = capture.reader,
                        joinMs = READER_JOIN_MS,
                        release = { capture.record.release() },
                    )
                if (!readerExited) Log.w(TAG, "Microphone reader did not exit; released the recorder anyway")
            } finally {
                runCatching { capture.echoCanceler?.release() }
                runCatching { capture.noiseSuppressor?.release() }
                TEARDOWNS.end()
            }
        }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    private fun createRecord(rate: Int): Pair<AudioRecord, Int>? {
        val minBuffer =
            AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuffer <= 0) return null
        return try {
            val audioRecord =
                AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuffer, rate * PcmAudio.BYTES_PER_SAMPLE / 5),
                )
            if (audioRecord.state == AudioRecord.STATE_INITIALIZED) {
                audioRecord to rate
            } else {
                audioRecord.release()
                null
            }
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Microphone rejected $rate Hz", e)
            null
        } catch (e: SecurityException) {
            Log.w(TAG, "Microphone permission missing", e)
            null
        }
    }

    private fun createEchoCanceler(sessionId: Int): AcousticEchoCanceler? =
        if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(sessionId)?.apply { enabled = true } }.getOrNull()
        } else {
            null
        }

    private fun createNoiseSuppressor(sessionId: Int): NoiseSuppressor? =
        if (NoiseSuppressor.isAvailable()) {
            runCatching { NoiseSuppressor.create(sessionId)?.apply { enabled = true } }.getOrNull()
        } else {
            null
        }

    private fun readLoop(
        audioRecord: AudioRecord,
        frameSamples: Int,
        running: AtomicBoolean,
    ) {
        val buffer = ShortArray(frameSamples)
        while (running.get()) {
            var filled = 0
            while (filled < frameSamples && running.get()) {
                val read = audioRecord.read(buffer, filled, frameSamples - filled)
                if (read < 0) {
                    if (running.getAndSet(false)) {
                        Log.w(TAG, "Microphone read failed: $read")
                        onError()
                    }
                    return
                }
                filled += read
            }
            if (running.get() && filled == frameSamples) onFrame(buffer, filled)
        }
    }

    companion object {
        /** 20 ms frames. */
        const val FRAMES_PER_SECOND = 50

        private const val READER_JOIN_MS = 250L

        /** Longest wait of [start] for an earlier capture's teardown (two reader joins plus release). */
        private const val TEARDOWN_WAIT_MS = 1_000L

        /** Teardowns of all captures in the process: a new capture starts after the old one is released. */
        private val TEARDOWNS = CaptureTeardownGate()

        /** 16 kHz suits STT best; the others are fallbacks for unusual microphones. */
        private val SAMPLE_RATES = listOf(16_000, 48_000, 44_100)
    }
}

/**
 * Stops one capture: [stopRecord] first (it ends a blocking read), then bounded joins of [reader],
 * interrupting it after the first one, and [release] in every case, also when the reader is still
 * alive: AudioRecord's native read keeps its own reference to the recorder, while skipping the
 * release would hold the microphone until the process dies. Returns whether the reader exited.
 */
internal fun stopCapture(
    stopRecord: () -> Unit,
    reader: Thread?,
    joinMs: Long,
    release: () -> Unit,
): Boolean {
    var exited = reader == null
    try {
        runCatching(stopRecord)
        if (reader != null) {
            exited = joinBounded(reader, joinMs)
            if (!exited) {
                reader.interrupt()
                exited = joinBounded(reader, joinMs)
            }
        }
    } finally {
        runCatching(release)
    }
    return exited
}

private fun joinBounded(
    thread: Thread,
    timeoutMs: Long,
): Boolean {
    try {
        thread.join(timeoutMs)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    }
    return !thread.isAlive
}

/** Counts capture teardowns still in progress; [awaitIdle] blocks until none is left or it times out. */
internal class CaptureTeardownGate {
    private val lock = Object()
    private var pending = 0

    fun begin() {
        synchronized(lock) { pending++ }
    }

    fun end() {
        synchronized(lock) {
            pending = (pending - 1).coerceAtLeast(0)
            lock.notifyAll()
        }
    }

    /** True when no teardown is pending (anymore); false after [timeoutMs] or when interrupted. */
    fun awaitIdle(timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        synchronized(lock) {
            while (pending > 0) {
                val leftMs = (deadline - System.nanoTime()) / 1_000_000L
                if (leftMs <= 0L) return false
                try {
                    lock.wait(leftMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
            }
            return true
        }
    }
}
