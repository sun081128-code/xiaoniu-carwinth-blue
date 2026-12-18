package com.example.carwithin

/**
 * Pure, reusable NIU continuous navigation image engine.
 *
 * The live half only understands semantic capability and rate-sync events from an
 * independently authorized provider. It never creates a transport, never writes a radio
 * and never turns a local test into vehicle readiness. The local half is an explicit
 * simulator kept separate from [NiuStreamCapabilityCoordinator].
 */

internal val NiuStreamCadences = listOf(1, 2, 5)
internal const val NiuStreamDefaultFps = 2
internal const val NiuStreamSyncTimeoutMillis = 5_000L
internal const val NiuStreamLocalSuccessDelayMillis = 600L

internal enum class NiuStreamSource(val title: String) {
    SAMPLE("动态样图"),
    CURRENT_VIDEO("当前投屏画面"),
}

internal enum class NiuStreamConnectionState {
    CONNECTED,
    DISCONNECTED,
    UNKNOWN,
}

internal enum class NiuStreamNavigationState {
    AVAILABLE,
    BUSY,
    UNAVAILABLE,
    UNSUPPORTED,
    UNKNOWN,
}

internal enum class NiuStreamSyncPhase(val text: String) {
    IDLE("同步未开始"),
    PENDING("等待车辆速率同步"),
    CONFIRMED("车辆速率同步已确认"),
    FAILED("车辆速率同步失败"),
    TIMED_OUT("车辆速率同步超时"),
    INVALIDATED("同步已失效，需重新确认"),
}

internal enum class NiuStreamLiveState(val text: String) {
    ABSENT("未绑定已授权适配器，实时路径不可用"),
    STALE_GENERATION("授权证据代次与当前连接不一致"),
    UNKNOWN("能力未知，无法判断是否支持"),
    UNSUPPORTED("适配器声明不支持导航图片"),
    NAVIGATION_UNAVAILABLE("导航能力暂不可用"),
    NAVIGATION_BUSY("车辆导航忙"),
    DISCONNECTED("车辆会话已断开"),
    TRANSPORT_NOT_READY("文件传输通道未就绪"),
    RATE_NOT_READY("速率同步未就绪"),
    READY("已授权并已同步，实时路径就绪"),
}

internal data class NiuStreamRateSyncReply(
    val generation: Long,
    val attempt: Long,
    val accepted: Boolean,
)

/**
 * Optional semantic seam for a future independently authorized adapter. Implementations
 * own all vehicle interaction; this repository ships none and never invents one.
 */
internal interface NiuStreamAuthorizedProvider {
    fun isAuthorized(): Boolean

    fun generation(): Long

    fun connectionState(): NiuStreamConnectionState

    fun navigationState(): NiuStreamNavigationState

    fun isTransportReady(): Boolean

    /**
     * Sends a semantic rate-sync request. [onReply] must be invoked at most once and must
     * carry the same attempt token. Returning false means nothing was sent.
     */
    fun requestRateSync(attempt: Long, onReply: (NiuStreamRateSyncReply) -> Unit): Boolean
}

/**
 * Read-only capability gate and rate-sync state machine. A successful local test never
 * feeds this class, and only [NiuStreamLiveState.READY] is selectable for a live adapter.
 */
