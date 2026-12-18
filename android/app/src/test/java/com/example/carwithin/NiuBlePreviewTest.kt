package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuBlePreviewTest {
    @Test fun characteristicPropertiesAreDiscoveryOnlyFlags() {
        val combined = NiuBlePropertyRead or NiuBlePropertyWrite or
            NiuBlePropertyWriteNoResponse or NiuBlePropertyNotify or NiuBlePropertyIndicate
        assertEquals(
            listOf("读取", "写入", "无响应写入", "通知", "指示"),
            niuBlePropertyLabels(combined),
        )
        assertEquals(listOf("无标准属性"), niuBlePropertyLabels(0))
        assertEquals(
            listOf("广播", "签名写入", "扩展属性"),
            niuBlePropertyLabels(
                NiuBlePropertyBroadcast or NiuBlePropertySignedWrite or NiuBlePropertyExtended,
            ),
        )
    }

    @Test fun metadataMatchesTheDocumentedTwelveByteVector() {
        assertEquals(
            "01 59 00 FF 00 00 30 39 00 01 00 00",
            niuBleHex(niuBleMetadata(length = 12345)),
        )
    }

    @Test fun payloadBudgetMatchesTheOfflineReference() {
        // Legacy 10/20 always subtracts the 11-byte ATT/protocol overhead; version 21 is
        // unchanged and keeps its original example formula.
        assertEquals(12, niuBlePayloadBudget(23, 20))
        assertEquals(8, niuBlePayloadBudget(23, 21))
        assertEquals(89, niuBlePayloadBudget(100, 20))
        assertEquals(89, niuBlePayloadBudget(100, 10))
        assertEquals(82, niuBlePayloadBudget(100, 21))
        // v21 preview budget applies the 494-byte JPEG payload cap (509-byte frame).
        assertEquals(494, niuBlePayloadBudget(517, 21))
        assertEquals(494, niuBlePayloadBudget(512, 21))
        assertEquals(509, NiuBleV21CompatibleMaxFrameBytes)
        // Legacy 10/20 keeps its existing ceiling when larger.
        assertEquals(501, niuBlePayloadBudget(517, 20))
    }

    @Test fun chunkAndAckCountsIncludeTheTailGroup() {
        assertEquals(7, niuBleChunkCount(100, 15))
        assertEquals(10, niuBleLastChunkBytes(100, 15))
        assertEquals(1, niuBleAckBatches(7))
        assertEquals(1, niuBleAckBatches(30))
        assertEquals(2, niuBleAckBatches(31))
        assertEquals(2, niuBleAckBatches(60))
        assertEquals(3, niuBleAckBatches(61))
        assertEquals(0, niuBleAckBatches(0))
        assertEquals(0, niuBleChunkCount(100, 0))
    }

    @Test fun sum16MatchesTheKnownString() {
        assertEquals(0x01FF, niuBleSum16("NiuBLE".toByteArray(Charsets.US_ASCII)))
    }

    @Test fun speedIntervalIsTwoSecondsBelowThirtyAndThreeOtherwise() {
        assertEquals(2_000L, niuBleImageIntervalMillis(29.9))
        assertEquals(3_000L, niuBleImageIntervalMillis(30.0))
        assertEquals(3_000L, niuBleImageIntervalMillis(null))
    }

    @Test fun imageSummaryUsesExampleMtuAndAppliesTheMinimumSize() {
        val jpeg = ByteArray(12345) { 1 }
        val summary = niuBleImageSummary(jpeg, quality = 50)
        assertEquals(50, summary.quality)
        assertEquals(12345, summary.byteCount)
        assertFalse(summary.tooSmall)
        assertEquals("01 59 00 FF 00 00 30 39 00 01 00 00", summary.metadataHex)
        assertEquals(82, summary.payloadBudget)
        assertEquals(151, summary.chunkCount)
        assertEquals(45, summary.lastChunkBytes)
        assertEquals(6, summary.ackBatches)
        assertEquals(12345, summary.sum16)
        assertEquals(89, niuBleImageSummary(jpeg, 50, protocolVersion = 10).payloadBudget)
        assertEquals(89, niuBleImageSummary(jpeg, 50, protocolVersion = 20).payloadBudget)
        assertEquals(82, niuBleImageSummary(jpeg, 50, protocolVersion = 21).payloadBudget)
        assertTrue(niuBleImageSummary(ByteArray(2047), quality = 70).tooSmall)
        assertFalse(niuBleImageSummary(ByteArray(2048), quality = 70).tooSmall)
    }
}
