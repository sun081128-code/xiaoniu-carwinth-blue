package com.example.carwithin

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuBleImageFrameTest {
    private fun hex(text: String): ByteArray =
        text.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()

    private fun checksum(bytes: ByteArray, count: Int): Byte {
        var sum = 0
        for (index in 0 until count) {
            sum = (sum + (bytes[index].toInt() and 0xFF)) and 0xFF
        }
        return sum.toByte()
    }

    private fun withV21Checksum(frame: ByteArray): ByteArray =
        frame.copyOf().also { it[it.size - 2] = checksum(it, it.size - 2) }

    private fun withLegacyChecksum(frame: ByteArray): ByteArray =
        frame.copyOf().also { it[it.size - 1] = checksum(it, it.size - 1) }

    private fun mutated(frame: ByteArray, index: Int, value: Int): ByteArray =
        frame.copyOf().also { it[index] = value.toByte() }

    private fun putUInt32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun legacyReply(header: Int, index: Int, field: ByteArray): ByteArray {
        val frame = ByteArray(1 + 4 + field.size + 1)
        frame[0] = header.toByte()
        putUInt32(frame, 1, index)
        field.copyInto(frame, 5)
        frame[frame.size - 1] = checksum(frame, frame.size - 1)
        return frame
    }

    // Test-only reversible 16-byte transform. Production code never contains this.
    private fun toyProtect(payload: ByteArray): ByteArray? =
        if (payload.size == 16) {
            ByteArray(16) { index -> (payload[index].toInt() xor 0x5A).toByte() }
        } else {
            null
        }

    private fun legacyControlFrame(
        target: Int,
        child: Int,
        protect: (ByteArray) -> ByteArray? = { toyProtect(it) },
    ): ByteArray {
        val payload = ByteArray(16)
        payload[0] = target.toByte()
        payload[1] = child.toByte()
        val protected = protect(payload)!!
        val frame = ByteArray(20)
        frame[0] = 0x01
        frame[1] = 0x8D.toByte()
        frame[2] = 0x00
        protected.copyInto(frame, 3)
        frame[19] = checksum(frame, 19)
        return frame
    }

    @Test fun v21StartAndInfoMatchGoldenBytes() {
        assertArrayEquals(
            hex("5A A5 00 0D 0D 12 01 01 01 00 02 12 34 56 78 44 96"),
            NiuBleImageFrame.start(version = 21, target = 0x12, chunkCount = 2,
                fileChecksum = 0x1234_5678L),
        )
        assertArrayEquals(
            hex("5A A5 00 13 0D 12 02 01 01 01 59 00 FF 00 00 30 39 00 01 00 00 F8 96"),
            NiuBleImageFrame.info(version = 21, target = 0x12, width = 345, height = 255,
                jpegLength = 12_345),
        )
    }

    @Test fun v21AndLegacyChunksMatchGoldenBytes() {
        val payload = hex("11 22 33")
        assertArrayEquals(
            hex("5A A5 00 0E 0D 12 03 00 00 00 01 00 03 11 22 33 99 96"),
            NiuBleImageFrame.chunk(version = 21, target = 0x12, index = 1,
                retransmit = false, payload = payload),
        )
        assertArrayEquals(
            hex("04 00 00 00 01 00 03 11 22 33 6E"),
            NiuBleImageFrame.chunk(version = 20, target = 0x12, index = 1,
                retransmit = false, payload = payload),
        )
        assertArrayEquals(
            hex("04 00 00 00 01 00 03 11 22 33 6E"),
            NiuBleImageFrame.chunk(version = 10, target = 0x12, index = 1,
                retransmit = false, payload = payload),
        )
    }

    @Test fun v21AcknowledgesAndResendReplyMatchGoldenBytes() {
        val acknowledged = NiuBleImageFrame.reply(
            version = 21,
            target = 0x12,
            frame = hex("5A A5 00 17 8D 12 03 00 00 00 1D 01 02 00 00 00 17 00 00 00 00 00 00 00 00 EF 96"),
            expectedSubtype = 0x03,
            expectedIndex = 29,
        )
        assertTrue(acknowledged is NiuBleImageFrame.Reply.Chunk)
        val chunk = acknowledged as NiuBleImageFrame.Reply.Chunk
        assertEquals(29, chunk.index)
        assertArrayEquals(hex("01 02 00 00 00 17 00 00 00 00 00 00 00 00"), chunk.field)

        assertEquals(
            NiuBleImageFrame.Reply.Retransmit(23),
            NiuBleImageFrame.reply(
                version = 21,
                target = 0x12,
                frame = hex("5A A5 00 0A 8D 12 04 00 00 00 17 00 C3 96"),
                expectedSubtype = 0x04,
                expectedIndex = 23,
            ),
        )
        assertEquals(
            NiuBleImageFrame.Reply.Accepted,
            NiuBleImageFrame.reply(
                version = 21,
                target = 0x12,
                frame = hex("5A A5 00 05 8D 12 01 A4 96"),
                expectedSubtype = 0x01,
                expectedIndex = null,
            ),
        )
        assertEquals(
            NiuBleImageFrame.Reply.Accepted,
            NiuBleImageFrame.reply(
                version = 21,
                target = 0x12,
                frame = hex("5A A5 00 05 8D 12 02 A5 96"),
                expectedSubtype = 0x02,
                expectedIndex = null,
            ),
        )
    }

    @Test fun legacyReplyMatchesTwentyByteLayout() {
        val field = hex("01 02 00 00 00 17 00 00 00 00 00 00 00 00")
        val normal = legacyReply(0x04, 23, field)
        assertArrayEquals(
            hex("04 00 00 00 17 01 02 00 00 00 17 00 00 00 00 00 00 00 00 35"),
            normal,
        )
        val acknowledged = NiuBleImageFrame.reply(20, 0x12, normal, 0x04, 23)
        assertTrue(acknowledged is NiuBleImageFrame.Reply.Chunk)
        val chunk = acknowledged as NiuBleImageFrame.Reply.Chunk
        assertEquals(23, chunk.index)
        assertArrayEquals(field, chunk.field)

        val resend = legacyReply(0x05, 23, hex("00 02 00 00 00 17 00 00 00 00 00 00 00 00"))
        assertEquals(
            NiuBleImageFrame.Reply.Retransmit(23),
            NiuBleImageFrame.reply(10, 0x12, resend, 0x05, 23),
        )
    }

    @Test fun legacyRetransmitReplyRequiresZeroStatusWithValidChecksum() {
        val error = legacyReply(0x05, 23, hex("01 02 00 00 00 17 00 00 00 00 00 00 00 00"))
        assertNull(NiuBleImageFrame.reply(20, 0x12, error, 0x05, 23))
        val ff = legacyReply(0x05, 23, hex("FF 02 00 00 00 17 00 00 00 00 00 00 00 00"))
        assertNull(NiuBleImageFrame.reply(10, 0x12, ff, 0x05, 23))
        val wrongIndex = legacyReply(0x05, 22, hex("00 02 00 00 00 17 00 00 00 00 00 00 00 00"))
        assertNull(NiuBleImageFrame.reply(20, 0x12, wrongIndex, 0x05, 23))
        assertNull(NiuBleImageFrame.reply(20, 0x12, wrongIndex.copyOf(19), 0x05, 23))
    }

    @Test fun legacyStartAndInfoMatchToyProtectedBytes() {
        assertArrayEquals(
            hex("01 0D 00 48 5B 5B 5B 5A 58 6E 0C 5A 5A 5A 5A 5A 5A 5A 5A 63"),
            NiuBleImageFrame.legacyStart(20, 0x12, 2, 0x3456, protect = ::toyProtect),
        )
        assertArrayEquals(
            hex("01 0D 00 48 5B 5B 5B 5A 58 6E 0C 5A 5A 5A 5A 5A 5A 5A 5A 63"),
            NiuBleImageFrame.legacyStart(10, 0x12, 2, 0x3456, protect = ::toyProtect),
        )
        assertArrayEquals(
            hex("01 0D 00 48 58 5B 5B 5B 03 5A A5 5A 5A 6A 63 5A 5B 5A 5A AB"),
            NiuBleImageFrame.legacyInfo(10, 0x12, 345, 255, 12_345, protect = ::toyProtect),
        )
        assertArrayEquals(
            hex("01 0D 00 48 58 5B 5B 5B 03 5A A5 5A 5A 6A 63 5A 5B 5A 5A AB"),
            NiuBleImageFrame.legacyInfo(20, 0x12, 345, 255, 12_345, protect = ::toyProtect),
        )
    }

    @Test fun legacyStartReservesMd5Low32() {
        var captured: ByteArray? = null
        val frame = NiuBleImageFrame.legacyStart(
            20, 0x12, 2, 0x3456, md5Low32 = 0x89ABCDEFL,
        ) { payload ->
            captured = payload
            payload
        }
        assertNotNull(frame)
        val payload = captured
        assertNotNull(payload)
        assertEquals(0x89.toByte(), payload!![8])
        assertEquals(0xAB.toByte(), payload[9])
        assertEquals(0xCD.toByte(), payload[10])
        assertEquals(0xEF.toByte(), payload[11])
    }

    @Test fun legacyControlHeaderCanBeOverridden() {
        val header = byteArrayOf(0x01, 0x0E, 0x00)
        val frame = NiuBleImageFrame.legacyStart(
            20, 0x12, 2, 0x3456, controlHeader = header, protect = ::toyProtect,
        )
        assertNotNull(frame)
        assertEquals(0x01.toByte(), frame!![0])
        assertEquals(0x0E.toByte(), frame[1])
        assertEquals(0x00.toByte(), frame[2])
        assertNull(
            NiuBleImageFrame.legacyStart(
                20, 0x12, 2, 0x3456, controlHeader = byteArrayOf(0x01, 0x0E),
                protect = ::toyProtect,
            ),
        )
        assertNull(
            NiuBleImageFrame.legacyInfo(
                20, 0x12, 345, 255, 12_345,
                controlHeader = byteArrayOf(0x01, 0x0E, 0x00, 0x00),
                protect = ::toyProtect,
            ),
        )
    }

    @Test fun legacyControlReplyDecodesProtectedStartAndInfo() {
        assertEquals(
            NiuBleImageFrame.Reply.Accepted,
            NiuBleImageFrame.legacyControlReply(
                version = 20,
                target = 0x12,
                expectedChild = 0x01,
                frame = hex("01 8D 00 48 5B 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 1D"),
                unprotect = ::toyProtect,
            ),
        )
        assertEquals(
            NiuBleImageFrame.Reply.Accepted,
            NiuBleImageFrame.legacyControlReply(
                version = 10,
                target = 0x12,
                expectedChild = 0x02,
                frame = hex("01 8D 00 48 58 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 1A"),
                unprotect = ::toyProtect,
            ),
        )
    }

    @Test fun legacyControlFailsClosed() {
        val startFrame = hex("01 8D 00 48 5B 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 5A 1D")
        assertArrayEquals(startFrame, legacyControlFrame(0x12, 0x01))
        assertNull(NiuBleImageFrame.legacyStart(21, 0x12, 2, 0x3456, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyStart(20, 0x100, 2, 0x3456, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyStart(20, 0x12, 0, 0x3456, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyStart(20, 0x12, 0x1_0000, 0x3456, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyStart(20, 0x12, 2, -1, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyStart(20, 0x12, 2, 0x1_0000, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyStart(20, 0x12, 2, 0x3456, protect = { null }))
        assertNull(NiuBleImageFrame.legacyStart(20, 0x12, 2, 0x3456, protect = { ByteArray(15) }))
        assertNull(NiuBleImageFrame.legacyStart(20, 0x12, 2, 0x3456, protect = {
            throw IllegalStateException("no session")
        }))
        assertNull(NiuBleImageFrame.legacyInfo(21, 0x12, 345, 255, 12_345, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyInfo(20, 0x100, 345, 255, 12_345, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyInfo(20, 0x12, 0, 255, 12_345, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyInfo(20, 0x12, 345, 0, 12_345, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyInfo(20, 0x12, 345, 255, 0, protect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyInfo(20, 0x12, 345, 255, 12_345, protect = { null }))
        assertNull(NiuBleImageFrame.legacyInfo(20, 0x12, 345, 255, 12_345, protect = { ByteArray(17) }))

        assertNull(NiuBleImageFrame.legacyControlReply(21, 0x12, 0x01, startFrame, unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x100, 0x01, startFrame, unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x03, startFrame, unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01,
            mutated(startFrame, 19, 0x00), unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01,
            withLegacyChecksum(mutated(startFrame, 2, 0x01)), unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01,
            withLegacyChecksum(mutated(startFrame, 0, 0x02)), unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01,
            withLegacyChecksum(mutated(startFrame, 1, 0x8C)), unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01,
            startFrame.copyOf(19), unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01,
            startFrame + byteArrayOf(0), unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01, startFrame, unprotect = { null }))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01, startFrame, unprotect = { ByteArray(15) }))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01, startFrame, unprotect = {
            throw IllegalStateException("no session")
        }))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x13, 0x01, startFrame, unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x02, startFrame, unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01,
            legacyControlFrame(0x13, 0x01), unprotect = ::toyProtect))
        assertNull(NiuBleImageFrame.legacyControlReply(20, 0x12, 0x01,
            legacyControlFrame(0x12, 0x02), unprotect = ::toyProtect))
    }

    @Test fun startAndInfoRejectLegacyVersions() {
        assertNull(NiuBleImageFrame.start(20, 0x12, 2, 0x1234_5678L))
        assertNull(NiuBleImageFrame.start(10, 0x12, 2, 0x1234_5678L))
        assertNull(NiuBleImageFrame.info(20, 0x12, 345, 255, 12_345))
        assertNull(NiuBleImageFrame.info(10, 0x12, 345, 255, 12_345))
    }

    @Test fun malformedV21RepliesFailClosed() {
        val ack = hex("5A A5 00 17 8D 12 03 00 00 00 1D 01 02 00 00 00 17 00 00 00 00 00 00 00 00 EF 96")
        assertNull(NiuBleImageFrame.reply(21, 0x12, mutated(ack, 25, 0x00), 0x03, 29))
        assertNull(NiuBleImageFrame.reply(21, 0x12,
            withV21Checksum(mutated(ack, 3, 0x18)), 0x03, 29))
        assertNull(NiuBleImageFrame.reply(21, 0x12,
            withV21Checksum(mutated(ack, 5, 0x13)), 0x03, 29))
        val wrongIndex = ack.copyOf()
        putUInt32(wrongIndex, 7, 30)
        assertNull(NiuBleImageFrame.reply(21, 0x12,
            withV21Checksum(wrongIndex), 0x03, 29))
        assertNull(NiuBleImageFrame.reply(21, 0x12, ack, 0x03, 23))
        assertNull(NiuBleImageFrame.reply(21, 0x12, ack, 0x03, null))
        assertNull(NiuBleImageFrame.reply(21, 0x12,
            withV21Checksum(mutated(ack, 4, 0xCD)), 0x03, 29))
        assertNull(NiuBleImageFrame.reply(21, 0x12,
            withV21Checksum(mutated(ack, 6, 0x04)), 0x03, 29))
        assertNull(NiuBleImageFrame.reply(21, 0x12,
            withV21Checksum(mutated(ack, 26, 0x97)), 0x03, 29))
        assertNull(NiuBleImageFrame.reply(21, 0x12, ack.copyOf(26), 0x03, 29))
        assertNull(NiuBleImageFrame.reply(21, 0x12, ack + byteArrayOf(0), 0x03, 29))

        val startAck = hex("5A A5 00 05 8D 12 01 A4 96")
        assertNull(NiuBleImageFrame.reply(21, 0x12,
            withV21Checksum(mutated(startAck, 3, 0x06)), 0x01, null))
        assertNull(NiuBleImageFrame.reply(21, 0x12, startAck, 0x01, 0))
        assertNull(NiuBleImageFrame.reply(21, 0x12, startAck, 0x02, null))
        assertNull(NiuBleImageFrame.reply(21, 0x13, startAck, 0x01, null))
        assertNull(NiuBleImageFrame.reply(11, 0x12, startAck, 0x01, null))
        assertNull(NiuBleImageFrame.reply(21, 0x100, startAck, 0x01, null))
    }

    @Test fun malformedLegacyRepliesFailClosed() {
        val field = hex("01 02 00 00 00 17 00 00 00 00 00 00 00 00")
        val normal = legacyReply(0x04, 23, field)
        assertNull(NiuBleImageFrame.reply(20, 0x12, mutated(normal, 19, 0x00), 0x04, 23))
        assertNull(NiuBleImageFrame.reply(20, 0x12,
            withLegacyChecksum(mutated(normal, 0, 0x06)), 0x04, 23))
        assertNull(NiuBleImageFrame.reply(20, 0x12, legacyReply(0x04, 22, field), 0x04, 23))
        assertNull(NiuBleImageFrame.reply(20, 0x12, normal.copyOf(19), 0x04, 23))
        assertNull(NiuBleImageFrame.reply(20, 0x12, normal + byteArrayOf(0), 0x04, 23))
        assertNull(NiuBleImageFrame.reply(20, 0x12, normal, 0x05, 23))
        assertNull(NiuBleImageFrame.reply(20, 0x12, normal, 0x04, null))
        assertNull(NiuBleImageFrame.reply(11, 0x12, normal, 0x04, 23))
    }

    @Test fun encodersRejectInvalidInputs() {
        assertNull(NiuBleImageFrame.start(21, 0x12, 0, 1))
        assertNull(NiuBleImageFrame.start(21, 0x12, 0x1_0000, 1))
        assertNull(NiuBleImageFrame.start(21, 0x100, 1, 1))
        assertNull(NiuBleImageFrame.start(21, 0x12, 1, -1))
        assertNull(NiuBleImageFrame.start(21, 0x12, 1, 0x1_0000_0000L))
        assertNotNull(NiuBleImageFrame.start(21, 0x12, 0xFFFF, 0xFFFF_FFFFL))

        assertNull(NiuBleImageFrame.info(21, 0x12, 0, 255, 1))
        assertNull(NiuBleImageFrame.info(21, 0x12, 345, 0, 1))
        assertNull(NiuBleImageFrame.info(21, 0x12, 345, 255, 0))
        assertNull(NiuBleImageFrame.info(21, 0x12, 0x1_0000, 255, 1))
        assertNull(NiuBleImageFrame.info(21, 0x100, 345, 255, 1))

        assertNull(NiuBleImageFrame.chunk(21, 0x12, 0, false, ByteArray(0)))
        assertNull(NiuBleImageFrame.chunk(21, 0x12, 0xFFFF, false, byteArrayOf(1)))
        assertNull(NiuBleImageFrame.chunk(21, 0x12, -1, false, byteArrayOf(1)))
        assertNull(NiuBleImageFrame.chunk(11, 0x12, 0, false, byteArrayOf(1)))
        assertNull(NiuBleImageFrame.chunk(21, 0x100, 0, false, byteArrayOf(1)))
        // The generic encoder keeps its original 512-byte frame capability for v21 too;
        // the 494-byte JPEG payload ceiling is enforced by the actual v21 send layer.
        assertNull(NiuBleImageFrame.chunk(21, 0x12, 0, false, ByteArray(498)))
        assertEquals(512, NiuBleImageFrame.chunk(21, 0x12, 0, false, ByteArray(497))!!.size)
        assertNull(NiuBleImageFrame.chunk(20, 0x12, 0, false, ByteArray(505)))
        assertEquals(512, NiuBleImageFrame.chunk(20, 0x12, 0, false, ByteArray(504))!!.size)
        assertNotNull(NiuBleImageFrame.chunk(21, 0x12, 0xFFFF - 1, true, byteArrayOf(1)))
        assertNotNull(NiuBleImageFrame.chunk(20, 0x12, 0xFFFF - 1, true, byteArrayOf(1)))
    }
}
