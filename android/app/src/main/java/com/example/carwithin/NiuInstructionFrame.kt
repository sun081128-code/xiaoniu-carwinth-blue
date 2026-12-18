package com.example.carwithin

/**
 * NIU instruction request payload and frame encoding.
 *
 * The 16-byte payload is four big-endian UInt32 values: random value, now,
 * now - 5s, and instruction id.
 *
 * Frame family: header(2) index(1) payload(16) checksum(1) = 20 bytes.
 * The `0x0122` write header is the same family used for acknowledged writes.
 * It is NOT yet confirmed against this dashboard, so the sender must treat an
 * unexpected reply as failure instead of retrying blindly.
 */
internal data class NiuInstructionFrame(
    val id: Long,
    val random: Long,
    val nowSeconds: Long,
) {
    val payload: ByteArray
        get() {
            val out = ByteArray(16)
            writeBE(out, 0, random)
            writeBE(out, 4, nowSeconds)
            writeBE(out, 8, (nowSeconds - 5).coerceAtLeast(0))
            writeBE(out, 12, id)
            return out
        }

    fun encoded(header: ByteArray = DEFAULT_HEADER): ByteArray {
        val resolved = if (header.size == 3) header else DEFAULT_HEADER
        val body = resolved + payload
        var sum = 0
        for (byte in body) sum = (sum + (byte.toInt() and 0xFF)) and 0xFF
        return body + sum.toByte()
    }

    fun hex(): String = NiuKqiCrypto.bytesToHex(encoded())

    companion object {
        /**
         * Current dashboards use `01 22 00`; callers may pass a different
         * 3-byte header to [encoded].
         */
        internal val DEFAULT_HEADER = byteArrayOf(0x01, 0x22, 0x00)

        fun create(id: Long, nowSeconds: Long = System.currentTimeMillis() / 1000L): NiuInstructionFrame {
            val random = java.security.SecureRandom().nextInt().toLong() and 0xFFFFFFFFL
            return NiuInstructionFrame(id, random, nowSeconds)
        }

        fun isAck(frame: ByteArray): Boolean =
            frame.size >= 4 && frame[0] == 0x01.toByte() &&
                (frame[1] == 0xA2.toByte() || frame[1] == 0x82.toByte())

        fun isError(frame: ByteArray): Boolean =
            frame.size >= 4 && frame[0] == 0x01.toByte() &&
                (frame[1] == 0xE2.toByte() || frame[1] == 0xC2.toByte())

        private fun writeBE(target: ByteArray, offset: Int, value: Long) {
            target[offset] = ((value ushr 24) and 0xFF).toByte()
            target[offset + 1] = ((value ushr 16) and 0xFF).toByte()
            target[offset + 2] = ((value ushr 8) and 0xFF).toByte()
            target[offset + 3] = (value and 0xFF).toByte()
        }
    }
}

/**
 * V2 communication frame (`A5 5A` container).
 *
 * Layout:
 *
 * ```
 * A5 5A | len (u16 LE) | command | 01 05 | payload | 96
 * len = payload.size + 3
 * ```
 *
 * [command] is the `dbcmd2` field code (`0x56` for projection info on V2).
 * The real payload is a 32-byte value derived from the authenticated `hexKey`;
 * until that derivation is implemented callers must supply the payload
 * explicitly.
 */
internal data class NiuV2Frame(
    val command: Int,
    val payload: ByteArray,
) {
    fun encoded(): ByteArray {
        val length = payload.size + 3
        val out = ByteArray(payload.size + 8)
        out[0] = 0xA5.toByte()
        out[1] = 0x5A.toByte()
        out[2] = (length and 0xFF).toByte()
        out[3] = ((length ushr 8) and 0xFF).toByte()
        out[4] = (command and 0xFF).toByte()
        out[5] = 0x01.toByte()
        out[6] = 0x05.toByte()
        payload.copyInto(out, 7)
        out[out.size - 1] = 0x96.toByte()
        return out
    }

    companion object {
        fun isAck(frame: ByteArray): Boolean =
            frame.size >= 5 &&
                frame[0] == 0xA5.toByte() &&
                frame[1] == 0x5A.toByte()
    }
}
