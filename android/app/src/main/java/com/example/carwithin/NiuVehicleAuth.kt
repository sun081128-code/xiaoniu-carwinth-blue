package com.example.carwithin

internal const val NIU_VEHICLE_AUTH_MAX_ATTEMPTS = 3
internal const val NIU_VEHICLE_AUTH_TIMEOUT_MILLIS = 5_000L
internal const val NIU_VEHICLE_AUTH_BACKOFF_BASE_MILLIS = 1_000L
private const val NIU_VEHICLE_AUTH_TRACE_LIMIT = 48
private const val NIU_VEHICLE_AUTH_SCENARIO_GUARD = 16

internal enum class NiuVehicleAuthOrigin(val title: String) {
    OFFLINE_SIMULATION("离线模拟"),
    AUTHORIZED_ADAPTER("已授权适配器"),
}

internal enum class NiuVehicleAuthPhase(val text: String) {
    IDLE("空闲"),
    REQUESTING("请求中"),
    WAITING_RETRY("等待重试"),
    OFFLINE_ACCEPTED("离线模拟成功"),
    LIVE_AUTHORIZED("适配器已授权"),
    REJECTED("已拒绝"),
    TIMED_OUT("已超时"),
    RETRY_EXHAUSTED("重试耗尽"),
    CANCELLED("已取消"),
    DISCONNECTED("连接已断开"),
    UNAVAILABLE("不可用"),
}

/** Per-run and per-attempt identity. A response is accepted only when all three IDs match. */
internal data class NiuVehicleAuthRequest(
    val runId: Long,
    val attemptId: Long,
    val generation: Long,
    val attempt: Int,
    val maxAttempts: Int,
    val timeoutMillis: Long,
    val origin: NiuVehicleAuthOrigin,
) {
    val simulated: Boolean get() = origin == NiuVehicleAuthOrigin.OFFLINE_SIMULATION
}

internal sealed interface NiuVehicleAuthResponse {
    val runId: Long
    val attemptId: Long
    val generation: Long

    /** Only an independently authorized adapter may return this variant. */
    data class Accepted(
        override val runId: Long,
        override val attemptId: Long,
        override val generation: Long,
    ) : NiuVehicleAuthResponse

    /** Only the offline player may return this variant; it is never live authorization. */
    data class SimulatedAccepted(
        override val runId: Long,
        override val attemptId: Long,
        override val generation: Long,
    ) : NiuVehicleAuthResponse

    data class Rejected(
        override val runId: Long,
        override val attemptId: Long,
        override val generation: Long,
    ) : NiuVehicleAuthResponse

    data class TransientFailure(
        override val runId: Long,
        override val attemptId: Long,
        override val generation: Long,
    ) : NiuVehicleAuthResponse
}

/**
 * Semantic request/response seam for a future, independently authorized adapter.
 * Implementations own their transport and credentials. This project provides none.
 */
internal interface NiuVehicleAuthProvider {
    fun isAuthorized(): Boolean
    fun generation(): Long
    fun submit(
        request: NiuVehicleAuthRequest,
        onResponse: (NiuVehicleAuthResponse) -> Unit,
    ): Boolean

    fun cancel(request: NiuVehicleAuthRequest) = Unit
}

/**
 * Narrow, explicit opt-in contract for a live provider that performs authorization during
 * its first handshake. Providers that do not implement it keep the existing rule: the engine
 * submits nothing until [NiuVehicleAuthProvider.isAuthorized] is already true for the exact
 * generation.
 *
 * Implementations must report readiness only for the live generation they can authenticate
 * now, and must stop reporting it once the session is closed or revoked. Reporting readiness
 * never marks the session authorized.
 */
internal interface NiuVehicleAuthReadiness {
    fun readyToAuthenticate(generation: Long): Boolean
}

/** True only for the same generation when the provider is authorized or explicitly ready. */
internal fun NiuVehicleAuthProvider.canStartLiveHandshake(generation: Long): Boolean {
    if (generation <= 0L) return false
    if (runCatching { this.generation() }.getOrDefault(-1L) != generation) return false
    if (runCatching { isAuthorized() }.getOrDefault(false)) return true
    val readiness = this as? NiuVehicleAuthReadiness ?: return false
    return runCatching { readiness.readyToAuthenticate(generation) }.getOrDefault(false)
}

