package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuWheelTest {
    private class Session(private var ready: Boolean = true) : NiuAuthorizedWheelSession {
        var stopped = false
        override fun isReady(): Boolean = ready
        override fun stop() { stopped = true }
    }

    @Test fun onlyRotationOneAndTwoMapToDirections() {
        assertEquals(NiuWheelDirection.ZOOM_OUT, NiuWheelDirection.fromDbAppCmd(1))
        assertEquals(NiuWheelDirection.ZOOM_IN, NiuWheelDirection.fromDbAppCmd(2))
        for (raw in listOf(0, 3, 4, 9, -1)) assertNull(NiuWheelDirection.fromDbAppCmd(raw))
    }

    @Test fun disabledOptInNeverMovesTheZoom() {
        val integration = NiuWheelIntegration(NiuWheelZoomState(enabled = false))
        integration.bindSession(Session())
        val result = integration.submit(2)
        assertEquals(NiuWheelOutcome.DISABLED, result.outcome)
        assertEquals(1f, integration.scale, 0.0001f)
        assertEquals(1, integration.disabledEvents)
    }

    @Test fun noBoundSessionIsDistinctFromRotating() {
        val integration = NiuWheelIntegration(NiuWheelZoomState(enabled = true))
        val result = integration.submit(2)
        assertEquals(NiuWheelOutcome.NOT_BOUND, result.outcome)
        assertEquals(1f, integration.scale, 0.0001f)
        assertEquals(1, integration.unboundEvents)
        assertTrue(result.message.contains("未绑定"))
    }

    @Test fun unreadySessionIsRejectedWithoutChangingScale() {
        val integration = NiuWheelIntegration(NiuWheelZoomState(enabled = true))
        integration.bindSession(Session(ready = false))
        val result = integration.submit(2)
        assertEquals(NiuWheelOutcome.NOT_READY, result.outcome)
        assertEquals(1f, integration.scale, 0.0001f)
        assertEquals(1, integration.notReadyEvents)
    }

    @Test fun readySessionAppliesBoundedCenterStepsAndClampsAtFullImage() {
        val integration = NiuWheelIntegration(NiuWheelZoomState(enabled = true))
        integration.bindSession(Session())
        assertTrue(integration.submit(2).changed)
        assertEquals(1.25f, integration.scale, 0.0001f)
        integration.submit(2)
        integration.submit(2)
        integration.submit(2)
        assertEquals(2f, integration.scale, 0.0001f)
        val atMax = integration.submit(2)
        assertEquals(NiuWheelOutcome.APPLIED, atMax.outcome)
        assertFalse(atMax.changed)
        integration.submit(1)
        assertEquals(1.75f, integration.scale, 0.0001f)
        integration.submit(1)
        integration.submit(1)
        integration.submit(1)
        assertEquals(1f, integration.scale, 0.0001f)
        val atFull = integration.submit(1)
        assertFalse(atFull.changed)
    }

    @Test fun invertSwapsDirectionsAndLocalTestNeedsNoSession() {
        val integration = NiuWheelIntegration(NiuWheelZoomState(enabled = true, inverted = true))
        val local = integration.submit(1, NiuWheelSource.LOCAL_TEST)
        assertEquals(NiuWheelOutcome.APPLIED, local.outcome)
        assertEquals(1.25f, integration.scale, 0.0001f)
        integration.submit(2, NiuWheelSource.LOCAL_TEST)
        assertEquals(1f, integration.scale, 0.0001f)
        assertEquals(2, integration.acceptedEvents)
    }

    @Test fun unknownCommandIsIgnoredEvenWhenBoundAndEnabled() {
        val integration = NiuWheelIntegration(NiuWheelZoomState(enabled = true))
        integration.bindSession(Session())
        val result = integration.submit(7)
        assertEquals(NiuWheelOutcome.IGNORED_COMMAND, result.outcome)
        assertEquals(1, integration.ignoredCommands)
        assertEquals(1f, integration.scale, 0.0001f)
    }

    @Test fun stopClearsBindingResetsScaleAndStopsSession() {
        val session = Session()
        val integration = NiuWheelIntegration(NiuWheelZoomState(enabled = true))
        integration.bindSession(session)
        integration.submit(2)
        integration.stop()
        assertFalse(integration.bound)
        assertEquals(1f, integration.scale, 0.0001f)
        assertTrue(session.stopped)
    }
}
