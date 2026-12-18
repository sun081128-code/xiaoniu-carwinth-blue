package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuBleStreamTest {
    private class Clock(var now: Long = 0L)

    private class FakeProvider(
        var generation: Long = 7L,
        var authorized: Boolean = true,
        var connection: NiuStreamConnectionState = NiuStreamConnectionState.CONNECTED,
        var navigation: NiuStreamNavigationState = NiuStreamNavigationState.AVAILABLE,
        var transport: Boolean = true,
        var requestAccepted: Boolean = true,
    ) : NiuStreamAuthorizedProvider {
        var lastAttempt = 0L
        var pendingReply: ((NiuStreamRateSyncReply) -> Unit)? = null

        override fun isAuthorized(): Boolean = authorized

        override fun generation(): Long = generation

        override fun connectionState(): NiuStreamConnectionState = connection

        override fun navigationState(): NiuStreamNavigationState = navigation

        override fun isTransportReady(): Boolean = transport

        override fun requestRateSync(
            attempt: Long,
            onReply: (NiuStreamRateSyncReply) -> Unit,
        ): Boolean {
            lastAttempt = attempt
            pendingReply = onReply
            return requestAccepted
        }

        fun send(
            accepted: Boolean = true,
            attempt: Long = lastAttempt,
            generation: Long = this.generation,
        ) {
            pendingReply?.invoke(NiuStreamRateSyncReply(generation, attempt, accepted))
        }
    }

    private fun reply(provider: FakeProvider, attempt: Long, accepted: Boolean = true) =
        NiuStreamRateSyncReply(provider.generation, attempt, accepted)

    private fun coordinator(provider: FakeProvider, clock: Clock) =
        NiuStreamCapabilityCoordinator(provider, nowMillis = { clock.now })

    @Test fun missingProviderIsAbsentAndCannotStartSync() {
        val coordinator = NiuStreamCapabilityCoordinator(null)
        assertEquals(NiuStreamLiveState.ABSENT, coordinator.liveState())
        assertFalse(coordinator.startSync())
        assertEquals(NiuStreamSyncPhase.IDLE, coordinator.syncPhase)
    }

    @Test fun staleGenerationIsDistinctAndCannotStartSync() {
        val provider = FakeProvider(generation = 8L)
        val coordinator = NiuStreamCapabilityCoordinator(
            provider,
            boundGeneration = 7L,
            nowMillis = { 10L },
        )
        assertEquals(NiuStreamLiveState.STALE_GENERATION, coordinator.liveState())
        assertFalse(coordinator.startSync())
        assertEquals(NiuStreamSyncPhase.IDLE, coordinator.tick())
    }

    @Test fun gatingDistinguishesBusyUnsupportedUnknownTransportAndDisconnect() {
        val provider = FakeProvider()
        val clock = Clock()
        val coordinator = coordinator(provider, clock)

        provider.navigation = NiuStreamNavigationState.BUSY
        assertEquals(NiuStreamLiveState.NAVIGATION_BUSY, coordinator.liveState())
        assertFalse(coordinator.startSync())

        provider.navigation = NiuStreamNavigationState.UNSUPPORTED
        assertEquals(NiuStreamLiveState.UNSUPPORTED, coordinator.liveState())

        provider.navigation = NiuStreamNavigationState.UNKNOWN
        assertEquals(NiuStreamLiveState.UNKNOWN, coordinator.liveState())

        provider.navigation = NiuStreamNavigationState.UNAVAILABLE
        assertEquals(NiuStreamLiveState.NAVIGATION_UNAVAILABLE, coordinator.liveState())

        provider.navigation = NiuStreamNavigationState.AVAILABLE
        provider.transport = false
        assertEquals(NiuStreamLiveState.TRANSPORT_NOT_READY, coordinator.liveState())

        provider.transport = true
        assertEquals(NiuStreamLiveState.RATE_NOT_READY, coordinator.liveState())

        provider.connection = NiuStreamConnectionState.DISCONNECTED
        assertEquals(NiuStreamLiveState.DISCONNECTED, coordinator.liveState())

        provider.connection = NiuStreamConnectionState.CONNECTED
        provider.authorized = false
        assertEquals(NiuStreamLiveState.DISCONNECTED, coordinator.liveState())
    }

    @Test fun confirmedProviderCallbackIsRequiredBeforeLiveReadiness() {
        val provider = FakeProvider()
        val clock = Clock(1_000L)
        val coordinator = coordinator(provider, clock)

        assertEquals(NiuStreamLiveState.RATE_NOT_READY, coordinator.liveState())
        assertTrue(coordinator.startSync())
        assertEquals(NiuStreamSyncPhase.PENDING, coordinator.syncPhase)
        assertFalse(coordinator.startSync())
        assertEquals(1L, provider.lastAttempt)

        provider.send(accepted = true)
        assertEquals(NiuStreamSyncPhase.CONFIRMED, coordinator.syncPhase)
        assertEquals(NiuStreamLiveState.READY, coordinator.liveState())
        assertFalse(coordinator.onReply(reply(provider, 1L)))
        assertEquals(NiuStreamSyncPhase.CONFIRMED, coordinator.syncPhase)
    }

    @Test fun staleAndWrongGenerationRepliesAreRejected() {
        val provider = FakeProvider()
        val clock = Clock()
        val coordinator = coordinator(provider, clock)
        assertTrue(coordinator.startSync())

        assertFalse(coordinator.onReply(NiuStreamRateSyncReply(99L, 1L, true)))
        assertFalse(coordinator.onReply(reply(provider, 9L)))
        assertEquals(NiuStreamSyncPhase.PENDING, coordinator.syncPhase)

        provider.send(accepted = true, attempt = 1L)
        assertEquals(NiuStreamSyncPhase.CONFIRMED, coordinator.syncPhase)
    }

    @Test fun timeoutRetryRejectsOldProviderCallbackEvenSameGeneration() {
        val provider = FakeProvider()
        val clock = Clock(1_000L)
        val coordinator = coordinator(provider, clock)

        assertTrue(coordinator.startSync())
        val firstCallback = provider.pendingReply!!
        clock.now = 5_999L
        assertEquals(NiuStreamSyncPhase.PENDING, coordinator.tick())
        clock.now = 6_000L
        assertEquals(NiuStreamSyncPhase.TIMED_OUT, coordinator.tick())
        assertEquals(NiuStreamLiveState.RATE_NOT_READY, coordinator.liveState())

        clock.now = 7_000L
        assertTrue(coordinator.startSync())
        val secondCallback = provider.pendingReply!!
        assertEquals(2L, provider.lastAttempt)

        firstCallback(reply(provider, 1L))
        assertEquals(NiuStreamSyncPhase.PENDING, coordinator.syncPhase)

        secondCallback(reply(provider, 2L))
        assertEquals(NiuStreamSyncPhase.CONFIRMED, coordinator.syncPhase)
    }

    @Test fun expiredReplyIsRejectedWithoutPollingAtExactDeadline() {
        val provider = FakeProvider()
        val clock = Clock(1_000L)
        val coordinator = coordinator(provider, clock)
        assertTrue(coordinator.startSync())

        clock.now = 6_000L
        provider.send(accepted = true)
        assertEquals(NiuStreamSyncPhase.TIMED_OUT, coordinator.syncPhase)
        assertEquals(NiuStreamLiveState.RATE_NOT_READY, coordinator.liveState())
    }

    @Test fun rejectionFailsAndUserRetryStartsNewAttempt() {
        val provider = FakeProvider(requestAccepted = false)
        val clock = Clock()
        val coordinator = coordinator(provider, clock)

        assertFalse(coordinator.startSync())
        assertEquals(NiuStreamSyncPhase.FAILED, coordinator.syncPhase)

        provider.requestAccepted = true
        assertTrue(coordinator.retrySync())
        assertEquals(NiuStreamSyncPhase.PENDING, coordinator.syncPhase)
        assertEquals(2L, provider.lastAttempt)
    }

    @Test fun disconnectInvalidatesPendingAndRejectsLateCallback() {
        val provider = FakeProvider()
        val clock = Clock()
        val coordinator = coordinator(provider, clock)
        assertTrue(coordinator.startSync())
        val callback = provider.pendingReply!!

        provider.connection = NiuStreamConnectionState.DISCONNECTED
        clock.now = 200L
        assertEquals(NiuStreamSyncPhase.INVALIDATED, coordinator.tick())
        callback(reply(provider, 1L))
        assertEquals(NiuStreamSyncPhase.INVALIDATED, coordinator.syncPhase)
    }

    @Test fun generationChangeInvalidatesConfirmedSync() {
        val provider = FakeProvider()
        val clock = Clock()
        val coordinator = coordinator(provider, clock)
        assertTrue(coordinator.startSync())
        provider.send(accepted = true)
        assertEquals(NiuStreamLiveState.READY, coordinator.liveState())

        provider.generation = 8L
        assertEquals(NiuStreamLiveState.STALE_GENERATION, coordinator.liveState())
        assertEquals(NiuStreamSyncPhase.INVALIDATED, coordinator.tick())
    }

    @Test fun latestOnlyQueueKeepsOneInFlightAndOnePending() {
        var now = 0L
        val engine = NiuStreamEngine<Int> { now }
        val generation = engine.start()

        val first = engine.offer(1, generation)!!
        assertNull(engine.offer(2, generation))
        assertNull(engine.offer(3, generation))
        assertEquals(3L, engine.metrics().captured)
        assertEquals(1L, engine.metrics().dropped)

        now = 10L
        val next = engine.complete(first, true)!!
        assertEquals(3, next.frame.payload)
        assertEquals(1L, engine.metrics().accepted)

        assertNull(engine.complete(first, true))
        assertNull(engine.complete(next, true))
        val metrics = engine.metrics()
        assertEquals(2L, metrics.accepted)
        assertEquals(0L, metrics.failed)
        assertEquals(1L, metrics.dropped)
        assertEquals(3L, metrics.captured)
    }

    @Test fun stopRestartRejectsStaleOfferAndLateCompletion() {
        var now = 1_000L
        val engine = NiuStreamEngine<Int> { now }
        val firstGeneration = engine.start()

        val first = engine.offer(1, firstGeneration)!!
        now = 1_100L
        engine.complete(first, true)

        val late = engine.offer(2, firstGeneration)!!
        now = 1_200L
        assertTrue(engine.stop())
        val frozen = engine.metrics()
        assertEquals(1L, frozen.accepted)
        assertEquals(1L, frozen.dropped)
        assertEquals(200L, frozen.elapsedMillis)

        now = 5_000L
        assertEquals(200L, engine.metrics().elapsedMillis)

        now = 6_000L
        val secondGeneration = engine.start()
        assertNotEquals(firstGeneration, secondGeneration)
        assertNull(engine.offer(9, firstGeneration))
        assertEquals(0L, engine.metrics().captured)
        assertNull(engine.complete(late, true))

        val fresh = engine.offer(3, secondGeneration)!!
        now = 6_100L
        assertNull(engine.complete(fresh, true))
        assertEquals(1L, engine.metrics().accepted)

        engine.resetMetrics()
        assertEquals(1L, engine.metrics().accepted)
        engine.stop()
        engine.resetMetrics()
        assertEquals(0L, engine.metrics().captured)
        assertEquals(0L, engine.metrics().elapsedMillis)
    }

    @Test fun metricsComputeSuccessPercentLatencyAndSuccessfulFps() {
        var now = 0L
        val engine = NiuStreamEngine<Int> { now }
        val generation = engine.start()

        val first = engine.offer(1, generation)!!
        now = 100L
        assertNull(engine.complete(first, true))

        now = 200L
        val second = engine.offer(2, generation)!!
        now = 400L
        assertNull(engine.complete(second, false))

        val metrics = engine.metrics()
        assertEquals(1L, metrics.accepted)
        assertEquals(1L, metrics.failed)
        assertEquals(50, metrics.successPercent)
        assertEquals(150L, metrics.meanLatencyMillis)
        assertEquals(2.5, metrics.successfulFps, 0.001)
        assertEquals(400L, metrics.elapsedMillis)
    }

    @Test fun localSimulatorUsesMonotonicElapsedAndNeverGrantsLiveReadiness() {
        val live = NiuStreamCapabilityCoordinator(null)

        val success = NiuStreamLocalSyncSimulator(NiuStreamLocalSyncScenario.SUCCESS)
        success.start(1_000L)
        assertEquals(NiuStreamSyncPhase.PENDING, success.tick(1_200L))
        assertEquals(NiuStreamSyncPhase.CONFIRMED, success.tick(1_600L))
        assertEquals(600L, success.elapsedMillis(1_600L))
        assertEquals(NiuStreamLiveState.ABSENT, live.liveState())

        val timeout = NiuStreamLocalSyncSimulator(NiuStreamLocalSyncScenario.TIMEOUT)
        timeout.start(0L)
        assertEquals(NiuStreamSyncPhase.PENDING, timeout.tick(4_999L))
        assertEquals(NiuStreamSyncPhase.TIMED_OUT, timeout.tick(5_000L))
        assertEquals(NiuStreamLiveState.ABSENT, live.liveState())

        timeout.reset()
        assertEquals(NiuStreamSyncPhase.IDLE, timeout.phase)
    }
}
