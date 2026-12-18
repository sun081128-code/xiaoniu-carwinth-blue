package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NiuVehicleAuthTest {
    private class FakeProvider(
        var authorized: Boolean = true,
        var activeGeneration: Long = 5L,
        var acceptSubmit: Boolean = true,
        var readyForHandshake: Boolean = false,
    ) : NiuVehicleAuthProvider, NiuVehicleAuthReadiness {
        var submits = 0
        var cancels = 0
        var lastRequest: NiuVehicleAuthRequest? = null
        var cancelCallback: (() -> Unit)? = null
        private var callback: ((NiuVehicleAuthResponse) -> Unit)? = null

        override fun isAuthorized(): Boolean = authorized
        override fun generation(): Long = activeGeneration
        override fun readyToAuthenticate(generation: Long): Boolean =
            readyForHandshake && !authorized && generation == activeGeneration
        override fun submit(
            request: NiuVehicleAuthRequest,
            onResponse: (NiuVehicleAuthResponse) -> Unit,
        ): Boolean {
            submits += 1
            lastRequest = request
            callback = onResponse
            return acceptSubmit
        }

        override fun cancel(request: NiuVehicleAuthRequest) {
            cancels += 1
            cancelCallback?.invoke()
        }

        fun emit(response: NiuVehicleAuthResponse) {
            callback?.invoke(response)
        }
    }

    private fun NiuVehicleAuthRequest.accepted(): NiuVehicleAuthResponse.Accepted =
        NiuVehicleAuthResponse.Accepted(runId, attemptId, generation)

    @Test
    fun simulatedSuccessIsOfflineOnlyAndNeverSubmitsLiveRequest() {
        val provider = FakeProvider()
        val engine = NiuVehicleAuthEngine(provider)
        val result = NiuVehicleAuthSimulator.play(NiuVehicleAuthScenario.SIMULATED_SUCCESS, engine)
        assertEquals(NiuVehicleAuthPhase.OFFLINE_ACCEPTED, result.phase)
        val outcome = result.outcome
        assertTrue(outcome is NiuVehicleAuthOutcome.SimulatedAccepted)
        assertTrue(outcome!!.simulated)
        assertFalse(outcome is NiuVehicleAuthOutcome.LiveAuthorized)
        assertEquals(1, outcome.attempt)
        assertEquals(0, provider.submits)
        assertTrue(result.trace.all { it.origin == NiuVehicleAuthOrigin.OFFLINE_SIMULATION })
    }

    @Test
    fun rejectionIsTerminalAndDoesNotRetry() {
        val engine = NiuVehicleAuthEngine()
        val request = engine.startSimulation(1L)!!
        assertTrue(engine.deliver(request.simulatedRejected()))
        val rejected = engine.snapshot()
        assertEquals(NiuVehicleAuthPhase.REJECTED, rejected.phase)
        assertEquals(1, (rejected.outcome as NiuVehicleAuthOutcome.Rejected).attempt)
        assertFalse(rejected.activeFlow)
        val traceSize = rejected.trace.size
        engine.advance(60_000L)
        assertEquals(NiuVehicleAuthPhase.REJECTED, engine.snapshot().phase)
        assertEquals(traceSize, engine.snapshot().trace.size)
    }

    @Test
    fun transientFailureUsesBoundedExponentialBackoffThenSucceeds() {
        val engine = NiuVehicleAuthEngine()
        val first = engine.startSimulation(1L)!!
        assertTrue(engine.deliver(first.simulatedTransientFailure()))
        assertEquals(NiuVehicleAuthPhase.WAITING_RETRY, engine.snapshot().phase)
        assertEquals(1, engine.snapshot().attempt)

        engine.advance(NIU_VEHICLE_AUTH_BACKOFF_BASE_MILLIS - 1L)
        assertEquals(NiuVehicleAuthPhase.WAITING_RETRY, engine.snapshot().phase)
        engine.advance(1L)
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertEquals(2, engine.snapshot().attempt)

        val second = engine.activeRequest!!
        assertNotEquals(first.attemptId, second.attemptId)
        assertTrue(engine.deliver(second.simulatedAccepted()))
        val outcome = engine.snapshot().outcome as NiuVehicleAuthOutcome.SimulatedAccepted
        assertEquals(2, outcome.attempt)
        assertEquals(NiuVehicleAuthPhase.OFFLINE_ACCEPTED, engine.snapshot().phase)
    }

    @Test
    fun repeatedTimeoutsExhaustExactlyThreeAttempts() {
        val engine = NiuVehicleAuthEngine()
        val result = NiuVehicleAuthSimulator.play(NiuVehicleAuthScenario.TIMEOUT_EXHAUSTED, engine)
        assertEquals(NiuVehicleAuthPhase.TIMED_OUT, result.phase)
        val outcome = result.outcome as NiuVehicleAuthOutcome.TimedOut
        assertEquals(3, outcome.attempt)
        assertEquals(3, result.maxAttempts)
        assertFalse(result.activeFlow)
        assertEquals(3, result.trace.count { it.phase == NiuVehicleAuthPhase.REQUESTING })
        assertEquals(2, result.trace.count { it.reason.contains("后重试") })
        engine.advance(60_000L)
        assertEquals(NiuVehicleAuthPhase.TIMED_OUT, engine.snapshot().phase)
    }

    @Test
    fun disconnectReconnectRestartsActiveFlowAndDropsStaleReply() {
        val engine = NiuVehicleAuthEngine()
        val result = NiuVehicleAuthSimulator.play(
            NiuVehicleAuthScenario.DISCONNECT_RECONNECT_STALE,
            engine,
        )
        assertEquals(NiuVehicleAuthPhase.OFFLINE_ACCEPTED, result.phase)
        val outcome = result.outcome as NiuVehicleAuthOutcome.SimulatedAccepted
        assertEquals(2L, outcome.generation)
        assertEquals(1, outcome.attempt)
        assertTrue(result.trace.any { it.reason.contains("身份不匹配") })
        assertTrue(result.trace.any { it.reason.contains("连接已断开") })
    }

    @Test
    fun disconnectInvalidatesPriorResultAndDoesNotRestartCompletedFlow() {
        val engine = NiuVehicleAuthEngine()
        val request = engine.startSimulation(1L)!!
        assertTrue(engine.deliver(request.simulatedAccepted()))
        assertTrue(engine.snapshot().outcome is NiuVehicleAuthOutcome.SimulatedAccepted)

        engine.onDisconnected()
        assertNull(engine.snapshot().outcome)
        assertEquals(NiuVehicleAuthPhase.DISCONNECTED, engine.snapshot().phase)
        assertFalse(engine.snapshot().activeFlow)

        assertNull(engine.onReconnected(2L))
        assertEquals(NiuVehicleAuthPhase.IDLE, engine.snapshot().phase)
        assertNull(engine.snapshot().outcome)
    }

    @Test
    fun cancellationInvalidatesPendingWorkAndLateReply() {
        val engine = NiuVehicleAuthEngine()
        val request = engine.startSimulation(1L)!!
        assertTrue(engine.cancel())
        assertEquals(NiuVehicleAuthPhase.CANCELLED, engine.snapshot().phase)
        assertTrue(engine.snapshot().outcome is NiuVehicleAuthOutcome.Cancelled)
        assertFalse(engine.deliver(request.simulatedAccepted()))
        assertEquals(NiuVehicleAuthPhase.CANCELLED, engine.snapshot().phase)
        assertTrue(engine.snapshot().outcome is NiuVehicleAuthOutcome.Cancelled)
    }

    @Test
    fun missingProviderIsExplicitlyUnavailable() {
        val engine = NiuVehicleAuthEngine()
        assertNull(engine.startAuthorized(1L))
        val snapshot = engine.snapshot()
        assertEquals(NiuVehicleAuthPhase.UNAVAILABLE, snapshot.phase)
        val outcome = snapshot.outcome as NiuVehicleAuthOutcome.Unavailable
        assertTrue(outcome.reason.contains("未绑定"))
        assertEquals(0, snapshot.attempt)
        assertNull(engine.activeRequest)
    }

    @Test
    fun livePathRequiresAuthorizationAndMatchingGeneration() {
        val provider = FakeProvider(authorized = false)
        val engine = NiuVehicleAuthEngine(provider)
        assertNull(engine.startAuthorized(5L))
        assertEquals(NiuVehicleAuthPhase.UNAVAILABLE, engine.snapshot().phase)
        assertEquals(0, provider.submits)

        provider.authorized = true
        provider.activeGeneration = 6L
        assertNull(engine.startAuthorized(5L))
        assertEquals(NiuVehicleAuthPhase.UNAVAILABLE, engine.snapshot().phase)
        assertEquals(0, provider.submits)

        provider.activeGeneration = 5L
        val request = engine.startAuthorized(5L)
        assertNotNull(request)
        assertEquals(NiuVehicleAuthOrigin.AUTHORIZED_ADAPTER, request!!.origin)
        assertEquals(1, provider.submits)
        assertEquals(request.attemptId, provider.lastRequest!!.attemptId)
    }

    @Test
    fun readinessProviderStartsHandshakeButAcceptanceRequiresIndependentAuthorization() {
        val provider = FakeProvider(authorized = false, readyForHandshake = true)
        val engine = NiuVehicleAuthEngine(provider)
        val request = engine.startAuthorized(5L)
        assertNotNull(request)
        assertEquals(1, provider.submits)

        provider.emit(request!!.accepted())
        assertEquals(NiuVehicleAuthPhase.DISCONNECTED, engine.snapshot().phase)
        assertNull(engine.snapshot().outcome)

        val accepted = FakeProvider(authorized = false, readyForHandshake = true)
        val acceptedEngine = NiuVehicleAuthEngine(accepted)
        val acceptedRequest = acceptedEngine.startAuthorized(5L)!!
        accepted.authorized = true
        accepted.emit(acceptedRequest.accepted())
        assertTrue(acceptedEngine.snapshot().outcome is NiuVehicleAuthOutcome.LiveAuthorized)
    }

    @Test
    fun readinessProviderStillRequiresTheExactGeneration() {
        val provider = FakeProvider(authorized = false, readyForHandshake = true)
        val engine = NiuVehicleAuthEngine(provider)
        provider.activeGeneration = 6L
        assertNull(engine.startAuthorized(5L))
        assertEquals(NiuVehicleAuthPhase.UNAVAILABLE, engine.snapshot().phase)
        assertEquals(0, provider.submits)
    }

    @Test
    fun livePathIgnoresWrongIdentityWrongTypeAndDuplicates() {
        val provider = FakeProvider()
        val engine = NiuVehicleAuthEngine(provider)
        val request = engine.startAuthorized(5L)!!

        provider.emit(
            NiuVehicleAuthResponse.Accepted(request.runId + 1L, request.attemptId, request.generation),
        )
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertNull(engine.snapshot().outcome)

        provider.emit(
            NiuVehicleAuthResponse.Accepted(request.runId, request.attemptId, request.generation + 1L),
        )
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertNull(engine.snapshot().outcome)

        provider.emit(
            NiuVehicleAuthResponse.SimulatedAccepted(
                request.runId,
                request.attemptId,
                request.generation,
            ),
        )
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertNull(engine.snapshot().outcome)

        provider.emit(request.accepted())
        assertTrue(engine.snapshot().outcome is NiuVehicleAuthOutcome.LiveAuthorized)
        provider.emit(request.accepted())
        assertTrue(engine.snapshot().outcome is NiuVehicleAuthOutcome.LiveAuthorized)
        assertEquals(NiuVehicleAuthPhase.LIVE_AUTHORIZED, engine.snapshot().phase)
    }

    @Test
    fun liveSuccessRequiresProviderCallbackAndDirectDeliveryIsRejected() {
        val provider = FakeProvider()
        val engine = NiuVehicleAuthEngine(provider)
        val request = engine.startAuthorized(5L)!!
        assertFalse(engine.deliver(request.accepted()))
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertNull(engine.snapshot().outcome)

        provider.emit(request.accepted())
        assertTrue(engine.snapshot().outcome is NiuVehicleAuthOutcome.LiveAuthorized)
    }

    @Test
    fun retryResubmitRequiresFreshAuthorizationAndGeneration() {
        val generationProvider = FakeProvider()
        val generationEngine = NiuVehicleAuthEngine(generationProvider)
        val first = generationEngine.startAuthorized(5L)!!
        generationProvider.emit(
            NiuVehicleAuthResponse.TransientFailure(first.runId, first.attemptId, first.generation),
        )
        assertEquals(NiuVehicleAuthPhase.WAITING_RETRY, generationEngine.snapshot().phase)
        generationProvider.activeGeneration = 6L
        generationEngine.advanceToNextDeadline()
        assertEquals(1, generationProvider.submits)
        assertEquals(NiuVehicleAuthPhase.DISCONNECTED, generationEngine.snapshot().phase)
        assertNull(generationEngine.activeRequest)

        val authProvider = FakeProvider()
        val authEngine = NiuVehicleAuthEngine(authProvider)
        val second = authEngine.startAuthorized(5L)!!
        authProvider.emit(
            NiuVehicleAuthResponse.TransientFailure(second.runId, second.attemptId, second.generation),
        )
        authProvider.authorized = false
        authEngine.advanceToNextDeadline()
        assertEquals(1, authProvider.submits)
        assertEquals(NiuVehicleAuthPhase.DISCONNECTED, authEngine.snapshot().phase)
        assertNull(authEngine.activeRequest)
    }

    @Test
    fun cancelInvalidatesBeforeProviderCancelCallback() {
        val provider = FakeProvider()
        val engine = NiuVehicleAuthEngine(provider)
        val request = engine.startAuthorized(5L)!!
        provider.cancelCallback = { provider.emit(request.accepted()) }
        assertTrue(engine.cancel())
        assertEquals(NiuVehicleAuthPhase.CANCELLED, engine.snapshot().phase)
        assertTrue(engine.snapshot().outcome is NiuVehicleAuthOutcome.Cancelled)
        assertFalse(engine.snapshot().outcome is NiuVehicleAuthOutcome.LiveAuthorized)
        assertEquals(1, provider.cancels)
    }

    @Test
    fun disconnectInvalidatesBeforeProviderCancelCallback() {
        val provider = FakeProvider()
        val engine = NiuVehicleAuthEngine(provider)
        val request = engine.startAuthorized(5L)!!
        provider.cancelCallback = { provider.emit(request.accepted()) }
        engine.onDisconnected()
        assertEquals(NiuVehicleAuthPhase.DISCONNECTED, engine.snapshot().phase)
        assertNull(engine.snapshot().outcome)
        assertEquals(1, provider.cancels)
    }

    @Test
    fun cancelWhileDisconnectedPreventsReconnectRevival() {
        val engine = NiuVehicleAuthEngine()
        engine.startSimulation(1L)!!
        engine.onDisconnected()
        assertTrue(engine.cancel())
        assertEquals(NiuVehicleAuthPhase.CANCELLED, engine.snapshot().phase)
        assertNull(engine.onReconnected(2L))
        assertNull(engine.activeRequest)
        assertNotEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
    }

    @Test
    fun duplicateDisconnectPreservesResumeIntent() {
        val engine = NiuVehicleAuthEngine()
        engine.startSimulation(1L)!!
        engine.onDisconnected()
        engine.onDisconnected()
        val resumed = engine.onReconnected(2L)
        assertNotNull(resumed)
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertEquals(2L, resumed!!.generation)
    }

    @Test
    fun reconnectWithoutDisconnectKeepsInFlightRequest() {
        val engine = NiuVehicleAuthEngine()
        val request = engine.startSimulation(5L)!!
        assertNull(engine.onReconnected(6L))
        assertEquals(request.attemptId, engine.activeRequest!!.attemptId)
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertEquals(5L, engine.snapshot().generation)
        assertTrue(engine.deliver(request.simulatedAccepted()))
    }

    @Test
    fun defaultTimeoutAndBackoffMatchBoundedSchedule() {
        val engine = NiuVehicleAuthEngine()
        val first = engine.startSimulation(1L)!!
        engine.advance(NIU_VEHICLE_AUTH_TIMEOUT_MILLIS - 1L)
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        engine.advance(1L)
        assertEquals(NiuVehicleAuthPhase.WAITING_RETRY, engine.snapshot().phase)
        engine.advance(NIU_VEHICLE_AUTH_BACKOFF_BASE_MILLIS - 1L)
        assertEquals(NiuVehicleAuthPhase.WAITING_RETRY, engine.snapshot().phase)
        engine.advance(1L)
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertEquals(2, engine.snapshot().attempt)

        val second = engine.activeRequest!!
        assertNotEquals(first.attemptId, second.attemptId)
        engine.deliver(second.simulatedTransientFailure())
        engine.advance(NIU_VEHICLE_AUTH_BACKOFF_BASE_MILLIS * 2L - 1L)
        assertEquals(NiuVehicleAuthPhase.WAITING_RETRY, engine.snapshot().phase)
        engine.advance(1L)
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertEquals(3, engine.snapshot().attempt)
    }

    @Test
    fun maxAttemptsIsLimitedToOneThroughThree() {
        try {
            NiuVehicleAuthEngine(maxAttempts = 0)
            fail("maxAttempts=0 must be rejected")
        } catch (_: IllegalArgumentException) {
        }
        try {
            NiuVehicleAuthEngine(maxAttempts = 4)
            fail("maxAttempts=4 must be rejected")
        } catch (_: IllegalArgumentException) {
        }
        assertNotNull(NiuVehicleAuthEngine(maxAttempts = 3))
    }

    @Test
    fun selectingDifferentScenarioClearsVisiblePreviousResult() {
        val engine = NiuVehicleAuthEngine()
        var view = NiuVehicleAuthViewState(
            selected = NiuVehicleAuthScenario.SIMULATED_SUCCESS,
            snapshot = engine.snapshot(),
        )
        view = view.copy(
            snapshot = NiuVehicleAuthSimulator.play(NiuVehicleAuthScenario.SIMULATED_SUCCESS, engine),
        )
        assertTrue(view.snapshot.outcome is NiuVehicleAuthOutcome.SimulatedAccepted)

        view = niuVehicleAuthSelectScenario(
            engine,
            view,
            NiuVehicleAuthScenario.REJECTED,
        )
        assertEquals(NiuVehicleAuthScenario.REJECTED, view.selected)
        assertNull(view.snapshot.outcome)
        assertTrue(view.snapshot.trace.isEmpty())
        assertEquals(NiuVehicleAuthPhase.IDLE, view.snapshot.phase)
    }

    @Test
    fun changedProviderGenerationInvalidatesAuthorizedReply() {
        val provider = FakeProvider()
        val engine = NiuVehicleAuthEngine(provider)
        val request = engine.startAuthorized(5L)!!
        provider.activeGeneration = 6L
        provider.emit(request.accepted())
        assertEquals(NiuVehicleAuthPhase.DISCONNECTED, engine.snapshot().phase)
        assertNull(engine.snapshot().outcome)
    }

    @Test
    fun staleAttemptReplyIsIgnoredAfterRetry() {
        val engine = NiuVehicleAuthEngine()
        val first = engine.startSimulation(1L)!!
        engine.deliver(first.simulatedTransientFailure())
        engine.advanceToNextDeadline()
        val second = engine.activeRequest!!
        assertNotEquals(first.attemptId, second.attemptId)

        assertFalse(engine.deliver(first.simulatedAccepted()))
        assertEquals(NiuVehicleAuthPhase.REQUESTING, engine.snapshot().phase)
        assertNull(engine.snapshot().outcome)

        assertTrue(engine.deliver(second.simulatedAccepted()))
        assertEquals(NiuVehicleAuthPhase.OFFLINE_ACCEPTED, engine.snapshot().phase)
    }

    @Test
    fun resetClearsSimulationOnly() {
        val simulation = NiuVehicleAuthEngine()
        NiuVehicleAuthSimulator.play(NiuVehicleAuthScenario.SIMULATED_SUCCESS, simulation)
        assertTrue(simulation.resetSimulation())
        assertEquals(NiuVehicleAuthPhase.IDLE, simulation.snapshot().phase)
        assertNull(simulation.snapshot().outcome)
        assertTrue(simulation.snapshot().trace.isEmpty())

        val provider = FakeProvider()
        val live = NiuVehicleAuthEngine(provider)
        val request = live.startAuthorized(5L)!!
        provider.emit(request.accepted())
        assertFalse(live.resetSimulation())
        assertTrue(live.snapshot().outcome is NiuVehicleAuthOutcome.LiveAuthorized)
        assertEquals(NiuVehicleAuthPhase.LIVE_AUTHORIZED, live.snapshot().phase)
        assertNull(live.startSimulation(1L))
        assertTrue(live.snapshot().outcome is NiuVehicleAuthOutcome.LiveAuthorized)
    }

    @Test
    fun offlineLogLinesCarryOnlySanitizedStateAttemptAndReason() {
        val engine = NiuVehicleAuthEngine()
        val result = NiuVehicleAuthSimulator.play(NiuVehicleAuthScenario.SIMULATED_SUCCESS, engine)
        val lines = result.trace.map { it.toLogLine() }
        assertTrue(lines.isNotEmpty())
        lines.forEach { line ->
            assertTrue(line.startsWith("车辆认证（离线模拟）："))
            assertTrue(line.contains("state="))
            assertTrue(line.contains("attempt="))
            assertTrue(line.contains("reason="))
        }
        val joined = lines.joinToString("\n")
        assertFalse(joined.contains("runId"))
        assertFalse(joined.contains("attemptId"))
        assertFalse(joined.contains("payload", ignoreCase = true))
        assertFalse(joined.contains("exception", ignoreCase = true))
    }
}
