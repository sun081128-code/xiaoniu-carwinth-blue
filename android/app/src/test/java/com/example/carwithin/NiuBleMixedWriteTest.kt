package com.example.carwithin

import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuBleMixedWriteTest {
    private class FakeProvider(
        override val connectionId: Long = 7L,
        override val mtu: Int = 517,
        override val protocolVersion: Int = 20,
        override val target: Int = 0x12,
        @Volatile var ready: Boolean = true,
    ) : NiuBleMixedWriteProvider {
        var begins = 0
        var aborts = 0
        var wakes = 0
        var lastStart: NiuBleFileEvent.TransferStart? = null

        override fun isReady(): Boolean = ready
        override fun beginTransfer(start: NiuBleFileEvent.TransferStart): Boolean {
            begins++
            lastStart = start
            return ready
        }
        override fun abortTransfer(reason: String) { aborts++ }
        override fun wake() { wakes++ }
    }

    private fun settings(groupSize: Int = 30) = NiuBleSettings(
        imageWidth = 345,
        imageHeight = 255,
        minImageBytes = 0,
        mtu = 517,
        protocolVersion = 20,
        ackGroupSize = groupSize,
    )

    private fun newSession(
        provider: FakeProvider,
        ackTimeoutMillis: Long = 200L,
        queueCapacity: Int = 32,
        writeTimeoutMillis: Long = 200L,
    ) = NiuBleMixedWriteSession(
        provider = provider,
        queueCapacity = queueCapacity,
        writeCompletionTimeoutMillis = writeTimeoutMillis,
        ackTimeoutMillis = ackTimeoutMillis,
    )

    private fun frameIndex(frame: ByteArray): Int =
        ((frame[1].toInt() and 0xFF) shl 24) or
            ((frame[2].toInt() and 0xFF) shl 16) or
            ((frame[3].toInt() and 0xFF) shl 8) or
            (frame[4].toInt() and 0xFF)

    private fun isTail(index: Int, groupSize: Int, chunks: Int): Boolean {
        val groupStart = (index / groupSize) * groupSize
        return index == minOf(groupStart + groupSize - 1, chunks - 1)
    }

    private fun runTransfer(
        provider: FakeProvider,
        file: ByteArray,
        settings: NiuBleSettings,
        session: NiuBleMixedWriteSession,
        onWrite: (
            NiuBleMixedWriteSession,
            NiuBleNavigationWrite,
            Int,
            Boolean,
            Int,
        ) -> Unit = { current, write, index, tail, _ ->
            if (tail) current.receiveNotification(niuBleEncodeLegacyChunkAck(index))
            current.onWriteCompleted(write.mode, true)
        },
    ): NiuBleTransferResult? {
        val result = AtomicReference<NiuBleTransferResult?>()
        val worker = Thread {
            result.set(NiuBleFileTransfer.transfer(file, settings, session))
        }
        worker.start()
        val deadline = System.currentTimeMillis() + 5_000L
        var writes = 0
        while (worker.isAlive && System.currentTimeMillis() < deadline) {
            val write = session.nextWrite()
            if (write == null) {
                Thread.sleep(1L)
                continue
            }
            val index = frameIndex(write.frame)
            val tail = isTail(index, settings.ackGroupSize, sessionChunkCount(file, settings))
            onWrite(session, write, index, tail, writes)
            writes++
        }
        if (worker.isAlive) session.cancel("测试超时")
        worker.join(2_000L)
        assertFalse("transfer worker did not finish", worker.isAlive)
        return result.get()
    }

    private fun sessionChunkCount(file: ByteArray, settings: NiuBleSettings): Int {
        val budget = settings.payloadBudgetFor(517, 20)
        return niuBleChunkCount(file.size, budget)
    }

    private data class RecordedWrite(
        val index: Int,
        val command: Int,
        val mode: NiuBleWriteMode,
        val frame: ByteArray,
    )

    private fun runMixedRecovery(
        file: ByteArray,
        settings: NiuBleSettings,
        session: NiuBleMixedWriteSession,
        onWrite: (
            NiuBleMixedWriteSession,
            NiuBleNavigationWrite,
            Int,
            Int,
            NiuBleTransferResult?,
        ) -> Unit,
    ): Pair<NiuBleTransferResult?, List<RecordedWrite>> {
        val result = AtomicReference<NiuBleTransferResult?>()
        val writes = mutableListOf<RecordedWrite>()
        val worker = Thread {
            result.set(NiuBleFileTransfer.transfer(file, settings, session))
        }
        worker.start()
        val deadline = System.currentTimeMillis() + 5_000L
        while (worker.isAlive && System.currentTimeMillis() < deadline) {
            val write = session.nextWrite()
            if (write == null) {
                Thread.sleep(1L)
                continue
            }
            val index = frameIndex(write.frame)
            val command = write.frame[0].toInt() and 0xFF
            writes += RecordedWrite(index, command, write.mode, write.frame.copyOf())
            onWrite(session, write, index, command, result.get())
        }
        if (worker.isAlive) session.cancel("测试超时")
        worker.join(2_000L)
        assertFalse("transfer worker did not finish", worker.isAlive)
        return result.get() to writes
    }

    private fun framePayload(frame: ByteArray): ByteArray {
        val length = ((frame[5].toInt() and 0xFF) shl 8) or (frame[6].toInt() and 0xFF)
        return frame.copyOfRange(7, 7 + length)
    }

    private fun NiuBleMixedWriteSession.receiveNotification(payload: ByteArray): Boolean =
        onNotificationForGeneration(payload, connectionId)

    @Test fun earlyTailAckIsBufferedAndCannotCompleteBeforeTailCallback() {
        val provider = FakeProvider()
        val session = newSession(provider)
        val file = ByteArray(6_468) { (it * 3).toByte() }
        var sawEarly = false
        val result = runTransfer(provider, file, settings(), session) { current, write, index, tail, _ ->
            if (tail) {
                assertTrue(
                    current.onNotificationForGeneration(
                        niuBleEncodeLegacyChunkAck(index),
                        provider.connectionId,
                    ),
                )
                assertTrue(current.hasBufferedEarlyAck)
                assertFalse(current.isTailCompleted)
                sawEarly = true
            }
            current.onWriteCompleted(write.mode, true)
        }
        assertTrue(result?.reason ?: "success", result?.success == true)
        assertTrue(sawEarly)
        assertEquals(1, result!!.ackGroups)
        assertEquals(1, provider.begins)
        assertEquals(0, provider.aborts)
    }

    @Test fun tailCompletionWithoutAckFailsAndDropsPending() {
        val provider = FakeProvider()
        val session = newSession(provider, ackTimeoutMillis = 50L)
        val file = ByteArray(6_468) { it.toByte() }
        val result = runTransfer(provider, file, settings(), session) { current, write, _, _, _ ->
            current.onWriteCompleted(write.mode, true)
        }
        assertNotNull(result)
        assertFalse(result!!.success)
        assertTrue(result.reason!!.contains("超时"))
        assertEquals(0, result.ackGroups)
        assertTrue(session.lastAckError!!.contains("超时"))
        assertFalse(session.hasBufferedEarlyAck)
    }

    @Test fun wrongIndexMalformedOrStaleGenerationCannotBeAccepted() {
        val provider = FakeProvider()
        val session = newSession(provider)
        val file = ByteArray(100) { it.toByte() }
        var tested = false
        val result = runTransfer(provider, file, settings(), session) { current, write, index, tail, _ ->
            if (tail) {
                assertFalse(
                    current.onNotificationForGeneration(
                        niuBleEncodeLegacyChunkAck(index),
                        provider.connectionId + 1L,
                    ),
                )
                assertFalse(
                    current.onNotificationForGeneration(
                        niuBleEncodeLegacyChunkAck(index + 1),
                        provider.connectionId,
                    ),
                )
                assertTrue(current.lastAckError!!.contains("索引"))
                assertFalse(
                    current.onNotificationForGeneration(
                        niuBleEncodeLegacyChunkAck(index).copyOf(19),
                        provider.connectionId,
                    ),
                )
                assertTrue(current.lastAckError!!.contains("长度"))
                assertTrue(
                    current.onNotificationForGeneration(
                        niuBleEncodeLegacyChunkAck(index),
                        provider.connectionId,
                    ),
                )
                tested = true
            }
            current.onWriteCompleted(write.mode, true)
        }
        assertTrue(result?.reason ?: "success", result?.success == true)
        assertTrue(tested)
    }

    @Test fun cancellationDuringAckWaitDropsPendingAndFailsClosed() {
        val provider = FakeProvider()
        val session = newSession(provider, ackTimeoutMillis = 1_000L)
        val file = ByteArray(6_468) { it.toByte() }
        val result = runTransfer(provider, file, settings(), session) { current, write, _, tail, _ ->
            current.onWriteCompleted(write.mode, true)
            if (tail) current.cancel("测试取消")
        }
        assertNotNull(result)
        assertFalse(result!!.success)
        assertFalse(session.ready)
        assertTrue(provider.aborts >= 1)
    }

    @Test fun backpressureIsBoundedAndWriteErrorStopsAdvancing() {
        val provider = FakeProvider()
        val session = newSession(provider, queueCapacity = 2, writeTimeoutMillis = 50L)
        val start = NiuBleFileEvent.TransferStart(
            metadata = niuBleMetadata(length = 400),
            totalBytes = 400,
            chunkCount = 4,
            payloadBudget = 100,
            groupSize = 30,
        )
        assertTrue(session.send(start))
        assertTrue(session.send(NiuBleFileEvent.DataChunk(0, ByteArray(100))))
        assertTrue(session.send(NiuBleFileEvent.DataChunk(1, ByteArray(100))))
        val began = System.currentTimeMillis()
        assertFalse(session.send(NiuBleFileEvent.DataChunk(2, ByteArray(100))))
        assertTrue(System.currentTimeMillis() - began >= 30L)
        assertFalse(session.ready)
        assertNull(session.nextWrite())
        session.cancel("test")
        assertTrue(provider.aborts >= 1)
    }

    @Test fun writeErrorAbortsTransferWithoutSyntheticConfirmation() {
        val provider = FakeProvider()
        val session = newSession(provider)
        val file = ByteArray(1_500) { it.toByte() }
        val result = runTransfer(provider, file, settings(), session) { current, write, _, _, writes ->
            current.onWriteCompleted(write.mode, writes != 0)
        }
        assertNotNull(result)
        assertFalse(result!!.success)
        assertTrue(provider.aborts >= 1)
        assertFalse(session.ready)
    }

    @Test fun sizeCapRejectsOversizedPayloadAndFrame() {
        val provider = FakeProvider()
        val session = newSession(provider)
        assertFalse(
            session.send(
                NiuBleFileEvent.TransferStart(
                    metadata = niuBleMetadata(length = 600),
                    totalBytes = 600,
                    chunkCount = 2,
                    payloadBudget = NiuBleLegacyMaxPayload + 1,
                    groupSize = 30,
                ),
            ),
        )
        assertTrue(
            session.send(
                NiuBleFileEvent.TransferStart(
                    metadata = niuBleMetadata(length = 1_002),
                    totalBytes = 1_002,
                    chunkCount = 2,
                    payloadBudget = NiuBleLegacyMaxPayload,
                    groupSize = 30,
                ),
            ),
        )
        assertFalse(session.send(NiuBleFileEvent.DataChunk(0, ByteArray(502))))
        assertTrue(session.send(NiuBleFileEvent.DataChunk(0, ByteArray(501))))
        val write = session.nextWrite()!!
        assertEquals(509, write.frame.size)
        assertEquals(0x04, write.frame[0].toInt() and 0xFF)
        session.cancel("test")
    }

    @Test fun invalidLegacyFramesAreRejectedBeforeAnyWriteModeDecision() {
        val valid = NiuBleImageFrame.chunk(20, 0x12, 0, false, ByteArray(3))!!
        assertTrue(niuBleIsValidatedLegacyJpegChunk(valid))
        assertFalse(niuBleIsValidatedLegacyJpegChunk(valid.copyOf(19)))
        assertFalse(
            niuBleIsValidatedLegacyJpegChunk(
                valid.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() },
            ),
        )
        val retransmit = NiuBleImageFrame.chunk(20, 0x12, 0, true, ByteArray(3))!!
        assertTrue(niuBleIsValidatedLegacyChunk(retransmit))
        assertFalse(niuBleIsValidatedLegacyJpegChunk(retransmit))
        assertEquals(
            NiuBleWriteMode.ACKNOWLEDGED,
            niuBleAuthorizedWriteMode(NiuBleWriteMode.NO_RESPONSE, 20, true, retransmit),
        )
    }

    @Test fun mixedRecoveryForTwoMissingChunksThrough16Serializes05WritesAndReplies() {
        val provider = FakeProvider()
        val session = newSession(provider, ackTimeoutMillis = 500L)
        val file = ByteArray(8_116) { (it * 17 + 3).toByte() }
        val transferSettings = settings(groupSize = 30)
        val budget = transferSettings.payloadBudgetFor(provider.mtu, provider.protocolVersion)
        assertEquals(17, niuBleChunkCount(file.size, budget))

        val (result, writes) = runMixedRecovery(file, transferSettings, session) {
                current, write, index, command, resultNow ->
            if (command == 0x04 && index == 16) {
                current.onWriteCompleted(write.mode, true)
                assertTrue(current.receiveNotification(niuBleEncodeLegacyChunkAck(16, listOf(4, 8))))
            } else if (command == 0x05) {
                if (index == 4) {
                    current.onWriteCompleted(write.mode, true)
                    assertNull(resultNow)
                    assertNull(current.nextWrite())
                    assertTrue(current.receiveNotification(niuBleEncodeLegacyRetransmitAck(4)))
                } else {
                    assertEquals(8, index)
                    current.onWriteCompleted(write.mode, true)
                    assertNull(resultNow)
                    assertNull(current.nextWrite())
                    assertTrue(current.receiveNotification(niuBleEncodeLegacyRetransmitAck(8)))
                }
            } else {
                current.onWriteCompleted(write.mode, true)
            }
        }

        assertTrue(result?.reason ?: "success", result?.success == true)
        assertEquals(17, result!!.chunks)
        assertEquals(1, result.ackGroups)
        assertEquals(2, result.retransmits)
        assertEquals(0, provider.aborts)
        assertEquals(19, writes.size)
        assertEquals((0..16) + listOf(4, 8), writes.map { it.index })
        assertEquals(List(17) { 0x04 } + listOf(0x05, 0x05), writes.map { it.command })
        assertEquals(
            List(16) { NiuBleWriteMode.NO_RESPONSE } + List(3) { NiuBleWriteMode.ACKNOWLEDGED },
            writes.map { it.mode },
        )
        val expected4 = NiuBleImageFrame.chunk(
            20,
            provider.target,
            4,
            true,
            file.copyOfRange(4 * budget, 5 * budget),
        )!!
        val expected8 = NiuBleImageFrame.chunk(
            20,
            provider.target,
            8,
            true,
            file.copyOfRange(8 * budget, 9 * budget),
        )!!
        assertTrue(expected4.contentEquals(writes[17].frame))
        assertTrue(expected8.contentEquals(writes[18].frame))
        assertTrue(framePayload(writes[17].frame).contentEquals(file.copyOfRange(4 * budget, 5 * budget)))
        assertTrue(framePayload(writes[18].frame).contentEquals(file.copyOfRange(8 * budget, 9 * budget)))
        assertTrue(niuBleIsValidatedLegacyChunk(writes[17].frame))
        assertTrue(niuBleIsValidatedLegacyChunk(writes[18].frame))
        assertFalse(niuBleIsValidatedLegacyJpegChunk(writes[17].frame))
        assertNull(session.nextWrite())
        assertFalse(session.receiveNotification(niuBleEncodeLegacyRetransmitAck(8)))
    }

    @Test fun singleMissingTailChunkUsesOne05ReplyWithoutTailResendOrFinal04() {
        val provider = FakeProvider()
        val session = newSession(provider, ackTimeoutMillis = 500L)
        val file = ByteArray(8_116) { (it * 5 + 1).toByte() }
        val transferSettings = settings(groupSize = 30)
        val budget = transferSettings.payloadBudgetFor(provider.mtu, provider.protocolVersion)

        val (result, writes) = runMixedRecovery(file, transferSettings, session) {
                current, write, index, command, _ ->
            if (command == 0x04 && index == 16) {
                current.onWriteCompleted(write.mode, true)
                assertTrue(current.receiveNotification(niuBleEncodeLegacyChunkAck(16, listOf(16))))
            } else if (command == 0x05) {
                assertEquals(16, index)
                current.onWriteCompleted(write.mode, true)
                assertTrue(current.receiveNotification(niuBleEncodeLegacyRetransmitAck(16)))
            } else {
                current.onWriteCompleted(write.mode, true)
            }
        }

        assertTrue(result?.reason ?: "success", result?.success == true)
        assertEquals(17, result!!.chunks)
        assertEquals(1, result.ackGroups)
        assertEquals(1, result.retransmits)
        assertEquals(18, writes.size)
        assertEquals((0..16) + 16, writes.map { it.index })
        assertEquals(List(17) { 0x04 } + 0x05, writes.map { it.command })
        assertEquals(
            List(16) { NiuBleWriteMode.NO_RESPONSE } + List(2) { NiuBleWriteMode.ACKNOWLEDGED },
            writes.map { it.mode },
        )
        val expected = NiuBleImageFrame.chunk(
            20,
            provider.target,
            16,
            true,
            file.copyOfRange(16 * budget, file.size),
        )!!
        assertTrue(expected.contentEquals(writes[17].frame))
    }

    @Test fun singleMissingInteriorChunkRetryUsesOne05Reply() {
        val provider = FakeProvider()
        val session = newSession(provider, ackTimeoutMillis = 500L)
        val file = ByteArray(8_116) { (it * 7 + 2).toByte() }
        val transferSettings = settings(groupSize = 30)
        val budget = transferSettings.payloadBudgetFor(provider.mtu, provider.protocolVersion)

        val (result, writes) = runMixedRecovery(file, transferSettings, session) {
                current, write, index, command, _ ->
            if (command == 0x04 && index == 16) {
                current.onWriteCompleted(write.mode, true)
                assertTrue(current.receiveNotification(niuBleEncodeLegacyChunkAck(16, listOf(14))))
            } else if (command == 0x05) {
                assertEquals(14, index)
                current.onWriteCompleted(write.mode, true)
                assertTrue(current.receiveNotification(niuBleEncodeLegacyRetransmitAck(14)))
            } else {
                current.onWriteCompleted(write.mode, true)
            }
        }

        assertTrue(result?.reason ?: "success", result?.success == true)
        assertEquals(1, result!!.retransmits)
        assertEquals(18, writes.size)
        assertEquals((0..16) + 14, writes.map { it.index })
        val expected = NiuBleImageFrame.chunk(
            20,
            provider.target,
            14,
            true,
            file.copyOfRange(14 * budget, 15 * budget),
        )!!
        assertTrue(expected.contentEquals(writes[17].frame))
    }

    @Test fun retryReplyRejectsMalformedWrongCommandIndexStatusChecksumGenerationAndStale() {
        val provider = FakeProvider()
        val session = newSession(provider, ackTimeoutMillis = 500L)
        val file = ByteArray(8_116) { (it * 9 + 4).toByte() }
        val transferSettings = settings(groupSize = 30)
        val valid = niuBleEncodeLegacyRetransmitAck(14)
        var tested = false

        val (result, writes) = runMixedRecovery(file, transferSettings, session) {
                current, write, index, command, resultNow ->
            if (command == 0x04 && index == 16) {
                current.onWriteCompleted(write.mode, true)
                assertTrue(current.receiveNotification(niuBleEncodeLegacyChunkAck(16, listOf(14))))
            } else if (command == 0x05) {
                assertEquals(14, index)
                assertFalse(
                    current.onNotificationForGeneration(valid, provider.connectionId + 1L),
                )
                assertFalse(current.receiveNotification(niuBleEncodeLegacyChunkAck(14)))
                assertTrue(current.lastAckError!!.contains("命令"))
                assertFalse(current.receiveNotification(niuBleEncodeLegacyRetransmitAck(15)))
                assertTrue(current.lastAckError!!.contains("索引"))
                assertFalse(current.receiveNotification(valid.copyOf(19)))
                assertTrue(current.lastAckError!!.contains("长度"))
                val badChecksum = valid.copyOf().also { it[19] = (it[19] + 1).toByte() }
                assertFalse(current.receiveNotification(badChecksum))
                assertTrue(current.lastAckError!!.contains("校验和"))
                val badStatus = valid.copyOf().also {
                    it[5] = 1
                    it[19] = niuBleAdditiveChecksum(it, 19)
                }
                assertFalse(current.receiveNotification(badStatus))
                assertTrue(current.lastAckError!!.contains("保留"))
                val badReserved = valid.copyOf().also {
                    it[18] = 1
                    it[19] = niuBleAdditiveChecksum(it, 19)
                }
                assertFalse(current.receiveNotification(badReserved))
                assertFalse(current.hasBufferedEarlyRetryAck)
                assertFalse(current.isRetryCompleted)
                assertNull(resultNow)
                // A valid early 05 is buffered but cannot complete before the write callback.
                assertTrue(current.receiveNotification(valid))
                assertTrue(current.hasBufferedEarlyRetryAck)
                assertFalse(current.isRetryCompleted)
                assertNull(resultNow)
                assertNull(current.nextWrite())
                assertFalse(current.receiveNotification(valid))
                current.onWriteCompleted(write.mode, true)
                tested = true
            } else {
                current.onWriteCompleted(write.mode, true)
            }
        }

        assertTrue(result?.reason ?: "success", result?.success == true)
        assertTrue(tested)
        assertEquals(1, result!!.retransmits)
        assertEquals(18, writes.size)
        assertEquals((0..16) + 14, writes.map { it.index })
        assertFalse(session.receiveNotification(valid))
        assertNull(session.nextWrite())
    }

    @Test fun retryTimeoutAndWriteFailureStopBeforeNextMissingAndNeverSucceed() {
        val file = ByteArray(8_116) { (it * 11 + 5).toByte() }
        val transferSettings = settings(groupSize = 30)

        val timeoutProvider = FakeProvider()
        val timeoutSession = newSession(
            timeoutProvider,
            ackTimeoutMillis = 25L,
            writeTimeoutMillis = 200L,
        )
        val (timeoutResult, timeoutWrites) = runMixedRecovery(
            file,
            transferSettings,
            timeoutSession,
        ) { current, write, index, command, _ ->
            if (command == 0x04 && index == 16) {
                current.onWriteCompleted(write.mode, true)
                assertTrue(current.receiveNotification(niuBleEncodeLegacyChunkAck(16, listOf(4, 8))))
            } else if (command == 0x05) {
                assertEquals(4, index)
                current.onWriteCompleted(write.mode, true)
            } else {
                current.onWriteCompleted(write.mode, true)
            }
        }
        assertNotNull(timeoutResult)
        assertFalse(timeoutResult!!.success)
        assertTrue(timeoutResult.reason!!.contains("超时"))
        assertEquals((0..16) + 4, timeoutWrites.map { it.index })
        assertTrue(timeoutSession.lastAckError!!.contains("超时"))

        val failProvider = FakeProvider()
        val failSession = newSession(failProvider)
        val (failResult, failWrites) = runMixedRecovery(file, transferSettings, failSession) {
                current, write, index, command, _ ->
            if (command == 0x04 && index == 16) {
                current.onWriteCompleted(write.mode, true)
                assertTrue(current.receiveNotification(niuBleEncodeLegacyChunkAck(16, listOf(4, 8))))
            } else if (command == 0x05) {
                assertEquals(4, index)
                current.onWriteCompleted(write.mode, false)
            } else {
                current.onWriteCompleted(write.mode, true)
            }
        }
        assertNotNull(failResult)
        assertFalse(failResult!!.success)
        assertEquals((0..16) + 4, failWrites.map { it.index })
        assertTrue(failProvider.aborts >= 1)
        assertFalse(failSession.ready)
    }

    @Test fun cancellationDuringRetryWaitFailsClosedAndDropsPending() {
        val provider = FakeProvider()
        val session = newSession(provider, ackTimeoutMillis = 1_000L)
        val file = ByteArray(8_116) { it.toByte() }
        val transferSettings = settings(groupSize = 30)
        val (result, writes) = runMixedRecovery(file, transferSettings, session) {
                current, write, index, command, _ ->
            if (command == 0x04 && index == 16) {
                current.onWriteCompleted(write.mode, true)
                assertTrue(current.receiveNotification(niuBleEncodeLegacyChunkAck(16, listOf(4, 8))))
            } else if (command == 0x05) {
                assertEquals(4, index)
                current.onWriteCompleted(write.mode, true)
                current.cancel("测试取消")
            } else {
                current.onWriteCompleted(write.mode, true)
            }
        }
        assertNotNull(result)
        assertFalse(result!!.success)
        assertEquals((0..16) + 4, writes.map { it.index })
        assertFalse(session.ready)
        assertTrue(provider.aborts >= 1)
    }

    @Test fun providerControlsRemainAcknowledgedAndVersion21KeepsOldPath() {
        assertTrue(newSession(FakeProvider()).supportsMixedLegacyRetransmitAcks)
        val provider = FakeProvider(protocolVersion = 21)
        val session = newSession(provider)
        assertFalse(session.supportsMixedLegacyRetransmitAcks)
        val result = NiuBleFileTransfer.transfer(
            ByteArray(100),
            settings().copy(protocolVersion = 21),
            session,
        )
        assertFalse(result.success)
        // The bridge intentionally refuses 21 before any protected control write.
        assertEquals(0, provider.begins)
        assertEquals(0, provider.aborts)
    }

    @Test fun version21BridgeRejectsPayloadBudgetsAbove494BytePayloadCap() {
        val provider = object : NiuBleMixedWriteProvider {
            override val connectionId = 7L
            override val mtu = 517
            override val protocolVersion = 21
            override val target = 0x12
            override val navigationModule: NiuBleNavigationModule = object : NiuBleNavigationModule {
                override val checksum = NiuNavigationChecksumCapability(v3 = true, v4 = false)
                override val supportsV21 = true
            }
            override fun isReady() = true
            override fun beginTransfer(start: NiuBleFileEvent.TransferStart) = true
            override fun abortTransfer(reason: String) = Unit
            override fun wake() = Unit
        }
        val session = NiuBleMixedWriteSession(provider)
        val metadata = niuBleMetadata(345, 255, 100)
        fun start(budget: Int) = NiuBleFileEvent.TransferStart(
            metadata = metadata,
            totalBytes = 100,
            chunkCount = niuBleChunkCount(100, budget),
            payloadBudget = budget,
            groupSize = 30,
            fileChecksum = NiuNavigationFileChecksum(
                protocolVersion = 21,
                target = 0x12,
                kind = NiuNavigationChecksumKind.SUM16,
                value = 1,
            ),
        )
        assertFalse(session.send(start(NiuBleV21MaxPayload + 1)))
        assertNull(session.nextWrite())
        assertTrue(session.ready)
    }

    @Test fun cancelClearsStartingControlAndIgnoresLateCallbacks() {
        val module = object : NiuBleNavigationModule {
            override val checksum = NiuNavigationChecksumCapability(v3 = true, v4 = false)
            override fun protect(block: ByteArray) = block.copyOf()
            override fun unprotect(block: ByteArray) = block.copyOf()
        }
        val provider = object : NiuBleMixedWriteProvider {
            override val connectionId = 7L
            override val mtu = 517
            override val protocolVersion = 20
            override val target = 0x12
            override val navigationModule: NiuBleNavigationModule = module
            var aborts = 0
            override fun isReady() = true
            override fun beginTransfer(start: NiuBleFileEvent.TransferStart) = true
            override fun abortTransfer(reason: String) { aborts++ }
            override fun wake() = Unit
        }
        val session = NiuBleMixedWriteSession(provider, writeCompletionTimeoutMillis = 5_000L)
        val metadata = niuBleMetadata(345, 255, 100)
        val result = AtomicReference<Boolean?>()
        val worker = Thread {
            result.set(session.send(NiuBleFileEvent.TransferStart(
                metadata = metadata,
                totalBytes = 100,
                chunkCount = 1,
                payloadBudget = 100,
                groupSize = 30,
                fileChecksum = NiuNavigationFileChecksum(
                    protocolVersion = 20,
                    target = 0x12,
                    kind = NiuNavigationChecksumKind.SUM16,
                    value = 1,
                ),
            )))
        }
        worker.start()
        val deadline = System.currentTimeMillis() + 2_000L
        var write: NiuBleNavigationWrite? = null
        while (write == null && System.currentTimeMillis() < deadline) {
            write = session.nextWrite()
            if (write == null) Thread.sleep(1L)
        }
        assertNotNull(write)
        assertTrue(session.ready)
        session.cancel("用户停止")
        assertFalse(session.ready)
        assertFalse(session.onNotificationForGeneration(byteArrayOf(1, 2, 3), provider.connectionId))
        session.onWriteCompleted(write!!.mode, true)
        worker.join(1_000L)
        assertFalse(worker.isAlive)
        assertEquals(false, result.get())
        assertTrue(provider.aborts >= 1)
        assertNull(session.nextWrite())
    }
}