/** Full authorization for the exact generation; never satisfied by readiness alone. */
internal fun NiuVehicleAuthProvider.fullyAuthorizedFor(generation: Long): Boolean =
    generation > 0L &&
        runCatching { isAuthorized() }.getOrDefault(false) &&
        runCatching { this.generation() }.getOrDefault(-1L) == generation

internal data class NiuVehicleAuthAvailability(
    val available: Boolean,
    val generation: Long = 0L,
    val reason: String,
)

internal data class NiuVehicleAuthTrace(
    val sequence: Long,
    val elapsedMillis: Long,
    val phase: NiuVehicleAuthPhase,
    val attempt: Int,
    val origin: NiuVehicleAuthOrigin,
    val reason: String,
)

internal fun NiuVehicleAuthTrace.toLogLine(): String =
    "车辆认证（${origin.title}）：state=${phase.text} · attempt=$attempt · reason=$reason"

internal sealed interface NiuVehicleAuthOutcome {
    val origin: NiuVehicleAuthOrigin
    val generation: Long
    val attempt: Int
    val simulated: Boolean get() = origin == NiuVehicleAuthOrigin.OFFLINE_SIMULATION

    data class SimulatedAccepted(
        override val generation: Long,
        override val attempt: Int,
    ) : NiuVehicleAuthOutcome {
        override val origin: NiuVehicleAuthOrigin = NiuVehicleAuthOrigin.OFFLINE_SIMULATION
    }

    data class LiveAuthorized(
        override val generation: Long,
        override val attempt: Int,
    ) : NiuVehicleAuthOutcome {
        override val origin: NiuVehicleAuthOrigin = NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER
    }

    data class Rejected(
        override val origin: NiuVehicleAuthOrigin,
        override val generation: Long,
        override val attempt: Int,
    ) : NiuVehicleAuthOutcome

    data class TimedOut(
        override val origin: NiuVehicleAuthOrigin,
        override val generation: Long,
        override val attempt: Int,
    ) : NiuVehicleAuthOutcome

    data class RetryExhausted(
        override val origin: NiuVehicleAuthOrigin,
        override val generation: Long,
        override val attempt: Int,
    ) : NiuVehicleAuthOutcome

    data class Cancelled(
        override val origin: NiuVehicleAuthOrigin,
        override val generation: Long,
        override val attempt: Int,
    ) : NiuVehicleAuthOutcome

    data class Unavailable(
        val reason: String,
        override val origin: NiuVehicleAuthOrigin = NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER,
    ) : NiuVehicleAuthOutcome {
        override val generation: Long = 0L
        override val attempt: Int = 0
    }
}

internal fun NiuVehicleAuthOutcome.resultText(): String = when (this) {
    is NiuVehicleAuthOutcome.SimulatedAccepted ->
        "离线模拟成功（未连接车辆、未授权、无真实能力）"
    is NiuVehicleAuthOutcome.LiveAuthorized -> "已授权适配器报告成功（真实路径）"
    is NiuVehicleAuthOutcome.Rejected -> "已拒绝（终态，不重试）"
    is NiuVehicleAuthOutcome.TimedOut -> "连续 $attempt 次超时，已停止重试"
    is NiuVehicleAuthOutcome.RetryExhausted -> "连续 $attempt 次临时失败，已停止重试"
    is NiuVehicleAuthOutcome.Cancelled -> "已取消，未完成请求作废"
    is NiuVehicleAuthOutcome.Unavailable -> "不可用：$reason"
}

internal data class NiuVehicleAuthSnapshot(
    val phase: NiuVehicleAuthPhase,
    val origin: NiuVehicleAuthOrigin,
    val generation: Long,
    val attempt: Int,
    val maxAttempts: Int,
    val activeFlow: Boolean,
    val outcome: NiuVehicleAuthOutcome?,
    val trace: List<NiuVehicleAuthTrace>,
) {
    val simulated: Boolean get() = origin == NiuVehicleAuthOrigin.OFFLINE_SIMULATION

    fun resultText(): String = outcome?.resultText() ?: when (phase) {
        NiuVehicleAuthPhase.IDLE -> "尚未运行"
        NiuVehicleAuthPhase.REQUESTING -> "等待应答"
        NiuVehicleAuthPhase.WAITING_RETRY -> "等待重试"
        NiuVehicleAuthPhase.DISCONNECTED -> "已断开，之前的模拟结果已作废"
        NiuVehicleAuthPhase.UNAVAILABLE -> "真实授权路径不可用"
        else -> "未完成"
    }
}