internal class NiuStreamCapabilityCoordinator(
    private val provider: NiuStreamAuthorizedProvider?,
    val boundGeneration: Long = provider?.let { runCatching { it.generation() }.getOrDefault(0L) } ?: 0L,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {
    var syncPhase: NiuStreamSyncPhase = NiuStreamSyncPhase.IDLE
        private set

    var syncDetail: String? = null
        private set

    var attemptToken: Long = 0L
        private set

    private var pendingSince = 0L

    @Synchronized
    fun liveState(): NiuStreamLiveState {
        val current = provider ?: return NiuStreamLiveState.ABSENT
        if (boundGeneration <= 0L) return NiuStreamLiveState.STALE_GENERATION
        if (!safe(current::isAuthorized, false)) return NiuStreamLiveState.DISCONNECTED
        if (safe(current::generation, 0L) != boundGeneration) {
            return NiuStreamLiveState.STALE_GENERATION
        }
        return when (safe(current::connectionState, NiuStreamConnectionState.UNKNOWN)) {
            NiuStreamConnectionState.UNKNOWN -> NiuStreamLiveState.UNKNOWN
            NiuStreamConnectionState.DISCONNECTED -> NiuStreamLiveState.DISCONNECTED
            NiuStreamConnectionState.CONNECTED -> when (
                safe(current::navigationState, NiuStreamNavigationState.UNKNOWN)
            ) {
                NiuStreamNavigationState.UNKNOWN -> NiuStreamLiveState.UNKNOWN
                NiuStreamNavigationState.UNSUPPORTED -> NiuStreamLiveState.UNSUPPORTED
                NiuStreamNavigationState.UNAVAILABLE -> NiuStreamLiveState.NAVIGATION_UNAVAILABLE
                NiuStreamNavigationState.BUSY -> NiuStreamLiveState.NAVIGATION_BUSY
                NiuStreamNavigationState.AVAILABLE -> when {
                    !safe(current::isTransportReady, false) ->
                        NiuStreamLiveState.TRANSPORT_NOT_READY
                    syncPhase != NiuStreamSyncPhase.CONFIRMED ->
                        NiuStreamLiveState.RATE_NOT_READY
                    else -> NiuStreamLiveState.READY
                }
            }
        }
    }

    /** Starts a rate sync once; an overlapping start is refused instead of replacing the attempt. */
    @Synchronized
    fun startSync(): Boolean {
        val current = provider ?: return false
        if (syncPhase == NiuStreamSyncPhase.PENDING) {
            if (nowMillis() - pendingSince < NiuStreamSyncTimeoutMillis) return false
            tick()
        }
        if (syncPhase == NiuStreamSyncPhase.PENDING) return false
        if (liveState() != NiuStreamLiveState.RATE_NOT_READY) return false
        val next = attemptToken + 1
        attemptToken = next
        pendingSince = nowMillis()
        syncPhase = NiuStreamSyncPhase.PENDING
        syncDetail = null
        val sent = runCatching {
            current.requestRateSync(next) { reply -> onReplyFor(next, reply) }
        }.getOrDefault(false)
        if (!sent && syncPhase == NiuStreamSyncPhase.PENDING) {
            syncPhase = NiuStreamSyncPhase.FAILED
            syncDetail = "速率同步请求未发送"
            return false
        }
        return syncPhase != NiuStreamSyncPhase.FAILED
    }

    @Synchronized
    fun retrySync(): Boolean = startSync()

    /** Accepts one matching reply per attempt; stale, duplicate and cross-generation replies fail closed. */
    @Synchronized
    fun onReply(reply: NiuStreamRateSyncReply): Boolean = onReplyFor(attemptToken, reply)

    /** The provider callback is bound to its original attempt, so a retry also rejects old callbacks. */
    @Synchronized
    private fun onReplyFor(boundAttempt: Long, reply: NiuStreamRateSyncReply): Boolean {
        if (syncPhase != NiuStreamSyncPhase.PENDING) return false
        if (boundAttempt != attemptToken || reply.attempt != boundAttempt) return false
        if (reply.generation != boundGeneration) return false
        if (nowMillis() - pendingSince >= NiuStreamSyncTimeoutMillis) {
            syncPhase = NiuStreamSyncPhase.TIMED_OUT
            syncDetail = "5 秒内未收到车辆速率同步"
            return false
        }
        if (liveState() != NiuStreamLiveState.RATE_NOT_READY) {
            syncPhase = NiuStreamSyncPhase.INVALIDATED
            syncDetail = "同步期间会话或代次失效"
            return false
        }
        if (!reply.accepted) {
            syncPhase = NiuStreamSyncPhase.FAILED
            syncDetail = "适配器拒绝速率同步"
            return false
        }
        syncPhase = NiuStreamSyncPhase.CONFIRMED
        syncDetail = "车辆已确认速率同步"
        return true
    }

    /** Drives timeout and invalidation without sleeping; uses the injected monotonic clock. */
    @Synchronized
    fun tick(): NiuStreamSyncPhase {
        if (syncPhase == NiuStreamSyncPhase.PENDING) {
            if (liveState() != NiuStreamLiveState.RATE_NOT_READY) {
                syncPhase = NiuStreamSyncPhase.INVALIDATED
                syncDetail = "会话或代次变化，同步已失效"
            } else if (nowMillis() - pendingSince >= NiuStreamSyncTimeoutMillis) {
                syncPhase = NiuStreamSyncPhase.TIMED_OUT
                syncDetail = "5 秒内未收到车辆速率同步"
            }
        } else if (syncPhase == NiuStreamSyncPhase.CONFIRMED &&
            liveState() != NiuStreamLiveState.READY
        ) {
            syncPhase = NiuStreamSyncPhase.INVALIDATED
            syncDetail = "会话或代次变化，确认已失效"
        }
        return syncPhase
    }

    @Synchronized
    fun invalidate(reason: String) {
        if (syncPhase == NiuStreamSyncPhase.PENDING || syncPhase == NiuStreamSyncPhase.CONFIRMED) {
            syncPhase = NiuStreamSyncPhase.INVALIDATED
            syncDetail = reason
        }
    }
}

private inline fun <T> safe(block: () -> T, fallback: T): T =
    runCatching(block).getOrDefault(fallback)

internal enum class NiuStreamLocalSyncScenario(val title: String) {
    SUCCESS("模拟成功"),
    TIMEOUT("模拟超时"),
}

/**
 * Local-only exercise of the sync timeline. It uses caller-supplied monotonic time and
 * never calls a provider, a transport or a radio; this state is never live readiness.
 */
internal class NiuStreamLocalSyncSimulator(
    private val scenario: NiuStreamLocalSyncScenario,
) {
    var phase: NiuStreamSyncPhase = NiuStreamSyncPhase.IDLE
        private set
    private var startedAt = 0L

    fun start(nowMillis: Long) {
        startedAt = nowMillis
        phase = NiuStreamSyncPhase.PENDING
    }

    fun tick(nowMillis: Long): NiuStreamSyncPhase {
        if (phase != NiuStreamSyncPhase.PENDING) return phase
        val elapsed = (nowMillis - startedAt).coerceAtLeast(0L)
        when (scenario) {
            NiuStreamLocalSyncScenario.SUCCESS ->
                if (elapsed >= NiuStreamLocalSuccessDelayMillis) {
                    phase = NiuStreamSyncPhase.CONFIRMED
                }
            NiuStreamLocalSyncScenario.TIMEOUT ->
                if (elapsed >= NiuStreamSyncTimeoutMillis) {
                    phase = NiuStreamSyncPhase.TIMED_OUT
                }
        }
        return phase
    }

    fun elapsedMillis(nowMillis: Long): Long =
        if (startedAt == 0L) 0L else (nowMillis - startedAt).coerceAtLeast(0L)

    fun reset() {
        startedAt = 0L
        phase = NiuStreamSyncPhase.IDLE
    }
}

internal data class NiuStreamFrame<T>(
    val id: Long,
    val capturedAtMillis: Long,
    val payload: T,
)

internal data class NiuStreamRequest<T>(
    val generation: Long,
    val frame: NiuStreamFrame<T>,
)

internal data class NiuStreamMetrics(
    val captured: Long,
    val accepted: Long,
    val failed: Long,
    val dropped: Long,
    val elapsedMillis: Long,
    val totalLatencyMillis: Long,
    val running: Boolean,
) {
    val completed: Long get() = accepted + failed
    val successPercent: Int
        get() = if (completed == 0L) 0 else ((accepted * 100L) / completed).toInt()
    val meanLatencyMillis: Long
        get() = if (completed == 0L) 0L else totalLatencyMillis / completed
    val successfulFps: Double
        get() = if (elapsedMillis <= 0L) 0.0 else accepted * 1_000.0 / elapsedMillis
}

/**
 * Bounded latest-only scheduler: one in-flight frame and at most one pending frame.
 * Submitting while both slots are full replaces the pending frame and counts a drop.
 * Callers do the real capture, preparation and transfer outside this class.
 */
internal class NiuStreamEngine<T>(
    private val nowMillis: () -> Long,
) {
    private val lock = Any()
    private var generation = 0L
    private var running = false
    private var nextFrameId = 1L
    private var inFlight: NiuStreamRequest<T>? = null
    private var pending: NiuStreamRequest<T>? = null
    private var captured = 0L
    private var accepted = 0L
    private var failed = 0L
    private var dropped = 0L
    private var totalLatencyMillis = 0L
    private var startedAt = 0L
    private var stoppedAt = 0L

    val isRunning: Boolean get() = synchronized(lock) { running }

    val currentGeneration: Long get() = synchronized(lock) { generation }

    /** Starts a fresh run and resets counters; an already running stream is unchanged. */
    fun start(): Long = synchronized(lock) {
        if (running) return generation
        generation++
        running = true
        nextFrameId = 1L
        inFlight = null
        pending = null
        captured = 0L
        accepted = 0L
        failed = 0L
        dropped = 0L
        totalLatencyMillis = 0L
        startedAt = nowMillis()
        stoppedAt = startedAt
        generation
    }

    /** Freezes metrics and abandons queued frames; late completions are ignored. */
    fun stop(): Boolean = synchronized(lock) {
        if (!running) return false
        running = false
        stoppedAt = nowMillis()
        dropped += (if (inFlight != null) 1L else 0L) + (if (pending != null) 1L else 0L)
        inFlight = null
        pending = null
        true
    }

    fun isActive(generation: Long): Boolean = synchronized(lock) {
        running && generation == this.generation
    }

    /** Returns a frame that should be processed now, or null after parking it as pending. */
    fun offer(payload: T, expectedGeneration: Long): NiuStreamRequest<T>? = synchronized(lock) {
        if (!running || generation != expectedGeneration) return null
        captured++
        val request = NiuStreamRequest(
            generation = generation,
            frame = NiuStreamFrame(nextFrameId++, nowMillis(), payload),
        )
        if (inFlight == null) {
            inFlight = request
            return request
        }
        if (pending != null) dropped++
        pending = request
        null
    }

    /**
     * Completes only the current in-flight frame. Returns the pending frame to process
     * next, or null. Stale generations and frame IDs are rejected without metrics changes.
     */
    fun complete(request: NiuStreamRequest<T>, success: Boolean): NiuStreamRequest<T>? =
        synchronized(lock) {
            if (!running || request.generation != generation) return null
            val current = inFlight ?: return null
            if (current.frame.id != request.frame.id) return null
            inFlight = null
            val completedAt = nowMillis()
            if (success) accepted++ else failed++
            totalLatencyMillis +=
                (completedAt - request.frame.capturedAtMillis).coerceAtLeast(0L)
            val next = pending
            pending = null
            if (next != null) {
                inFlight = next
                next
            } else {
                null
            }
        }

    fun metrics(): NiuStreamMetrics = synchronized(lock) {
        val end = if (running) nowMillis() else stoppedAt
        NiuStreamMetrics(
            captured = captured,
            accepted = accepted,
            failed = failed,
            dropped = dropped,
            elapsedMillis = (end - startedAt).coerceAtLeast(0L),
            totalLatencyMillis = totalLatencyMillis,
            running = running,
        )
    }

    /** Only allowed while stopped; the next start resets counters anyway. */
    fun resetMetrics() = synchronized(lock) {
        if (running) return
        captured = 0L
        accepted = 0L
        failed = 0L
        dropped = 0L
        totalLatencyMillis = 0L
        startedAt = nowMillis()
        stoppedAt = startedAt
    }
}
