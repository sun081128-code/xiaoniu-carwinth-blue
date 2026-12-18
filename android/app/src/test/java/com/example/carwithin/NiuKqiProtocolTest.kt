package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden vectors copied from `BaesTheorem/niu-kqi` (`niu_proto.py` self-test and
 * `NIUHandshake.swift` selfTest). They pin the exact bytes on the wire; a
 * round-trip assertion alone would cancel out a wrong constant.
 */
class NiuKqiProtocolTest {
    private val key = "0123456789abcdef"
    private val zeroBlock = "00".repeat(16)

    @Test
    fun aesGoldenVector() {
        assertEquals(
            "0b9b15da4b44a0f5151dcfc4c01f35d5",
            NiuKqiCrypto.aesEncryptHex(zeroBlock, key),
        )
        assertEquals(
            zeroBlock,
            NiuKqiCrypto.aesDecryptHex("0b9b15da4b44a0f5151dcfc4c01f35d5", key),
        )
    }

    @Test
    fun crc16AndChecksumGoldenVectors() {
        assertEquals(0x0AD7, NiuKqiCrypto.crc16("deadbeef"))
        assertEquals("0ad7", NiuKqiCrypto.crc16Hex("deadbeef"))
        assertEquals("2a", NiuKqiCrypto.checksum("210009"))
        assertTrue(NiuKqiCrypto.checksumOk("210009" + "2a"))
        assertFalse(NiuKqiCrypto.checksumOk("210009" + "2b"))
    }

    @Test
    fun hexHelpersRoundTrip() {
        val text = "NIU Link 3429"
        val hex = NiuKqiCrypto.asciiToHex(text)
        assertEquals(text, String(NiuKqiCrypto.hexToBytes(hex), Charsets.UTF_8))
        assertEquals(hex, NiuKqiCrypto.bytesToHex(NiuKqiCrypto.hexToBytes(hex)))
    }

    @Test
    fun credentialsToStringNeverLeaksSecret() {
        val credentials = NiuKqiCredentials(
            bleMac = "AA:BB:CC:DD:EE:FF",
            blePassword = "super-secret-pwd",
            bleAes = "0123456789abcdef",
            protocolVersion = 20,
        )
        val rendered = credentials.toString()
        assertFalse(rendered.contains("super-secret-pwd"))
        assertFalse(rendered.contains("0123456789abcdef"))
        assertTrue(rendered.contains("protocol=20"))
    }

    @Test
    fun protocol10FullHandshakeMatchesReference() {
        val password = key
        val random = "00112233445566778899aabbccddeeff"
        val replyPlain = "11".repeat(16)
        val handshake = NiuKqiHandshake(
            password = password,
            mac = null,
            protocolVersion = 10,
            randomSource = { random },
        )

        val first = handshake.start()
        assertTrue(first is NiuKqiHandshakeOutcome.Send)
        val firstFrame = (first as NiuKqiHandshakeOutcome.Send).frameHex
        assertEquals("012301" + NiuKqiCrypto.aesEncryptHex(random, password) + firstFrame.takeLast(2), firstFrame)
        assertEquals(40, firstFrame.length)
        assertTrue(NiuKqiCrypto.checksumOk(firstFrame))

        val reply1Body = "01a3" + "00" + NiuKqiCrypto.aesEncryptHex(replyPlain, password)
        val second = handshake.accept(reply1Body + NiuKqiCrypto.checksum(reply1Body))
        assertTrue(second is NiuKqiHandshakeOutcome.Send)
        val secondFrame = (second as NiuKqiHandshakeOutcome.Send).frameHex

        val digest = NiuKqiCrypto.md5Hex(random + replyPlain + NiuKqiCrypto.asciiToHex(password))
        val expectedBody = "010300" + NiuKqiCrypto.aesEncryptHex(digest, password)
        assertEquals(expectedBody + NiuKqiCrypto.checksum(expectedBody), secondFrame)

        val okPlain = "00" + "00".repeat(15)
        val reply2Body = "0183" + "00" + NiuKqiCrypto.aesEncryptHex(okPlain, password)
        val done = handshake.accept(reply2Body + NiuKqiCrypto.checksum(reply2Body))
        assertEquals(NiuKqiHandshakeOutcome.Authorized(password), done)
    }

    @Test
    fun protocol10RejectsWrongPasswordFlag() {
        val password = key
        val handshake = NiuKqiHandshake(
            password = password,
            mac = null,
            protocolVersion = 10,
            randomSource = { "00".repeat(16) },
        )
        handshake.start()
        val firstReplyBody = "01a3" + "00" +
            NiuKqiCrypto.aesEncryptHex("11".repeat(16), password)
        val stepOne = handshake.accept(firstReplyBody + NiuKqiCrypto.checksum(firstReplyBody))
        assertTrue(stepOne is NiuKqiHandshakeOutcome.Send)
        val badPlain = "01" + "00".repeat(15)
        val replyBody = "0183" + "00" + NiuKqiCrypto.aesEncryptHex(badPlain, password)
        val outcome = handshake.accept(replyBody + NiuKqiCrypto.checksum(replyBody))
        assertTrue(outcome is NiuKqiHandshakeOutcome.Rejected)
    }

