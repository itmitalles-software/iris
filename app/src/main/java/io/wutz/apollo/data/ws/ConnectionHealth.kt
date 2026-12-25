package io.wutz.apollo.data.ws

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class ConnectionHealth(
    private val scope: CoroutineScope,
    private val isConnected: () -> Boolean,
    private val pingRequest: suspend (Long) -> Unit,
    private val cancelSocket: () -> Unit,
    private val pendingReply: () -> Boolean,
    private val isAppInForeground: () -> Boolean = { true },
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val log: (String) -> Unit = {},
    private val debugLog: (String) -> Unit = {},
) {
    companion object {
        internal const val HEARTBEAT_INTERVAL_MS = 15_000L
        internal const val STALE_THRESHOLD_MS = 30_000L
        internal const val BACKGROUND_IDLE_HEARTBEAT_INTERVAL_MS = 60_000L
        internal const val BACKGROUND_IDLE_STALE_THRESHOLD_MS = 120_000L
        internal const val LIVENESS_PROBE_TIMEOUT_MS = 5_000L
    }

    @Volatile
    var lastPongTimestamp: Long = 0L
        internal set

    private val _lastLatencyMs = MutableStateFlow<Long?>(null)
    val lastLatencyMs: StateFlow<Long?> = _lastLatencyMs.asStateFlow()

    val isHealthy: Boolean
        get() = isConnected() && (nowMs() - lastPongTimestamp < currentStaleThresholdMs())

    private fun isBackgroundIdle(): Boolean = !isAppInForeground() && !pendingReply()

    private fun currentHeartbeatIntervalMs(): Long =
        if (isBackgroundIdle()) BACKGROUND_IDLE_HEARTBEAT_INTERVAL_MS else HEARTBEAT_INTERVAL_MS

    private fun currentStaleThresholdMs(): Long =
        if (isBackgroundIdle()) BACKGROUND_IDLE_STALE_THRESHOLD_MS else STALE_THRESHOLD_MS

    private val jobLock = Any()
    private var healthJob: Job? = null
    private var foregroundProbeJob: Job? = null
    private var transportProbeJob: Job? = null

    fun start() {
        lastPongTimestamp = nowMs()
        launchHeartbeatLoop()
    }

    /** Restarts the heartbeat delay without resetting [lastPongTimestamp] when foreground/idle mode changes. */
    fun onConnectionModeChanged() {
        if (!isConnected()) return
        val shouldRestart = synchronized(jobLock) { healthJob?.isActive == true }
        if (shouldRestart) launchHeartbeatLoop()
    }

    private fun launchHeartbeatLoop() {
        // LAZY: the job is registered under [jobLock] before it runs, so a racing [stop] always cancels it.
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                while (isConnected()) {
                    val interval = currentHeartbeatIntervalMs()
                    delay(interval)
                    if (isConnected()) {
                        val elapsed = nowMs() - lastPongTimestamp
                        if (pendingReply() || elapsed >= interval) {
                            try {
                                ping(timeoutMs = LIVENESS_PROBE_TIMEOUT_MS)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                log("Health check ping failed: ${e.message}")
                            }
                        }
                    }
                    if (!runHealthCheckPass()) break
                }
            }
        synchronized(jobLock) {
            healthJob?.cancel()
            healthJob = job
        }
        job.start()
    }

    fun stop() {
        synchronized(jobLock) {
            healthJob?.cancel()
            healthJob = null
            foregroundProbeJob?.cancel()
            foregroundProbeJob = null
            transportProbeJob?.cancel()
            transportProbeJob = null
        }
        _lastLatencyMs.value = null
    }

    fun onInboundFrame() {
        lastPongTimestamp = nowMs()
    }

    suspend fun ping(timeoutMs: Long = LIVENESS_PROBE_TIMEOUT_MS): Long {
        val start = nowMs()
        pingRequest(timeoutMs)
        val latency = (nowMs() - start).coerceAtLeast(0L)
        lastPongTimestamp = nowMs()
        _lastLatencyMs.value = latency
        return latency
    }

    @VisibleForTesting
    internal fun setLastLatencyForTest(latency: Long?) {
        _lastLatencyMs.value = latency
    }

    private fun runHealthCheckPass(): Boolean {
        if (!isConnected()) return false
        val staleMs = nowMs() - lastPongTimestamp
        if (staleMs <= currentStaleThresholdMs()) return true
        log("WebSocket stale (${staleMs / 1000}s without frames) — cancelling to trigger reconnect")
        cancelSocket()
        return false
    }

    @VisibleForTesting
    internal fun forceHealthCheckForTest(staleMillis: Long) {
        lastPongTimestamp = nowMs() - staleMillis
        runHealthCheckPass()
    }

    fun probeLivenessOnWake(deferredOnce: Boolean = false) {
        if (!isConnected()) return
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val alive =
                    try {
                        ping(LIVENESS_PROBE_TIMEOUT_MS)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                if (alive) return@launch
                if (pendingReply() && !deferredOnce) {
                    delay(3_000L)
                    probeLivenessOnWake(deferredOnce = true)
                    return@launch
                }
                log("Foreground liveness probe failed — cancelling socket")
                cancelSocket()
            }
        synchronized(jobLock) {
            foregroundProbeJob?.cancel()
            foregroundProbeJob = job
        }
        job.start()
    }

    fun cancelForegroundProbe() {
        synchronized(jobLock) {
            foregroundProbeJob?.cancel()
            foregroundProbeJob = null
        }
    }

    fun probeLivenessOnTransportChange(
        timeoutMs: Long = LIVENESS_PROBE_TIMEOUT_MS,
        onFailureAction: () -> Unit = cancelSocket,
    ) {
        if (!isConnected()) return
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                debugLog("Network transport changed — probing WebSocket liveness")
                val alive =
                    try {
                        ping(timeoutMs)
                        true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        false
                    }
                if (alive) {
                    debugLog("WebSocket liveness probe succeeded on new transport")
                    return@launch
                }
                log("Transport change liveness probe failed — cancelling socket")
                onFailureAction()
            }
        synchronized(jobLock) {
            transportProbeJob?.cancel()
            transportProbeJob = job
        }
        job.start()
    }
}