/**
 * Pure, deterministic lifecycle engine shared by the offline simulator and the future live
 * seam. It has no timers, transport, credentials or packet knowledge; callers advance only
 * virtual time. Every callback is checked against the active run, attempt and generation.
 */
internal class NiuVehicleAuthEngine(
    private val provider: NiuVehicleAuthProvider? = null,
    private val maxAttempts: Int = NIU_VEHICLE_AUTH_MAX_ATTEMPTS,
    private val timeoutMillis: Long = NIU_VEHICLE_AUTH_TIMEOUT_MILLIS,
    private val backoffBaseMillis: Long = NIU_VEHICLE_AUTH_BACKOFF_BASE_MILLIS,
) {
    init {
        require(maxAttempts in 1..3)
        require(timeoutMillis > 0L)
        require(backoffBaseMillis > 0L)
    }

    private var nowMillis = 0L
    private var attemptCounter = 0L
    private var runId = 0L
    private var generation = 0L
    private var attempt = 0
    private var phase = NiuVehicleAuthPhase.IDLE
    private var origin: NiuVehicleAuthOrigin? = null
    private var activeFlow = false
    private var resumeAfterReconnect = false
    private var request: NiuVehicleAuthRequest? = null
    private var attemptDeadlineMillis = 0L
    private var retryAtMillis = 0L
    private var outcome: NiuVehicleAuthOutcome? = null
    private var traceCounter = 0L
    private val trace = mutableListOf<NiuVehicleAuthTrace>()

    val activeRequest: NiuVehicleAuthRequest? get() = request

    fun availability(): NiuVehicleAuthAvailability {
        val bound = provider ?: return NiuVehicleAuthAvailability(
            available = false,
            reason = "未绑定已授权车辆适配器（无车辆授权会话）。",
        )
        val authorized = runCatching { bound.isAuthorized() }.getOrDefault(false)
        val activeGeneration = runCatching { bound.generation() }.getOrDefault(-1L)
        if (activeGeneration <= 0L) {
            return NiuVehicleAuthAvailability(
                available = false,
                reason = "已授权车辆适配器未提供有效连接代次。",
            )
        }
        if (authorized) {
            return NiuVehicleAuthAvailability(
                available = true,
                generation = activeGeneration,
                reason = "已绑定已授权车辆适配器。",
            )
        }
        val readiness = bound as? NiuVehicleAuthReadiness
        if (readiness != null &&
            runCatching { readiness.readyToAuthenticate(activeGeneration) }.getOrDefault(false)
        ) {
            return NiuVehicleAuthAvailability(
                available = true,
                generation = activeGeneration,
                reason = "车辆适配器已就绪，等待首次授权握手。",
            )
        }
        return NiuVehicleAuthAvailability(
            available = false,
            reason = "已授权车辆适配器未就绪。",
        )
    }

    fun snapshot(): NiuVehicleAuthSnapshot = NiuVehicleAuthSnapshot(
        phase = phase,
        origin = origin ?: NiuVehicleAuthOrigin.OFFLINE_SIMULATION,
        generation = generation,
        attempt = attempt,
        maxAttempts = maxAttempts,
        activeFlow = activeFlow,
        outcome = outcome,
        trace = trace.toList(),
    )

    /** Starts a clearly labelled offline flow. No provider, radio, scan or vehicle is used. */
    fun startSimulation(generation: Long = 1L): NiuVehicleAuthRequest? {
        if (generation <= 0L || activeFlow || origin == NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER) {
            return null
        }
        return beginRun(NiuVehicleAuthOrigin.OFFLINE_SIMULATION, generation, clearTrace = true)
    }

    /** Starts a live flow only when the injected adapter is authorized and matches. */
    fun startAuthorized(generation: Long): NiuVehicleAuthRequest? {
        if (activeFlow) return null
        if (generation <= 0L) {
            beginUnavailable(
                NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER,
                generation,
                "连接代次无效。",
                clearTrace = true,
            )
            return null
        }
        return beginRun(NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER, generation, clearTrace = true)
    }

    /** Monotonic virtual-time advance; bounded work only for the current attempt. */
    fun advance(millis: Long): NiuVehicleAuthSnapshot {
        if (millis <= 0L) return snapshot()
        nowMillis = if (Long.MAX_VALUE - nowMillis < millis) Long.MAX_VALUE else nowMillis + millis
        processDue()
        return snapshot()
    }

    fun advanceToNextDeadline(): NiuVehicleAuthSnapshot {
        if (!activeFlow) return snapshot()
        val due = when (phase) {
            NiuVehicleAuthPhase.REQUESTING -> attemptDeadlineMillis
            NiuVehicleAuthPhase.WAITING_RETRY -> retryAtMillis
            else -> return snapshot()
        }
        if (due > nowMillis) nowMillis = due
        processDue()
        return snapshot()
    }

    /**
     * Delivers a typed semantic response for the offline flow only. Live responses must
     * arrive through the provider callback so their expected identity is known.
     */
    fun deliver(response: NiuVehicleAuthResponse): Boolean {
        if (origin == NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER) {
            record("已忽略非提供方回调的授权应答")
            return false
        }
        val current = request
        if (!activeFlow || phase != NiuVehicleAuthPhase.REQUESTING || current == null ||
            current.origin != NiuVehicleAuthOrigin.OFFLINE_SIMULATION
        ) {
            if (origin != null) record("已忽略迟到或重复的应答")
            return false
        }
        if (response.runId != current.runId ||
            response.attemptId != current.attemptId ||
            response.generation != current.generation
        ) {
            record("已忽略身份不匹配的应答")
            return false
        }
        return deliverSimulation(response)
    }

    fun onDisconnected(): NiuVehicleAuthSnapshot {
        val wasActive = activeFlow
        val hadOutcome = outcome != null
        val pending = request
        request = null
        activeFlow = false
        if (wasActive) resumeAfterReconnect = true
        outcome = null
        phase = NiuVehicleAuthPhase.DISCONNECTED
        record(
            when {
                wasActive -> "连接已断开，未完成请求作废"
                hadOutcome -> "连接已断开，既有结果作废"
                else -> "连接已断开"
            },
        )
        if (pending != null && pending.origin == NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER) {
            runCatching { provider?.cancel(pending) }
        }
        return snapshot()
    }

    /**
     * A fresh generation resumes only a flow that was active at disconnect. Completed or
     * terminal flows stay invalidated, and stale replies from the old generation cannot match.
     */
    fun onReconnected(newGeneration: Long): NiuVehicleAuthRequest? {
        if (activeFlow) {
            record("认证流程仍在进行，忽略重复重连")
            return null
        }
        if (newGeneration <= generation) {
            record("已忽略未递增的连接代次")
            return null
        }
        generation = newGeneration
        if (!resumeAfterReconnect) {
            resumeAfterReconnect = false
            request = null
            activeFlow = false
            outcome = null
            phase = NiuVehicleAuthPhase.IDLE
            record("已重连，无进行中的认证流程")
            return null
        }
        resumeAfterReconnect = false
        return beginRun(
            origin ?: NiuVehicleAuthOrigin.OFFLINE_SIMULATION,
            newGeneration,
            clearTrace = false,
        )
    }

    fun cancel(): Boolean {
        val hadActive = activeFlow
        val hadResume = resumeAfterReconnect
        if (!hadActive && !hadResume) return false
        val pending = request
        request = null
        activeFlow = false
        resumeAfterReconnect = false
        phase = NiuVehicleAuthPhase.CANCELLED
        outcome = NiuVehicleAuthOutcome.Cancelled(
            origin ?: NiuVehicleAuthOrigin.OFFLINE_SIMULATION,
            generation,
            attempt,
        )
        record("已取消认证流程")
        if (pending != null && pending.origin == NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER) {
            runCatching { provider?.cancel(pending) }
        }
        return true
    }

    /** Clears local simulation state only; a live flow or result is never reset. */
    fun resetSimulation(): Boolean {
        if (origin == NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER) return false
        request = null
        activeFlow = false
        resumeAfterReconnect = false
        outcome = null
        phase = NiuVehicleAuthPhase.IDLE
        origin = null
        generation = 0L
        attempt = 0
        nowMillis = 0L
        trace.clear()
        traceCounter = 0L
        return true
    }

    private fun beginRun(
        origin: NiuVehicleAuthOrigin,
        generation: Long,
        clearTrace: Boolean,
    ): NiuVehicleAuthRequest? {
        if (clearTrace) {
            trace.clear()
            traceCounter = 0L
        }
        this.origin = origin
        this.generation = generation
        this.outcome = null
        this.attempt = 0
        this.request = null
        this.activeFlow = true
        this.resumeAfterReconnect = false

        if (origin == NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER) {
            val availability = availability()
            val reason = when {
                !availability.available -> availability.reason
                availability.generation != generation ->
                    "已授权车辆适配器的连接代次与当前连接不匹配。"
                else -> null
            }
            if (reason != null) {
                beginUnavailable(origin, generation, reason, clearTrace = false)
                return null
            }
        }

        runId += 1L
        val started = startAttempt()
        if (started.origin == NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER &&
            !submitAuthorized(started)
        ) {
            return null
        }
        return started
    }

    private fun beginUnavailable(
        origin: NiuVehicleAuthOrigin,
        generation: Long,
        reason: String,
        clearTrace: Boolean,
    ) {
        if (clearTrace) {
            trace.clear()
            traceCounter = 0L
        }
        this.origin = origin
        this.generation = generation
        this.attempt = 0
        this.request = null
        this.activeFlow = false
        this.resumeAfterReconnect = false
        this.phase = NiuVehicleAuthPhase.UNAVAILABLE
        this.outcome = NiuVehicleAuthOutcome.Unavailable(reason, origin)
        record("不可用：$reason")
    }

    private fun startAttempt(): NiuVehicleAuthRequest {
        attempt += 1
        attemptCounter += 1L
        val started = NiuVehicleAuthRequest(
            runId = runId,
            attemptId = attemptCounter,
            generation = generation,
            attempt = attempt,
            maxAttempts = maxAttempts,
            timeoutMillis = timeoutMillis,
            origin = origin ?: NiuVehicleAuthOrigin.OFFLINE_SIMULATION,
        )
        request = started
        phase = NiuVehicleAuthPhase.REQUESTING
        attemptDeadlineMillis = safeAdd(nowMillis, timeoutMillis)
        record(if (attempt == 1) "请求已提交" else "开始第 $attempt 次尝试")
        return started
    }

    private fun submitAuthorized(started: NiuVehicleAuthRequest): Boolean {
        val bound = provider
        if (bound == null || !bound.canStartLiveHandshake(started.generation)) {
            request = null
            activeFlow = false
            resumeAfterReconnect = false
            outcome = null
            phase = NiuVehicleAuthPhase.DISCONNECTED
            record("授权会话已变化，未提交请求")
            return false
        }
        val accepted = runCatching {
            bound.submit(started) { response -> onProviderReply(started, response) }
        }.getOrDefault(false)
        if (!accepted) {
            request = null
            activeFlow = false
            phase = NiuVehicleAuthPhase.UNAVAILABLE
            outcome = NiuVehicleAuthOutcome.Unavailable(
                "已授权车辆适配器拒绝提交请求。",
                NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER,
            )
            record("已授权车辆适配器拒绝提交请求")
        }
        return accepted
    }

    private fun onProviderReply(
        expected: NiuVehicleAuthRequest,
        response: NiuVehicleAuthResponse,
    ) {
        if (expected.origin != NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER) return
        val current = request
        if (!activeFlow || phase != NiuVehicleAuthPhase.REQUESTING ||
            current == null || current.origin != NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER ||
            current.attemptId != expected.attemptId ||
            current.runId != expected.runId || current.generation != expected.generation
        ) {
            record("已忽略迟到的授权应答")
            return
        }
        if (response.runId != current.runId ||
            response.attemptId != current.attemptId ||
            response.generation != current.generation
        ) {
            record("已忽略身份不匹配的授权应答")
            return
        }
        deliverAuthorized(current, response)
    }

    private fun deliverSimulation(response: NiuVehicleAuthResponse): Boolean = when (response) {
        is NiuVehicleAuthResponse.SimulatedAccepted -> {
            request = null
            activeFlow = false
            phase = NiuVehicleAuthPhase.OFFLINE_ACCEPTED
            outcome = NiuVehicleAuthOutcome.SimulatedAccepted(generation, attempt)
            record("离线模拟应答已接受（不代表真实授权）")
            true
        }
        is NiuVehicleAuthResponse.Rejected -> {
            request = null
            activeFlow = false
            phase = NiuVehicleAuthPhase.REJECTED
            outcome = NiuVehicleAuthOutcome.Rejected(
                NiuVehicleAuthOrigin.OFFLINE_SIMULATION,
                generation,
                attempt,
            )
            record("离线模拟车辆拒绝（终态）")
            true
        }
        is NiuVehicleAuthResponse.TransientFailure -> {
            handleTransientFailure()
            true
        }
        is NiuVehicleAuthResponse.Accepted -> {
            record("已忽略非离线模拟应答")
            false
        }
    }

    private fun deliverAuthorized(
        current: NiuVehicleAuthRequest,
        response: NiuVehicleAuthResponse,
    ): Boolean = when (response) {
        is NiuVehicleAuthResponse.Accepted -> {
            val bound = provider
            if (bound == null || !bound.fullyAuthorizedFor(current.generation)) {
                request = null
                activeFlow = false
                resumeAfterReconnect = false
                outcome = null
                phase = NiuVehicleAuthPhase.DISCONNECTED
                record("授权会话未通过独立授权校验，应答已丢弃")
                false
            } else {
                request = null
                activeFlow = false
                phase = NiuVehicleAuthPhase.LIVE_AUTHORIZED
                outcome = NiuVehicleAuthOutcome.LiveAuthorized(generation, attempt)
                record("已授权适配器报告成功")
                true
            }
        }
        is NiuVehicleAuthResponse.Rejected -> {
            request = null
            activeFlow = false
            phase = NiuVehicleAuthPhase.REJECTED
            outcome = NiuVehicleAuthOutcome.Rejected(
                NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER,
                generation,
                attempt,
            )
            record("已授权适配器报告拒绝（终态）")
            true
        }
        is NiuVehicleAuthResponse.TransientFailure -> {
            handleTransientFailure()
            true
        }
        is NiuVehicleAuthResponse.SimulatedAccepted -> {
            record("已忽略离线模拟应答")
            false
        }
    }

    private fun processDue() {
        var guard = 0
        val limit = maxAttempts * 2 + 2
        while (activeFlow && guard < limit) {
            guard += 1
            when (phase) {
                NiuVehicleAuthPhase.REQUESTING -> {
                    if (nowMillis < attemptDeadlineMillis) return
                    timeoutAttempt()
                }
                NiuVehicleAuthPhase.WAITING_RETRY -> {
                    if (nowMillis < retryAtMillis) return
                    val started = startAttempt()
                    if (started.origin == NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER) {
                        submitAuthorized(started)
                    }
                }
                else -> return
            }
        }
    }

    private fun timeoutAttempt() {
        val timedOut = request
        request = null
        if (timedOut != null && timedOut.origin == NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER) {
            runCatching { provider?.cancel(timedOut) }
        }
        if (attempt < maxAttempts) {
            val delay = backoffDelay(attempt)
            retryAtMillis = safeAdd(nowMillis, delay)
            phase = NiuVehicleAuthPhase.WAITING_RETRY
            record("第 $attempt 次尝试超时，$delay ms 后重试")
        } else {
            activeFlow = false
            phase = NiuVehicleAuthPhase.TIMED_OUT
            outcome = NiuVehicleAuthOutcome.TimedOut(
                origin ?: NiuVehicleAuthOrigin.OFFLINE_SIMULATION,
                generation,
                attempt,
            )
            record("第 $attempt 次尝试超时，重试次数已耗尽")
        }
    }

    private fun handleTransientFailure() {
        request = null
        if (attempt < maxAttempts) {
            val delay = backoffDelay(attempt)
            retryAtMillis = safeAdd(nowMillis, delay)
            phase = NiuVehicleAuthPhase.WAITING_RETRY
            record("临时失败，$delay ms 后重试")
        } else {
            activeFlow = false
            phase = NiuVehicleAuthPhase.RETRY_EXHAUSTED
            outcome = NiuVehicleAuthOutcome.RetryExhausted(
                origin ?: NiuVehicleAuthOrigin.OFFLINE_SIMULATION,
                generation,
                attempt,
            )
            record("临时失败，重试次数已耗尽")
        }
    }

    private fun backoffDelay(failedAttempt: Int): Long {
        val shift = (failedAttempt - 1).coerceIn(0, 20)
        val multiplier = 1L shl shift
        if (backoffBaseMillis > Long.MAX_VALUE / multiplier) return Long.MAX_VALUE
        return (backoffBaseMillis * multiplier).coerceAtLeast(1L)
    }

    private fun record(reason: String) {
        traceCounter += 1L
        trace += NiuVehicleAuthTrace(
            sequence = traceCounter,
            elapsedMillis = nowMillis,
            phase = phase,
            attempt = attempt,
            origin = origin ?: NiuVehicleAuthOrigin.OFFLINE_SIMULATION,
            reason = reason,
        )
        while (trace.size > NIU_VEHICLE_AUTH_TRACE_LIMIT) trace.removeAt(0)
    }

    private fun safeAdd(left: Long, right: Long): Long =
        if (Long.MAX_VALUE - left < right) Long.MAX_VALUE else left + right
}

