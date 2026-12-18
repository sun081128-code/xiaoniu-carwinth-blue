package com.example.carwithin

import android.Manifest
import android.net.wifi.WifiManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuTempHotspotTest {
    private val validCredentials = NiuLocalHotspotCredentials("Temp AP", "test-pass-1", true)

    private class FakeBackend : NiuLocalHotspotBackend {
        var starts = 0
        var callback: NiuLocalHotspotBackend.Callback? = null
        val closed = mutableListOf<Any>()
        var startError: Exception? = null

        override fun start(callback: NiuLocalHotspotBackend.Callback) {
            starts++
            this.callback = callback
            startError?.let { throw it }
        }

        override fun close(reservation: Any) {
            closed += reservation
        }

        override fun exceptionMessage(error: Exception) = "degraded:${error.javaClass.simpleName}"

        fun started(
            reservation: Any = "reservation",
            credentials: NiuLocalHotspotCredentials? = NiuLocalHotspotCredentials("Temp AP", "test-pass-1", true),
        ) {
            callback!!.onStarted(reservation, credentials)
        }

        fun failed(message: String) {
            callback!!.onFailed(message)
        }

        fun systemStopped() {
            callback!!.onSystemStopped()
        }
    }

    private class FakeScheduler : NiuLocalHotspotScheduler {
        class Task(val delay: Long, val action: () -> Unit) {
            var cancelled = false
        }

        val tasks = mutableListOf<Task>()

        override fun postDelayed(delayMs: Long, action: () -> Unit): () -> Unit {
            val task = Task(delayMs, action)
            tasks += task
            return { task.cancelled = true }
        }

        fun active() = tasks.filter { !it.cancelled }

        fun runActive() {
            active().forEach {
                it.cancelled = true
                it.action()
            }
        }
    }

    @Test fun permissionsAndLocationPreflightMatchAndroidVersions() {
        for (sdk in listOf(26, 29, 30, 32)) {
            assertEquals(
                listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                niuLocalHotspotRequiredPermissions(sdk),
            )
            assertEquals(
                NiuLocalHotspotPreflight.READY,
                niuLocalHotspotPreflight(sdk, hasWifi = true, hasPermission = true, locationEnabled = true),
            )
            assertEquals(
                NiuLocalHotspotPreflight.NEED_PERMISSION,
                niuLocalHotspotPreflight(sdk, hasWifi = true, hasPermission = false, locationEnabled = true),
            )
            assertEquals(
                NiuLocalHotspotPreflight.LOCATION_DISABLED,
                niuLocalHotspotPreflight(sdk, hasWifi = true, hasPermission = true, locationEnabled = false),
            )
        }
        for (sdk in listOf(33, 34, 36)) {
            assertEquals(listOf(Manifest.permission.NEARBY_WIFI_DEVICES), niuLocalHotspotRequiredPermissions(sdk))
            assertEquals(
                NiuLocalHotspotPreflight.READY,
                niuLocalHotspotPreflight(sdk, hasWifi = true, hasPermission = true, locationEnabled = false),
            )
            assertEquals(
                NiuLocalHotspotPreflight.NEED_PERMISSION,
                niuLocalHotspotPreflight(sdk, hasWifi = true, hasPermission = false, locationEnabled = true),
            )
        }
        assertEquals(
            NiuLocalHotspotPreflight.UNSUPPORTED,
            niuLocalHotspotPreflight(29, hasWifi = false, hasPermission = true, locationEnabled = true),
        )
        assertEquals(
            NiuLocalHotspotPreflight.UNSUPPORTED,
            niuLocalHotspotPreflight(25, hasWifi = true, hasPermission = true, locationEnabled = true),
        )
    }

    @Test fun onlyValidSystemWpa2CredentialsBecomeRedactedProfiles() {
        val profile = niuLocalHotspotProfile(validCredentials)!!
        assertEquals("Temp AP", profile.name)
        assertEquals("test-pass-1", profile.password)
        assertFalse(profile.toString().contains("test-pass-1"))
        assertFalse(validCredentials.toString().contains("test-pass-1"))
        assertFalse(validCredentials.toString().contains("Temp AP"))

        val quoted = niuLocalHotspotProfile(NiuLocalHotspotCredentials("\"Temp AP\"", "\"test-pass-1\"", true))!!
        assertEquals("Temp AP", quoted.name)
        assertEquals("test-pass-1", quoted.password)

        assertNull(niuLocalHotspotProfile(null))
        assertNull(niuLocalHotspotProfile(validCredentials.copy(wpa2Psk = false)))
        assertNull(niuLocalHotspotProfile(validCredentials.copy(preSharedKey = "")))
        assertNull(niuLocalHotspotProfile(validCredentials.copy(preSharedKey = "short")))
        assertNull(niuLocalHotspotProfile(validCredentials.copy(preSharedKey = "bad\npass-1")))
        assertNull(niuLocalHotspotProfile(validCredentials.copy(ssid = "")))
        assertNull(niuLocalHotspotProfile(validCredentials.copy(ssid = NIU_SSID_EXAMPLE)))
        assertNull(niuLocalHotspotProfile(validCredentials.copy(ssid = "x".repeat(33))))

        val reasons = listOf(
            WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL,
            WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE,
            WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED,
            WifiManager.LocalOnlyHotspotCallback.ERROR_GENERIC,
            99,
        ).map(::niuLocalHotspotFailureMessage)
        assertTrue(reasons.all { it.isNotBlank() })
        assertTrue(reasons[0].contains("占用"))
        assertTrue(reasons[1].contains("手动"))
        assertTrue(reasons[2].contains("禁止"))
        assertTrue(reasons[3].contains("占用"))
        assertTrue(reasons[4].contains("占用"))
    }

    @Test fun duplicateStartAndDuplicateOrLateCallbacksCloseOnlyOwnReservations() {
        val backend = FakeBackend()
        val scheduler = FakeScheduler()
        val controller = NiuLocalHotspotController(backend, scheduler, unusedTimeoutMs = 1_000L)

        assertTrue(controller.start())
        assertEquals(NiuTempHotspotStatus.Starting, controller.status.value)
        assertFalse("duplicate start while starting", controller.start())
        assertEquals(1, backend.starts)
        assertNull("no reservation yet", controller.profile())

        backend.started("first")
        assertEquals(NiuTempHotspotStatus.Ready("Temp AP", false), controller.status.value)
        assertEquals(1, scheduler.active().size)
        assertEquals(1_000L, scheduler.active().single().delay)
        assertFalse("duplicate start while ready", controller.start())
        assertEquals(1, backend.starts)
        assertNotNull(controller.profile())

        backend.started("duplicate")
        assertEquals(listOf<Any>("duplicate"), backend.closed)
        assertEquals(NiuTempHotspotStatus.Ready("Temp AP", false), controller.status.value)

        assertTrue(controller.release())
        assertEquals(NiuTempHotspotStatus.Idle, controller.status.value)
        assertEquals(listOf<Any>("duplicate", "first"), backend.closed)
        assertNull(controller.profile())
        assertFalse(controller.release())
        assertTrue(scheduler.active().isEmpty())
    }

    @Test fun releaseDuringStartupClosesLateCallbackAndIgnoresLateFailure() {
        val backend = FakeBackend()
        val scheduler = FakeScheduler()
        val controller = NiuLocalHotspotController(backend, scheduler)

        assertTrue(controller.start())
        assertTrue(controller.release())
        backend.started("late")
        assertEquals(listOf<Any>("late"), backend.closed)
        assertEquals(NiuTempHotspotStatus.Idle, controller.status.value)
        assertNull(controller.profile())

        assertTrue(controller.start())
        assertTrue(controller.releaseIfUnused())
        backend.failed("late failure")
        assertEquals(NiuTempHotspotStatus.Idle, controller.status.value)
        assertEquals(2, backend.starts)
        assertTrue(scheduler.active().isEmpty())
    }

    @Test fun invalidWpa2AndStartErrorsDegradeToManualWithoutUsingReservation() {
        val backend = FakeBackend()
        val scheduler = FakeScheduler()
        val controller = NiuLocalHotspotController(backend, scheduler)

        assertTrue(controller.start())
        backend.started("insecure", validCredentials.copy(wpa2Psk = false))
        val rejected = controller.status.value as NiuTempHotspotStatus.Failed
        assertTrue(rejected.message.contains("WPA2"))
        assertTrue(rejected.message.contains("手动"))
        assertEquals(listOf<Any>("insecure"), backend.closed)
        assertNull(controller.profile())
        assertTrue(scheduler.active().isEmpty())

        assertTrue("failure may be retried explicitly", controller.start())
        backend.failed("channel occupied; use manual")
        assertEquals(NiuTempHotspotStatus.Failed("channel occupied; use manual"), controller.status.value)

        backend.startError = IllegalStateException("occupied")
        assertTrue(controller.start())
        val degraded = controller.status.value as NiuTempHotspotStatus.Failed
        assertTrue(degraded.message.contains("degraded"))
        assertTrue(backend.closed.size == 1)
        assertNull(controller.profile())
    }

    @Test fun unusedTimeoutClosesReservationButAdoptedHotspotStaysUntilExplicitRelease() {
        val backend = FakeBackend()
        val scheduler = FakeScheduler()
        val controller = NiuLocalHotspotController(backend, scheduler, unusedTimeoutMs = 2_000L)

        assertTrue(controller.start())
        backend.started("unused")
        scheduler.runActive()
        assertTrue((controller.status.value as NiuTempHotspotStatus.Failed).message.contains("长时间未使用"))
        assertEquals(listOf<Any>("unused"), backend.closed)
        assertNull(controller.profile())

        assertTrue(controller.start())
        backend.started("adopted")
        val profile = controller.profile()!!
        assertFalse("mismatched profile cannot adopt", controller.adopt(NiuJoinProfile("Temp AP", "other-pass")))
        assertFalse("still unused after mismatched adoption", controller.status.value == NiuTempHotspotStatus.Ready("Temp AP", true))
        assertEquals(listOf<Any>("unused"), backend.closed)

        assertTrue(controller.adopt(profile))
        assertEquals(NiuTempHotspotStatus.Ready("Temp AP", true), controller.status.value)
        assertFalse("adopted hotspot survives dialog close", controller.releaseIfUnused())
        scheduler.runActive()
        assertEquals(NiuTempHotspotStatus.Ready("Temp AP", true), controller.status.value)
        assertEquals(listOf<Any>("unused"), backend.closed)
        assertTrue("already adopted hotspot may be confirmed again", controller.adopt(profile))

        assertTrue(controller.release())
        assertEquals(listOf<Any>("unused", "adopted"), backend.closed)
        assertEquals(NiuTempHotspotStatus.Idle, controller.status.value)
        assertNull(controller.profile())
    }

    @Test fun systemStopReleasesOnlyCurrentReservationAndRejectsStaleCallbacks() {
        val backend = FakeBackend()
        val scheduler = FakeScheduler()
        val controller = NiuLocalHotspotController(backend, scheduler)
        val statuses = mutableListOf<NiuTempHotspotStatus>()
        controller.onStatusChanged = { statuses += it }

        assertTrue(controller.start())
        backend.started("current")
        backend.systemStopped()
        val failed = controller.status.value as NiuTempHotspotStatus.Failed
        assertTrue(failed.message.contains("已被系统关闭"))
        assertTrue(failed.systemStopped)
        assertTrue(statuses.last() == failed)
        assertEquals(listOf<Any>("current"), backend.closed)
        backend.systemStopped()
        assertEquals(listOf<Any>("current"), backend.closed)
        backend.started("late old callback")
        assertEquals(listOf<Any>("current", "late old callback"), backend.closed)
        assertEquals(controller.status.value is NiuTempHotspotStatus.Failed, true)
        // Attribution is only emitted while a live session is using the app's own hotspot.
        assertTrue(niuTempHotspotLostMessage(activeSession = true, systemStopped = true)!!.contains("临时热点"))
        assertNull(niuTempHotspotLostMessage(activeSession = false, systemStopped = true))
        assertNull(niuTempHotspotLostMessage(activeSession = true, systemStopped = false))
    }

    @Test fun creationTimeoutClosesLateReservationAndAllowsFreshRetry() {
        val backend = FakeBackend()
        val scheduler = FakeScheduler()
        val controller = NiuLocalHotspotController(backend, scheduler, unusedTimeoutMs = 1_000L)

        assertTrue(controller.start())
        assertEquals(NiuTempHotspotStatus.Starting, controller.status.value)
        assertEquals(1, scheduler.active().size)
        assertEquals(1_000L, scheduler.active().single().delay)
        scheduler.runActive()
        val timedOut = controller.status.value as NiuTempHotspotStatus.Failed
        assertTrue(timedOut.message.contains("超时"))
        assertNull(controller.profile())

        backend.started("late after timeout")
        assertEquals(listOf<Any>("late after timeout"), backend.closed)
        assertEquals(timedOut, controller.status.value)
        assertNull(controller.identityFor(NiuJoinProfile("Temp AP", "test-pass-1")))

        assertTrue("timed-out start may be retried", controller.start())
        assertEquals(2, backend.starts)
        backend.started("fresh")
        assertEquals(NiuTempHotspotStatus.Ready("Temp AP", false), controller.status.value)
        assertEquals(1, scheduler.active().size)
    }

    @Test fun hotspotIdentityTracksAdoptionReplacementAndManualCompatibility() {
        val backend = FakeBackend()
        val scheduler = FakeScheduler()
        val controller = NiuLocalHotspotController(backend, scheduler, unusedTimeoutMs = 1_000L)

        assertTrue(controller.start())
        backend.started("h1")
        val profile = controller.profile()!!
        val identity = controller.identityFor(profile)!!
        assertTrue(identity > 0L)
        assertTrue(controller.isCurrent(identity))
        assertNull(controller.identityFor(NiuJoinProfile("Temp AP", "other-pass")))
        assertFalse(controller.adoptIdentity(identity + 1))
        assertTrue(controller.adoptIdentity(identity))
        assertEquals(NiuTempHotspotStatus.Ready("Temp AP", true), controller.status.value)
        assertTrue("already adopted hotspot can be confirmed again", controller.adoptIdentity(identity))
        assertTrue(controller.isCurrent(identity))
        assertTrue(scheduler.active().isEmpty())

        val vehicle = VehicleSession()
        val attempt = NiuNetworkSetupAttempt(vehicle, NiuConnectionMode.PHONE_HOTSPOT,
            InstrumentModel.NIU_FX_PRO_2025, vehicle)
        assertNotNull(attempt.request(vehicle, profile, identity))
        assertEquals(identity, attempt.requestedTempHotspotId)
        assertTrue(attempt.accept(vehicle, NiuNetworkReply.Accepted))

        // Manual hotspot attempt keeps no credentials and no temporary-hotspot identity.
        val manualAttempt = NiuNetworkSetupAttempt(vehicle, NiuConnectionMode.PHONE_HOTSPOT,
            InstrumentModel.NIU_FX_PRO_2025, vehicle)
        assertNotNull(manualAttempt.request(vehicle, profile, null))
        assertNull(manualAttempt.requestedTempHotspotId)
        assertTrue(manualAttempt.accept(vehicle, NiuNetworkReply.Reusing))

        // Replacing the reservation invalidates the old identity; the old reservation is closed.
        assertTrue(controller.release())
        assertFalse(controller.isCurrent(identity))
        assertFalse(controller.adoptIdentity(identity))
        assertTrue(controller.start())
        backend.started("h2")
        val replaced = controller.profile()!!
        val newIdentity = controller.identityFor(replaced)!!
        assertTrue(newIdentity != identity)
        assertFalse(controller.isCurrent(identity))
        assertFalse(controller.adoptIdentity(identity))
        assertTrue(controller.adoptIdentity(newIdentity))
        assertEquals(listOf<Any>("h1"), backend.closed)
    }

    private class VehicleSession : NiuAuthorizedVehicleProjectionSession, NiuAuthorizedNetworkSetup {
        override val setupVehicleName = "car"
        override fun generation() = 5L
        override fun isReady() = true
        override fun supportsSetup(mode: NiuConnectionMode) = true
        override fun queryProjectionInfo(timeoutMillis: Long) = null
        override fun stop() = Unit
        override fun submitNetwork(request: NiuNetworkRequest, generation: Long, timeoutMillis: Long) =
            NiuNetworkReply.Accepted
    }

    @Test fun retryLaunchIdentityRejectsVehicleProviderOrGenerationChanges() {
        val digestA = "a".repeat(64)
        val digestB = "b".repeat(64)
        // Bound launch stays valid only for the exact same ready provider/generation/vehicle.
        assertTrue(niuRetryLaunchIdentityMatches(
            launchProviderBound = true, currentProviderBound = true, sameProvider = true,
            providerReady = true, launchGeneration = 3, currentGeneration = 3,
            launchVehicleDigest = digestA, currentVehicleDigest = digestA,
        ))
        val rejected = listOf(
            // Same model but another provider instance (another vehicle/session).
            niuRetryLaunchIdentityMatches(true, true, false, true, 3, 3, digestA, digestA),
            // Authorization generation changed.
            niuRetryLaunchIdentityMatches(true, true, true, true, 3, 4, digestA, digestA),
            // Authorization/provider disappeared or became not ready.
            niuRetryLaunchIdentityMatches(true, false, false, false, 3, -1, digestA, digestA),
            niuRetryLaunchIdentityMatches(true, true, true, false, 3, 3, digestA, digestA),
            // Same installed profile but different vehicle credential.
            niuRetryLaunchIdentityMatches(true, true, true, true, 3, 3, digestA, digestB),
            niuRetryLaunchIdentityMatches(true, true, true, true, 3, 3, digestA, null),
            // A launch that was bound must not fall back to unbound retry.
            niuRetryLaunchIdentityMatches(false, true, false, false, -1, 3, null, null),
            niuRetryLaunchIdentityMatches(false, true, false, false, -1, 3, null, digestA),
        )
        assertTrue(rejected.none { it })
        // Unbound manual projection still works while it stays unbound with unchanged identity.
        assertTrue(niuRetryLaunchIdentityMatches(false, false, false, false, -1, -1, null, null))
        // If a provider or vehicle identity appears mid-retry, the old timer must stop.
        assertFalse(niuRetryLaunchIdentityMatches(false, true, false, false, -1, 3, null, null))
        assertFalse(niuRetryLaunchIdentityMatches(false, false, false, false, -1, -1, null, digestA))
        assertFalse(niuRetryLaunchIdentityMatches(false, false, false, false, -1, -1, digestA, digestB))
        // An unbound manual launch with a known unchanged vehicle identity stays allowed.
        assertTrue(niuRetryLaunchIdentityMatches(false, false, false, false, -1, -1, digestA, digestA))
    }

    @Test fun reconnectGuardRequiresAllIdentitySessionAndStopConditions() {
        assertTrue(niuReconnectAllowed(true, true, true, true, true, true))
        val flags = listOf(
            niuReconnectAllowed(false, true, true, true, true, true),
            niuReconnectAllowed(true, false, true, true, true, true),
            niuReconnectAllowed(true, true, false, true, true, true),
            niuReconnectAllowed(true, true, true, false, true, true),
            niuReconnectAllowed(true, true, true, true, false, true),
            niuReconnectAllowed(true, true, true, true, true, false),
            niuReconnectAllowed(true, true, true, true, true, true, independentBusy = true),
        )
        assertTrue(flags.none { it })
        // Older callers keep the previous six-flag contract when no independent source runs.
        assertTrue(niuReconnectAllowed(true, true, true, true, true, true))
    }
}
