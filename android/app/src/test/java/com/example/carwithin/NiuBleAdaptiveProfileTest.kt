package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuBleAdaptiveProfileTest {
    @Test fun taskMtuMinus16Or20IsNeverTheOldDeduction() {
        assertEquals(231, niuBleTaskPayloadBudget(247, 10))
        assertEquals(231, niuBleTaskPayloadBudget(247, 20))
        assertEquals(227, niuBleTaskPayloadBudget(247, 21))
        assertTrue(niuBleTaskPayloadBudget(16, 10) <= 0)
        assertTrue(niuBleTaskPayloadBudget(20, 21) <= 0)
        assertTrue(niuBleTaskPayloadBudget(0, 21) <= 0)
        assertEquals(82, niuBlePayloadBudget(100, 21))
    }

    @Test fun adaptiveProfileUsesNewBudgetAndIgnoresTheLegacyThreshold() {
        val adaptive = NiuBleSettings(
            imageProfile = NiuBleImageProfile.ADAPTIVE_NAVIGATION,
            mtu = 247,
            protocolVersion = 21,
            minImageBytes = 2048,
            ackGroupSize = 30,
        )
        val legacy = adaptive.copy(imageProfile = NiuBleImageProfile.LEGACY)
        assertEquals(227, adaptive.effectivePayloadBudget(null))
        assertEquals(0, adaptive.effectiveMinImageBytes())
        assertEquals(2048, legacy.effectiveMinImageBytes())
        val tiny = ByteArray(100)
        assertFalse(adaptive.imageSummary(tiny, 40, null).tooSmall)
        assertTrue(legacy.imageSummary(tiny, 70, null).tooSmall)
    }

    @Test fun adaptiveProfileGroupsThirtyPlusTheTailGroup() {
        val settings = NiuBleSettings(
            imageProfile = NiuBleImageProfile.ADAPTIVE_NAVIGATION,
            mtu = 247,
            protocolVersion = 21,
            ackGroupSize = 30,
        )
        val jpeg = ByteArray(227 * 31) { it.toByte() }
        val summary = settings.imageSummary(jpeg, 40, null)
        assertEquals(227, summary.payloadBudget)
        assertEquals(31, summary.chunkCount)
        assertEquals(2, summary.ackBatches)
        assertEquals(30, summary.ackGroupSize)
        assertEquals(227, summary.lastChunkBytes)
    }

    @Test fun adaptiveTransferDoesNotSkipAndUsesTheNewChunkSize() {
        val settings = NiuBleSettings(
            imageProfile = NiuBleImageProfile.ADAPTIVE_NAVIGATION,
            mtu = 247,
            protocolVersion = 21,
            minImageBytes = 2048,
            ackGroupSize = 30,
        )
        val file = ByteArray(600) { it.toByte() }
        val loopback = NiuBleLocalLoopbackSession(mtu = 247, protocolVersion = 21)
        val result = NiuBleFileTransfer.transfer(file, settings, loopback) {
            loopback.assembledBytes()?.contentEquals(file) == true
        }
        assertTrue(result.reason ?: "success", result.success)
        assertEquals(3, result.chunks)
        assertEquals(1, result.ackGroups)
        assertTrue(result.integrity)
        assertFalse(result.skipped)
    }

    @Test fun legacyProfileKeepsOldBudgetAndMinimum() {
        val settings = NiuBleSettings(
            imageProfile = NiuBleImageProfile.LEGACY,
            mtu = 100,
            protocolVersion = 21,
            minImageBytes = 2048,
            ackGroupSize = 30,
        )
        assertEquals(82, settings.effectivePayloadBudget(null))
        val loopback = NiuBleLocalLoopbackSession(mtu = 100, protocolVersion = 21)
        val result = NiuBleFileTransfer.transfer(ByteArray(100), settings, loopback)
        assertTrue(result.skipped)
        assertTrue(result.reason!!.contains("2048"))
    }

    @Test fun profileNameFallsBackPerSavedValue() {
        assertEquals(
            NiuBleImageProfile.ADAPTIVE_NAVIGATION,
            niuBleImageProfile("ADAPTIVE_NAVIGATION"),
        )
        assertEquals(NiuBleImageProfile.LEGACY, niuBleImageProfile("future"))
        assertEquals(NiuBleImageProfile.LEGACY, niuBleImageProfile(null))
        val settings = NiuBleSettings(imageProfile = NiuBleImageProfile.ADAPTIVE_NAVIGATION)
        assertEquals("ADAPTIVE_NAVIGATION", NiuBleSettingsCodec.encodeProfile(settings))
        assertEquals(
            NiuBleImageProfile.ADAPTIVE_NAVIGATION,
            NiuBleSettingsCodec.decode(
                NiuBleSettingsCodec.encode(settings),
                niuBleImageProfile(NiuBleSettingsCodec.encodeProfile(settings)),
            ).imageProfile,
        )
    }

    @Test fun adaptiveSizerStartsAtRequestedQualityAndKeepsHighestFittingResult() {
        val sizes = mapOf(
            40 to 20_000,
            30 to 12_000,
            25 to 10_000,
            22 to 9_300,
            21 to 9_200,
            20 to 9_000,
            10 to 5_000,
        )
        val result = niuBleAdaptiveJpeg(startQuality = 40) { quality ->
            ByteArray(sizes[quality] ?: 4_000)
        }
        assertTrue(result.success)
        assertEquals(21, result.quality)
        assertEquals(9_200, result.bytes!!.size)
        assertTrue(result.attempts <= 1 + 10 + 1)
    }

    @Test fun adaptiveSizerUsesHigherSubsequentStartWhenItFits() {
        val result = niuBleAdaptiveJpeg(startQuality = NiuBleAdaptiveSubsequentQuality) { quality ->
            ByteArray(if (quality == 60) 8_000 else 1_000)
        }
        assertTrue(result.success)
        assertEquals(60, result.quality)
        assertEquals(1, result.attempts)
        assertEquals(60, NiuBleAdaptiveSubsequentQuality)
        assertEquals(40, NiuBleAdaptiveFirstQuality)
        assertEquals(9 * 1024, NiuBleAdaptiveMaxImageBytes)
    }

    @Test fun adaptiveSizerNeverReturnsAnOversizedImage() {
        val result = niuBleAdaptiveJpeg(startQuality = 40) { quality ->
            ByteArray(10_000 + quality)
        }
        assertFalse(result.success)
        assertNull(result.bytes)
        assertTrue(result.reason!!.contains("9 KiB"))
    }

    @Test fun adaptiveSizerFailsExplicitlyWhenTheEncoderFails() {
        val result = niuBleAdaptiveJpeg(startQuality = 40) { null }
        assertFalse(result.success)
        assertNull(result.quality)
        assertTrue(result.reason!!.contains("编码失败"))
    }
}