internal enum class NiuVehicleAuthScenario(val title: String) {
    SIMULATED_SUCCESS("模拟成功"),
    REJECTED("车辆拒绝"),
    TRANSIENT_THEN_SUCCESS("临时失败后重试成功"),
    TIMEOUT_EXHAUSTED("连续超时耗尽"),
    DISCONNECT_RECONNECT_STALE("断开重连（丢弃过期应答）"),
}

internal fun NiuVehicleAuthRequest.simulatedAccepted(): NiuVehicleAuthResponse.SimulatedAccepted =
    NiuVehicleAuthResponse.SimulatedAccepted(runId, attemptId, generation)

internal fun NiuVehicleAuthRequest.simulatedRejected(): NiuVehicleAuthResponse.Rejected =
    NiuVehicleAuthResponse.Rejected(runId, attemptId, generation)

internal fun NiuVehicleAuthRequest.simulatedTransientFailure(): NiuVehicleAuthResponse.TransientFailure =
    NiuVehicleAuthResponse.TransientFailure(runId, attemptId, generation)

/**
 * Instant deterministic playback over the same engine. It only produces simulation-labelled
 * responses; it never scans, connects, authorizes or touches a vehicle.
 */
internal object NiuVehicleAuthSimulator {
    fun play(
        scenario: NiuVehicleAuthScenario,
        engine: NiuVehicleAuthEngine = NiuVehicleAuthEngine(),
    ): NiuVehicleAuthSnapshot {
        engine.resetSimulation()
        when (scenario) {
            NiuVehicleAuthScenario.SIMULATED_SUCCESS -> {
                val started = engine.startSimulation(1L) ?: return engine.snapshot()
                engine.deliver(started.simulatedAccepted())
            }
            NiuVehicleAuthScenario.REJECTED -> {
                val started = engine.startSimulation(1L) ?: return engine.snapshot()
                engine.deliver(started.simulatedRejected())
            }
            NiuVehicleAuthScenario.TRANSIENT_THEN_SUCCESS -> {
                val started = engine.startSimulation(1L) ?: return engine.snapshot()
                engine.deliver(started.simulatedTransientFailure())
                engine.advanceToNextDeadline()
                engine.activeRequest?.let { engine.deliver(it.simulatedAccepted()) }
            }
            NiuVehicleAuthScenario.TIMEOUT_EXHAUSTED -> {
                engine.startSimulation(1L) ?: return engine.snapshot()
                var guard = 0
                while (engine.snapshot().activeFlow && guard < NIU_VEHICLE_AUTH_SCENARIO_GUARD) {
                    guard += 1
                    engine.advanceToNextDeadline()
                }
            }
            NiuVehicleAuthScenario.DISCONNECT_RECONNECT_STALE -> {
                val stale = engine.startSimulation(1L) ?: return engine.snapshot()
                engine.onDisconnected()
                engine.onReconnected(2L)
                engine.deliver(stale.simulatedAccepted())
                engine.activeRequest?.let { engine.deliver(it.simulatedAccepted()) }
            }
        }
        return engine.snapshot()
    }
}
