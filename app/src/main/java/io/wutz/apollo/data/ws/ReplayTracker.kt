package io.wutz.apollo.data.ws

import androidx.annotation.VisibleForTesting
import io.wutz.apollo.data.ws.contract.SessionEventsSinceParams
import io.wutz.apollo.data.ws.contract.SessionEventsSinceResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks session event sequence watermarks and orchestrates event replay on reconnect.
 *
 * Extracted from [HermesWsClient] (issue #1016, issue #1376).
 */
internal class ReplayTracker(
    private val scope: CoroutineScope,
    private val fetchEventsSince: suspend (SessionEventsSinceParams) -> SessionEventsSinceResult,
    private val emitEvent: (WsEvent) -> Unit,
    private val resolveStoredSessionId: (String?) -> String? = { it },
    private val onReplayFailure: (String, Exception) -> Unit = { _, _ -> },
) {
    private val lastSeenSeq = ConcurrentHashMap<String, Int>()

    @Volatile
    private var replayEpoch: String? = null

    private val replayLock = Any()
    private var replayGeneration: Long = 0L

    @Volatile
    private var replayInFlight: Boolean = false

    private val replayHold = ConcurrentHashMap<String, MutableList<Pair<Int?, WsEvent>>>()

    @Volatile
    private var replayJob: Job? = null

    /**
     * Synchronously arms the hold buffers for all known sessions and launches replay in [scope].
     * Arming synchronously ensures racing live frames are held instead of advancing watermarks.
     */
    fun triggerReplay() {
        val sessionsToReplay: List<String>
        val generation: Long
        val prevJob: Job?
        synchronized(replayLock) {
            if (lastSeenSeq.isEmpty() || replayInFlight) return
            replayInFlight = true
            generation = ++replayGeneration
            sessionsToReplay = lastSeenSeq.keys().toList()
            for (sid in sessionsToReplay) {
                replayHold[sid] = mutableListOf()
            }
            prevJob = replayJob
            replayJob = null
        }
        prevJob?.cancel()
        val job =
            scope.launch {
                fetchReplay(sessionsToReplay, generation)
            }
        synchronized(replayLock) {
            if (replayGeneration == generation) {
                replayJob = job
            } else {
                job.cancel()
            }
        }
    }

    /**
     * Updates replay epoch from gateway.ready.
     * When [epoch] is non-empty and changes from a previous non-null value, resets sequence watermarks.
     */
    fun updateEpoch(epoch: String?) {
        if (!epoch.isNullOrEmpty()) {
            if (replayEpoch != null && replayEpoch != epoch) {
                lastSeenSeq.clear()
            }
            replayEpoch = epoch
        }
    }

    /**
     * Checks if an incoming event is a duplicate against the current watermark for [sessionId].
     * Returns true if [seq] <= watermark.
     */
    fun isDuplicate(
        sessionId: String,
        seq: Int,
    ): Boolean {
        val prev = lastSeenSeq[sessionId] ?: 0
        return seq <= prev
    }

    /**
     * Processes an incoming live event with sequence tracking.
     * Evaluates [eventFactory] only after checking for duplicates.
     * If duplicate, drops it without calling [eventFactory].
     * If replay is in flight for [sessionId], buffers it in replayHold.
     * Otherwise advances watermark and emits the event.
     */
    fun acceptLiveEvent(
        sessionId: String,
        seq: Int,
        eventFactory: () -> WsEvent,
    ) {
        if (isDuplicate(sessionId, seq)) {
            return
        }
        val finalEvent = decorateEvent(eventFactory())
        synchronized(replayLock) {
            val hold = if (replayInFlight) replayHold[sessionId] else null
            if (hold != null) {
                hold.add(seq to finalEvent)
                return
            }
            lastSeenSeq[sessionId] = seq
        }
        emitEvent(finalEvent)
    }

    /**
     * Processes an incoming live event with sequence tracking.
     * If duplicate, drops it.
     * If replay is in flight for [sessionId], buffers it in replayHold.
     * Otherwise advances watermark and emits the event.
     */
    fun acceptLiveEvent(
        sessionId: String,
        seq: Int,
        event: WsEvent,
    ) {
        acceptLiveEvent(sessionId, seq) { event }
    }

    private fun decorateEvent(event: WsEvent): WsEvent =
        if (event is WsEvent.MessageComplete) {
            event.copy(
                storedSessionId = resolveStoredSessionId(event.sessionId),
            )
        } else {
            event
        }

    private suspend fun fetchReplay(
        sessionsToReplay: List<String> = lastSeenSeq.keys().toList(),
        generation: Long = synchronized(replayLock) { replayGeneration },
    ) {
        try {
            for (sid in sessionsToReplay) {
                val lastSeen = lastSeenSeq[sid] ?: continue
                try {
                    val res =
                        fetchEventsSince(
                            SessionEventsSinceParams(sessionId = sid, lastSeen = lastSeen),
                        )

                    val epoch = res.epoch
                    val epochChanged =
                        !epoch.isNullOrEmpty() && replayEpoch != null && replayEpoch != epoch
                    val truncated = res.truncated == true
                    val latestSeq = res.latestSeq

                    if (epochChanged) replayEpoch = epoch

                    if (epochChanged || truncated) {
                        // Ring buffer (512 events) could not cover the gap or epoch changed (gateway restarted).
                        // Partial replay would silently hole the transcript — fast-forward watermark
                        // and request full transcript resync.
                        if (epochChanged) lastSeenSeq.clear()
                        if (latestSeq != null && !epochChanged) lastSeenSeq[sid] = latestSeq
                        emitEvent(WsEvent.TranscriptResyncRequired(sid))
                        continue
                    }
                    val eventsList = res.events
                    if (eventsList != null) {
                        for (element in eventsList) {
                            @Suppress("UNCHECKED_CAST")
                            val eventMap = (element as? JsonObject)?.toAny() as? Map<String, Any?> ?: continue
                            val eventSeq = (eventMap["seq"] as? Number)?.toInt()
                            val eventSid = (eventMap["session_id"] as? String) ?: sid
                            if (eventSeq != null && eventSid.isNotEmpty()) {
                                val prev = lastSeenSeq[eventSid] ?: 0
                                if (eventSeq <= prev) continue
                                lastSeenSeq[eventSid] = eventSeq
                            }
                            val parsedEvent = EventParser.parseParams(eventMap)
                            val finalEvent = decorateEvent(parsedEvent)
                            emitEvent(finalEvent)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    onReplayFailure(sid, e)
                    emitEvent(WsEvent.TranscriptResyncRequired(sid))
                }
            }
        } finally {
            drainHeld(sessionsToReplay, generation)
        }
    }

    /**
     * Emits the live frames held during replay. Replay stays in flight (so new live frames keep
     * queueing behind the held ones) until a pass under [replayLock] finds every hold empty; only
     * then is the hold disarmed. Frames are emitted outside the lock, and nothing here suspends.
     */
    private fun drainHeld(
        sessionsToReplay: List<String>,
        generation: Long,
    ) {
        while (true) {
            val batch =
                synchronized(replayLock) {
                    if (replayGeneration != generation) return
                    val drained =
                        sessionsToReplay.mapNotNull { sid ->
                            val held = replayHold[sid]
                            if (held.isNullOrEmpty()) {
                                null
                            } else {
                                replayHold[sid] = mutableListOf()
                                sid to held
                            }
                        }
                    if (drained.isEmpty()) {
                        sessionsToReplay.forEach(replayHold::remove)
                        replayInFlight = false
                        return
                    }
                    drained
                }
            for ((sid, held) in batch) {
                for ((heldSeq, heldEvent) in held) {
                    if (heldSeq != null) {
                        val prev = lastSeenSeq[sid] ?: 0
                        if (heldSeq <= prev) continue
                        lastSeenSeq[sid] = heldSeq
                    }
                    emitEvent(heldEvent)
                }
            }
        }
    }

    /**
     * Complete teardown matching disconnect (issue #1016).
     * Cancels any active replay job and clears all holds, watermarks, and epoch.
     */
    fun clear() {
        val jobToCancel: Job?
        synchronized(replayLock) {
            replayGeneration++
            lastSeenSeq.clear()
            replayHold.clear()
            replayEpoch = null
            jobToCancel = replayJob
            replayJob = null
            replayInFlight = false
        }
        jobToCancel?.cancel()
    }

    @VisibleForTesting
    internal fun getSeqWatermarks(): Map<String, Int> = HashMap(lastSeenSeq)

    @VisibleForTesting
    internal fun setSeqWatermark(
        sessionId: String,
        seq: Int,
    ) {
        lastSeenSeq[sessionId] = seq
    }

    @VisibleForTesting
    internal fun clearSeqWatermarks() {
        lastSeenSeq.clear()
        replayHold.clear()
        replayEpoch = null
        replayInFlight = false
    }

    @VisibleForTesting
    internal fun isReplayInFlight(): Boolean = replayInFlight

    @VisibleForTesting
    internal fun setReplayEpochForTest(epoch: String?) {
        replayEpoch = epoch
    }

    @VisibleForTesting
    internal suspend fun fetchReplayForTest() {
        fetchReplay()
    }
}