    @Test
    fun protocol10RejectsExplicitErrorHeader() {
        val handshake = NiuKqiHandshake(
            password = key,
            mac = null,
            protocolVersion = 10,
            randomSource = { "00".repeat(16) },
        )
        handshake.start()
        val body = "01c3" + "00" + "00".repeat(16)
        val outcome = handshake.accept(body + NiuKqiCrypto.checksum(body))
        assertTrue(outcome is NiuKqiHandshakeOutcome.Rejected)
    }

    @Test
    fun protocol20FirstAndSecondFramesUseExpectedHeaders() {
        val password = key
        val random = "aabbccdd"
        val handshake = NiuKqiHandshake(
            password = password,
            mac = "AA:BB:CC:DD:EE:FF",
            protocolVersion = 20,
            nowSeconds = 1_700_000_000L,
            randomSource = { random },
        )

        val first = handshake.start() as NiuKqiHandshakeOutcome.Send
        assertEquals("013401", first.frameHex.take(6))
        assertEquals(40, first.frameHex.length)
        assertTrue(NiuKqiCrypto.checksumOk(first.frameHex))

        // Vehicle side: decrypt the first key with the shared password, answer
        // with a random block encrypted under that same first key.
        val firstKey = first.frameHex.substring(6, 38)
        val replyPlain = "223344556677889900aabbccddeeff11"
        val reply1Body = "01b4" + "00" + NiuKqiCrypto.aesEncryptHex(replyPlain, firstKey)
        val second = handshake.accept(reply1Body + NiuKqiCrypto.checksum(reply1Body))
        assertTrue(second is NiuKqiHandshakeOutcome.Send)
        val secondFrame = (second as NiuKqiHandshakeOutcome.Send).frameHex
        assertEquals("011400", secondFrame.take(6))
        assertEquals(40, secondFrame.length)
        assertTrue(NiuKqiCrypto.checksumOk(secondFrame))

        val reply2Body = "019400" + NiuKqiCrypto.aesEncryptHex(zeroBlock, replyPlain)
        val ack = reply2Body + NiuKqiCrypto.checksum(reply2Body)
        val done = handshake.accept(ack) as NiuKqiHandshakeOutcome.Authorized
        val channel = NiuWindPhotoChannel(NiuLiveConnectionContext("test", 1, 20), 512) { done.sessionKeyHex }
        val protected = requireNotNull(channel.protect(ByteArray(16)))
        assertEquals(zeroBlock, NiuKqiCrypto.aesDecryptHex(NiuKqiCrypto.bytesToHex(protected), replyPlain))
        assertTrue(handshake.accept(ack) is NiuKqiHandshakeOutcome.ProtocolError)
    }

    @Test fun protocol20RequiresAnIntactConfirmationForThisSession() {
        val handshake = NiuKqiHandshake(key, null, 20)
        val first = handshake.start() as NiuKqiHandshakeOutcome.Send
        val reply = "01b400" + NiuKqiCrypto.aesEncryptHex("ab".repeat(16), first.frameHex.substring(6, 38))
        assertTrue(handshake.accept(reply + NiuKqiCrypto.checksum(reply)) is NiuKqiHandshakeOutcome.Send)
        val truncated = "019400" + "11".repeat(15)
        assertTrue(handshake.accept(truncated + NiuKqiCrypto.checksum(truncated)) is NiuKqiHandshakeOutcome.ProtocolError)
        val stale = "019400" + "11".repeat(16)
        assertTrue(handshake.accept(stale + NiuKqiCrypto.checksum(stale)) is NiuKqiHandshakeOutcome.ProtocolError)
    }

    @Test
    fun protocol20BuildsMacBoundFirstKey() {
        val mac = "AA:BB:CC:DD:EE:FF"
        val now = 1_700_000_000L
        val shifted = (now + 604_800L) and 0xFFFFFFFFL
        val body = "aabbccdd" + "%08x".format(shifted) + "aabbccddeeff"
        val sealed = body + NiuKqiCrypto.crc16Hex(body)
        assertEquals(
            NiuKqiCrypto.aesEncryptHex(sealed, key),
            NiuKqiCrypto.firstKey(key, mac, now, "aabbccdd"),
        )
    }

    @Test
    fun malformedReplyNeverThrows() {
        val handshake = NiuKqiHandshake(password = key, mac = null, protocolVersion = 20)
        handshake.start()
        val outcome = handshake.accept("zz")
        assertTrue(outcome is NiuKqiHandshakeOutcome.ProtocolError)
    }
}
