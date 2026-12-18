package com.example.carwithin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuInstructionFrameTest {
    private val frame = NiuInstructionFrame(
        id = 0x0000000CL,
        random = 0x11223344L,
        nowSeconds = 0x65A1B2C3L,
    )

    @Test
    fun payloadIsFourBigEndianWordsInOrderArrayOrder() {
        val expected = NiuKqiCrypto.hexToBytes(
            "11223344" + "65a1b2c3" + "65a1b2be" + "0000000c",
        )
        assertArrayEquals(expected, frame.payload)
    }

    @Test
    fun encodedFrameMatchesGolden() {
        // header 0122, index 00, payload, checksum = sum mod 256
        assertEquals("0122001122334465a1b2c365a1b2be0000000cca", frame.hex())
        assertEquals(20, frame.encoded().size)
    }

    @Test
    fun checksumIsByteSumModulo256() {
        val encoded = frame.encoded()
        var sum = 0
        for (index in 0 until encoded.size - 1) {
            sum = (sum + (encoded[index].toInt() and 0xFF)) and 0xFF
        }
        assertEquals(sum.toByte(), encoded.last())
    }

    @Test
    fun encodedHeaderCanBeOverridden() {
        val encoded = frame.encoded(header = byteArrayOf(0x01, 0x0E, 0x00))
        assertEquals(20, encoded.size)
        assertEquals(0x01.toByte(), encoded[0])
        assertEquals(0x0E.toByte(), encoded[1])
        assertEquals(0x00.toByte(), encoded[2])
        var sum = 0
        for (index in 0 until encoded.size - 1) {
            sum = (sum + (encoded[index].toInt() and 0xFF)) and 0xFF
        }
        assertEquals(sum.toByte(), encoded.last())
        // A malformed header falls back to the default 01 22 00.
        assertArrayEquals(frame.encoded(), frame.encoded(header = byteArrayOf(0x01)))
    }

    @Test
    fun timeWindowIsFiveSeconds() {
        val payload = frame.payload
        val now = readBE(payload, 4)
        val expire = readBE(payload, 8)
        assertEquals(5L, now - expire)
    }

    @Test
    fun ackAndErrorHeaders() {
        assertTrue(NiuInstructionFrame.isAck(byteArrayOf(0x01, 0xA2.toByte(), 0x00, 0x00)))
        assertTrue(NiuInstructionFrame.isAck(byteArrayOf(0x01, 0x82.toByte(), 0x00, 0x00)))
        assertTrue(NiuInstructionFrame.isError(byteArrayOf(0x01, 0xE2.toByte(), 0x00, 0x00)))
        assertTrue(NiuInstructionFrame.isError(byteArrayOf(0x01, 0xC2.toByte(), 0x00, 0x00)))
        assertFalse(NiuInstructionFrame.isAck(byteArrayOf(0x01, 0x23)))
    }

    private fun readBE(bytes: ByteArray, offset: Int): Long {
        return ((bytes[offset].toLong() and 0xFF) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 8) or
            (bytes[offset + 3].toLong() and 0xFF)
    }
}
