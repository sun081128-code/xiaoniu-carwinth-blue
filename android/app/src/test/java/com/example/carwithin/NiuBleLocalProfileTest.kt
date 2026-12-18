package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuBleLocalProfileTest {
    private val digestA = niuBleDeviceDigest("AA:BB:CC:DD:EE:FF")
    private val digestB = niuBleDeviceDigest("AA:BB:CC:DD:EE:01")

    private fun profile(
        digest: String = digestA,
        version: Int = 21,
        capability: NiuBleLocalCapability = NiuBleLocalCapability.UNKNOWN,
    ) = NiuBleLocalProfile(digest, version, capability)

    @Test fun digestIsStableNormalizedAndMasked() {
        assertEquals(digestA, niuBleDeviceDigest(" aa:bb:cc:dd:ee:ff "))
        assertEquals(64, digestA.length)
        assertTrue(digestA.matches(Regex("^[0-9a-f]{64}$")))
        assertNotEquals(digestA, digestB)
        assertFalse(digestA.contains("AA:BB"))
        assertEquals("…" + digestA.takeLast(8), profile().maskedDigest)
    }

    @Test fun codecRoundTripsEveryVersionAndCapabilityIndependently() {
        for (version in listOf(10, 20, 21)) {
            for (capability in NiuBleLocalCapability.entries) {
                val value = profile(version = version, capability = capability)
                assertEquals(value, NiuBleLocalProfileCodec.decode(NiuBleLocalProfileCodec.encode(value)))
            }
        }
        assertEquals(4, NiuBleLocalCapability.entries.size)
        assertTrue(NiuBleLocalCapability.entries.all { it.guidance.isNotBlank() })
    }

    @Test fun malformedRecordsFallBackToNullAndReplacementIsExplicit() {
        val encoded = NiuBleLocalProfileCodec.encode(profile())
        assertNull(NiuBleLocalProfileCodec.decode(null))
        assertNull(NiuBleLocalProfileCodec.decode(""))
        assertNull(NiuBleLocalProfileCodec.decode("v2|$digestA|21|UNKNOWN"))
        assertNull(NiuBleLocalProfileCodec.decode("v1|short|21|UNKNOWN"))
        assertNull(NiuBleLocalProfileCodec.decode("v1|${digestA.uppercase()}|21|UNKNOWN"))
        assertNull(NiuBleLocalProfileCodec.decode("v1|$digestA|11|UNKNOWN"))
        assertNull(NiuBleLocalProfileCodec.decode("v1|$digestA|21|NOT_A_CAPABILITY"))
        assertNull(NiuBleLocalProfileCodec.decode("$encoded|extra"))

        val replacement = profile(
            digest = digestB,
            version = 20,
            capability = NiuBleLocalCapability.BLE_IMAGE,
        )
        assertEquals(
            replacement,
            NiuBleLocalProfileCodec.decode(NiuBleLocalProfileCodec.encode(replacement)),
        )
        assertNotEquals(encoded, NiuBleLocalProfileCodec.encode(replacement))
        assertNull(NiuBleLocalProfileCodec.decode(null)) // forget removes the record.
    }

    @Test fun cacheIsOnlyUsedWhenNoConnectionOrHandshakeIsActive() {
        val saved = profile(version = 20)
        assertNull(niuBleCachedVersionForOfflinePreview(null, false))
        assertEquals(20, niuBleCachedVersionForOfflinePreview(saved, false))
        assertNull(niuBleCachedVersionForOfflinePreview(saved, true))
    }

    @Test fun savedCapabilityIsNotEditableForAnotherConnectedOrConnectingDevice() {
        val saved = profile(version = 20)
        assertTrue(niuBleCanEditLocalCapability(saved, null, null))
        assertTrue(niuBleCanEditLocalCapability(saved, digestA, null))
        assertTrue(niuBleCanEditLocalCapability(saved, null, digestA))
        assertFalse(niuBleCanEditLocalCapability(saved, digestB, null))
        assertFalse(niuBleCanEditLocalCapability(saved, null, digestB))
    }

    @Test fun rememberCandidateMustBePrimaryAndComplete() {
        val primary = NiuBleServiceMatch(
            serviceUuid = "saved",
            protocolVersion = 21,
            requiredCharacteristicUuids = emptyList(),
            hasBothCharacteristics = false,
        )
        val other = primary.copy(protocolVersion = 20, hasBothCharacteristics = true)
        assertNull(niuBlePrimaryCompleteMatch(listOf(primary, other), 21))
        assertEquals(
            primary.copy(hasBothCharacteristics = true),
            niuBlePrimaryCompleteMatch(
                listOf(primary.copy(hasBothCharacteristics = true), other),
                21,
            ),
        )
        assertNull(niuBlePrimaryCompleteMatch(listOf(other), null))
    }

    @Test fun manualThenLiveThenLocalThenExamplePriorityIsExplicit() {
        val auto = NiuBleSettings(protocolVersion = 0)
        assertEquals(
            NiuBlePreviewVersion(21, NiuBleVersionSource.LIVE),
            niuBlePreviewVersion(auto, 21, 20),
        )
        assertEquals(
            NiuBlePreviewVersion(20, NiuBleVersionSource.LOCAL_PROFILE),
            niuBlePreviewVersion(auto, null, 20),
        )
        assertEquals(
            NiuBlePreviewVersion(21, NiuBleVersionSource.EXAMPLE),
            niuBlePreviewVersion(auto, null, null),
        )
        assertEquals(
            NiuBlePreviewVersion(10, NiuBleVersionSource.MANUAL),
            niuBlePreviewVersion(auto.copy(protocolVersion = 10), 21, 20),
        )
    }

    @Test fun versionOrPairMismatchIsNeverUsable() {
        val saved = profile(version = 21)
        assertFalse(
            niuBleCheckLocalProfile(saved, digestA, 20, true).reusableForPreview,
        )
        assertFalse(
            niuBleCheckLocalProfile(saved, digestA, 21, false).reusableForPreview,
        )
        assertFalse(
            niuBleCheckLocalProfile(saved, digestB, 21, true).reusableForPreview,
        )
        assertFalse(
            niuBleCheckLocalProfile(saved, digestA, null, true).reusableForPreview,
        )
        assertTrue(
            niuBleCheckLocalProfile(saved, digestA, 21, true).reusableForPreview,
        )
    }

    @Test fun savedLocalVersionFeedsTheOfflineEstimateUntilLiveOrManualWins() {
        val settings = NiuBleSettings(mtu = 100, protocolVersion = 0)
        val jpeg = ByteArray(12_345)
        assertEquals(
            89,
            settings.imageSummary(jpeg, 50, detectedVersion = null, localProfileVersion = 20)
                .payloadBudget,
        )
        assertEquals(
            82,
            settings.imageSummary(jpeg, 50, detectedVersion = 21, localProfileVersion = 20)
                .payloadBudget,
        )
        assertEquals(
            89,
            settings.copy(protocolVersion = 10)
                .imageSummary(jpeg, 50, detectedVersion = 21, localProfileVersion = 20)
                .payloadBudget,
        )
    }
}
