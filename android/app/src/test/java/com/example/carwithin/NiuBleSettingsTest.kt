package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuBleSettingsTest {
    private fun alternative(field: NiuBleField): Int = when (field) {
        NiuBleField.PROTOCOL_VERSION -> 20
        else -> field.range!!.let { range ->
            if (field.defaultValue == range.last) range.first else range.last
        }
    }

    @Test fun allSixteenDefaultsMatchTheRequirement() {
        val expected = mapOf(
            NiuBleField.SCAN_SECONDS to 12,
            NiuBleField.CONNECT_TIMEOUT_SECONDS to 12,
            NiuBleField.DISCOVERY_TIMEOUT_SECONDS to 8,
            NiuBleField.MAX_DEVICES to 40,
            NiuBleField.IMAGE_WIDTH to 345,
            NiuBleField.IMAGE_HEIGHT to 255,
            NiuBleField.FIRST_QUALITY to 50,
            NiuBleField.SUBSEQUENT_QUALITY to 70,
            NiuBleField.MIN_IMAGE_BYTES to 2048,
            NiuBleField.SLOW_INTERVAL_MS to 2000,
            NiuBleField.FAST_INTERVAL_MS to 3000,
            NiuBleField.BUSY_TIMEOUT_MS to 4000,
            NiuBleField.PROTOCOL_VERSION to 0,
            NiuBleField.MTU to 100,
            NiuBleField.PAYLOAD_LIMIT to 0,
            NiuBleField.ACK_GROUP_SIZE to 30,
        )
        assertEquals(16, NiuBleField.entries.size)
        val settings = NiuBleSettings()
        for (field in NiuBleField.entries) {
            assertEquals(expected[field], field.read(settings))
            assertEquals(field.defaultValue, field.read(settings))
        }
        assertNull(settings.validationMessage())
    }

    @Test fun everyFieldChangesWithoutTouchingTheOthers() {
        val base = NiuBleSettings()
        for (field in NiuBleField.entries) {
            val changed = field.with(base, alternative(field))
            assertEquals(alternative(field), field.read(changed))
            for (other in NiuBleField.entries) {
                if (other != field) assertEquals(other.read(base), other.read(changed))
            }
        }
    }

    @Test fun parseReportsHelpfulPerFieldErrorsBeforeSave() {
        val values = niuBleFieldValues(NiuBleSettings()).toMutableMap()
        values[NiuBleField.SCAN_SECONDS] = "2"
        values[NiuBleField.PROTOCOL_VERSION] = "5"
        values[NiuBleField.IMAGE_WIDTH] = "63"
        values[NiuBleField.MTU] = ""
        val parsed = niuBleParseSettings(values)
        assertNull(parsed.settings)
        assertTrue(parsed.errors[NiuBleField.SCAN_SECONDS]!!.contains("3–60"))
        assertTrue(parsed.errors[NiuBleField.PROTOCOL_VERSION]!!.contains("0"))
        assertTrue(parsed.errors[NiuBleField.IMAGE_WIDTH]!!.contains("64–1024"))
        assertEquals("请输入整数", parsed.errors[NiuBleField.MTU])
        assertNotNull(niuBleParseSettings(niuBleFieldValues(NiuBleSettings())).settings)
    }

    @Test fun codecRoundTripsAndFallsBackPerInvalidField() {
        var custom = NiuBleSettings()
        for (field in NiuBleField.entries) custom = field.with(custom, alternative(field))
        val encoded = NiuBleSettingsCodec.encode(custom)
        assertEquals(custom, NiuBleSettingsCodec.decode(encoded))

        val invalid = encoded.toMutableMap<String, Int?>()
        invalid[NiuBleField.SCAN_SECONDS.key] = 2
        invalid[NiuBleField.MTU.key] = 22
        invalid[NiuBleField.PAYLOAD_LIMIT.key] = 507
        invalid[NiuBleField.ACK_GROUP_SIZE.key] = null
        val safe = NiuBleSettingsCodec.decode(invalid)
        assertEquals(NiuBleField.SCAN_SECONDS.defaultValue, safe.scanSeconds)
        assertEquals(NiuBleField.MTU.defaultValue, safe.mtu)
        assertEquals(NiuBleField.PAYLOAD_LIMIT.defaultValue, safe.payloadLimit)
        assertEquals(NiuBleField.ACK_GROUP_SIZE.defaultValue, safe.ackGroupSize)
        assertEquals(custom.imageWidth, safe.imageWidth)
        assertEquals(custom.protocolVersion, safe.protocolVersion)
    }

    @Test fun autoAndManualProtocolAndPayloadNeverOverwriteEachOther() {
        val auto = NiuBleSettings(protocolVersion = 0, mtu = 100, payloadLimit = 0)
        assertEquals(20, auto.effectiveProtocolVersion(20))
        assertEquals(21, auto.effectiveProtocolVersion(null))
        assertEquals(89, auto.effectivePayloadBudget(20))
        assertEquals(82, auto.effectivePayloadBudget(null))

        val manualVersion = auto.copy(protocolVersion = 21)
        assertEquals(21, manualVersion.effectiveProtocolVersion(20))
        assertEquals(82, manualVersion.effectivePayloadBudget(20))

        val manualLimit = auto.copy(payloadLimit = 50)
        assertEquals(50, manualLimit.effectivePayloadBudget(20))
        assertEquals(50, manualLimit.copy(protocolVersion = 21).effectivePayloadBudget(20))

        val highLimit = auto.copy(payloadLimit = 100)
        assertEquals(89, highLimit.effectivePayloadBudget(20))
        assertEquals(82, highLimit.copy(protocolVersion = 21).effectivePayloadBudget(20))
        assertEquals(100, highLimit.copy(protocolVersion = 21).payloadLimit)
    }

    @Test fun mtuAndPayloadRangesAreIndependent() {
        for (mtu in listOf(23, 100, 517)) {
            assertNull(NiuBleSettings(mtu = mtu).validationMessage())
        }
        assertNotNull(NiuBleSettings(mtu = 22).validationMessage())
        assertNotNull(NiuBleSettings(mtu = 518).validationMessage())
        for (limit in listOf(0, 1, 506)) {
            assertNull(NiuBleSettings(payloadLimit = limit).validationMessage())
        }
        assertNotNull(NiuBleSettings(payloadLimit = 507).validationMessage())
        assertEquals(NiuBleField.MTU.defaultValue, NiuBleSettings(mtu = 22).sanitized().mtu)
        assertEquals(NiuBleField.PAYLOAD_LIMIT.defaultValue, NiuBleSettings(payloadLimit = 507).sanitized().payloadLimit)
    }

    @Test fun ackCountsIncludeTheTailGroupForEveryConfiguredGroupSize() {
        assertEquals(0, niuBleAckBatches(0, 30))
        assertEquals(1, niuBleAckBatches(1, 30))
        assertEquals(1, niuBleAckBatches(30, 30))
        assertEquals(2, niuBleAckBatches(31, 30))
        assertEquals(30, niuBleAckBatches(30, 1))
        assertEquals(2, niuBleAckBatches(256, 255))
        assertEquals(1, niuBleAckBatches(256, 256))
    }

    @Test fun imagePreviewUsesSavedDimensionsQualityMinimumAndAckGroup() {
        val settings = NiuBleSettings(
            imageWidth = 640,
            imageHeight = 480,
            firstQuality = 80,
            subsequentQuality = 60,
            minImageBytes = 10_000,
            mtu = 100,
            payloadLimit = 50,
            ackGroupSize = 10,
        )
        val jpeg = ByteArray(12_345) { 1 }
        val summary = settings.imageSummary(jpeg, settings.firstQuality, detectedVersion = 20)
        assertEquals(80, summary.quality)
        assertEquals(12_345, summary.byteCount)
        assertFalse(summary.tooSmall)
        assertEquals("02 80 01 E0 00 00 30 39 00 01 00 00", summary.metadataHex)
        assertEquals(50, summary.payloadBudget)
        assertEquals(247, summary.chunkCount)
        assertEquals(45, summary.lastChunkBytes)
        assertEquals(10, summary.ackGroupSize)
        assertEquals(25, summary.ackBatches)
        assertTrue(settings.copy(minImageBytes = 20_000).imageSummary(jpeg, 80, 20).tooSmall)
    }

    @Test fun timingUsesConfiguredSlowAndFastIntervals() {
        val settings = NiuBleSettings(slowIntervalMs = 500, fastIntervalMs = 900)
        assertEquals(500L, settings.intervalMillis(29.9))
        assertEquals(900L, settings.intervalMillis(30.0))
        assertEquals(900L, settings.intervalMillis(null))
    }
}
