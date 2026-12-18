package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class NiuNavigationSessionTest {
    @Test fun windPhotoUsesNegotiatedAttCapacityAndBothRepliesBeforeData() {
        val file = jpeg(entropy = ByteArray(7677 - jpeg(entropy = byteArrayOf()).size) { 1 })
        assertEquals(7677, file.size)
        for (limit in listOf(501, 300)) {
            val settings = NiuPhotoOptions(values = mapOf(NiuPhotoField.PAYLOAD to limit)).applyTo(NiuBleSettings())
            val channel = NiuWindPhotoChannel(NiuLiveConnectionContext("test", 42, 20), 512) { "ab".repeat(16) }
            val chunks = niuBleChunkCount(file.size, limit)
            val data = java.io.ByteArrayOutputStream()
            val startup = mutableListOf<Int>()
            var controls = 0
            var received = 0
            lateinit var session: NiuBleMixedWriteSession
            val peer = object : NiuBleMixedWriteProvider by channel {
                override fun wake() {
                    val write = session.nextWrite() ?: return
                    val frame = write.frame
                    session.onWriteCompleted(write.mode, true)
                    if (frame[0].toInt() == 1) {
                        val body = requireNotNull(channel.unprotect(frame.copyOfRange(3, 19)))
                        val command = frame[1].toInt()
                        if (command == 0x22 || command == 0x21) {
                            startup += command
                            assertEquals(0x44, body[0].toInt())
                            assertEquals(if (command == 0x22) 4 else 5, body[2].toInt())
                            assertEquals(if (command == 0x22) 12 else 0, body[6].toInt())
                            val response = frame.copyOf(19).apply { this[1] = (command + 0x80).toByte() }
                            val reply = response + response.sum().toByte()
                            assertFalse(session.onNotificationForGeneration(reply, 41L))
                            assertFalse(session.onNotificationForGeneration(response + (response.sum()+1).toByte(), 42L))
                            assertTrue(session.onNotificationForGeneration(reply, 42L))
                            assertFalse(session.onNotificationForGeneration(reply, 42L))
                            return
                        }
                        assertEquals(listOf(0x22, 0x21), startup)
                        assertEquals(++controls, body[1].toInt())
                        if (controls == 1) assertEquals(chunks, body[5].toInt())
                        val reply = frame.copyOf(19).apply { this[1] = 0x8D.toByte() }
                        assertTrue(session.onNotificationForGeneration(reply + reply.sum().toByte(), 42L))
                    } else {
                        assertEquals(2, controls)
                        assertTrue(niuBleIsValidatedLegacyJpegChunk(frame))
                        assertEquals(minOf(limit, file.size - data.size()), frame.size - 8)
                        data.write(frame, 7, frame.size - 8)
                        if (++received == chunks) {
                            assertEquals(NiuBleWriteMode.ACKNOWLEDGED, write.mode)
                            val reply = byteArrayOf(4) + frame.copyOfRange(1, 5) +
                                niuBleEncodeInnerAck((chunks - 1).toLong(), emptyList())
                            assertTrue(session.onNotificationForGeneration(reply + reply.sum().toByte(), 42L))
                        }
                    }
                }
            }
            session = NiuBleMixedWriteSession(peer)
            repeat(2) {
                received = 0
                controls = 0
                data.reset()
                assertTrue(NiuBleFileTransfer.transfer(file, settings, session).success)
                assertEquals(chunks, received)
                assertArrayEquals(file, data.toByteArray())
            }
        }
    }

    @Test fun rejectedOrSilentEntryNeverReleasesImageControls() {
        for (reject in listOf(false, true)) {
            val channel = NiuWindPhotoChannel(NiuLiveConnectionContext("test", 42, 20), 512) { "cd".repeat(16) }
            lateinit var session: NiuBleMixedWriteSession
            var writes = 0
            var time = 0L
            val peer = object : NiuBleMixedWriteProvider by channel {
                override fun wake() {
                    val write = session.nextWrite() ?: return
                    assertEquals(1, ++writes)
                    assertEquals(0x22, write.frame[1].toInt())
                    session.onWriteCompleted(write.mode, true)
                    val response = write.frame.copyOf(19).apply { this[1] = (if (reject) 0xC2 else 0xA1).toByte() }
                    assertFalse(session.onNotificationForGeneration(response + response.sum().toByte(), 42L))
                    time += 4000
                }
            }
            session = NiuBleMixedWriteSession(peer, clockMillis = { time })
            val result = NiuBleFileTransfer.transfer(jpeg(), NiuPhotoOptions().applyTo(NiuBleSettings()), session)
            assertFalse(result.success)
            assertEquals(1, writes)
            assertTrue(session.lastAckError.orEmpty().startsWith("进入图片导航"))
            assertFalse(session.ready)
        }
    }

    @Test fun cadenceAndLimits() {
        assertEquals(listOf(500L,500L,500L,500L,170L,170L,200L,200L,250L,250L,320L,320L,500L),
            listOf(null,Double.NaN,-1.0,0.0,1.0,10.0,10.1,20.0,20.1,25.0,25.1,30.0,31.0).map(::niuMapIntervalMs))
        assertTrue(NIU_MAP_FPS in niuFrameRateOptions)
        val bytes = "123456789".toByteArray()
        assertEquals(NiuNavigationChecksumListing(477, 0x4B37, 0x2DFD2D88L), niuBleNavigationChecksumListing(bytes))
        assertNull(NiuNavigationChecksumCapability.UNKNOWN.resolve(21, bytes))
        for (v3 in listOf(true,false)) {
            val c = NiuNavigationChecksumCapability(v3,true).resolve(20, bytes)!!
            assertEquals(if (v3) 0x12 else 0x25, c.target)
            assertEquals(0x2D88L, c.valueFor(20))
        }
        fun budget(m: Int, v: Int, g: Int) =
            (niuBleNavigationBudget(m,v,g) as? NiuBleNavigationBudgetResult.Usable)?.budget
        assertEquals(501, budget(517,20,514))
        assertEquals(185, budget(512,21,200))
        assertEquals(227, budget(247,21,509))
        assertEquals(494, budget(517,21,514))
        assertEquals(492, budget(512,21,514))
        assertNull(budget(22,21,509))
        assertNull(budget(512,20,8))
    }

    private class Link(override val protocolVersion: Int) : NiuBleMixedWriteProvider {
        override val connectionId = 42L
        override val mtu = 512
        override val target = 0x12
        var connected = true
        var syncing: Boolean? = null
        var status = 0
        var rejection = 0
        var baud = NiuPhotoPreparation.UNKNOWN
        val probes = mutableListOf<NiuBaudProbe>()
        var replyTimeout = false
        var autoRead = true
        var clockOffset = 0L
        var nav = NiuPhotoPreparation.UNKNOWN
        var hid: Boolean? = null
        val steps = mutableListOf<String>()
        var aborts = 0
        var failInfo = false
        var skipReply = 0
        val order = mutableListOf<Int>()
        val lengths = mutableListOf<Int>()
        val headers = mutableListOf<ByteArray>()
        override val navigationModule = object : NiuBleNavigationModule {
            override val checksum = NiuNavigationChecksumCapability(true, false)
            override val taskMtu = 517
            override val synchronizingBaudRate get() = syncing
            override val baudPreparation get() = baud
            override val navigationPreparation get() = nav
            override val hidBacklink get() = hid
            override val baudReplyTimedOut get() = replyTimeout
            override fun readBaudStatus(probe: NiuBaudProbe): Boolean {
                probes.add(probe)
                if (autoRead) probe.complete(connectionId, if (probes.size == 1) 0 else 1 shl 30)
                return true
            }
            override fun requestBaudSync() { steps.add("baud") }
            override fun requestNavigationStart() { steps.add("nav") }
            override fun controlStatus(child: Int, decoded: ByteArray): Int = status
            override val supportsV21 = true
            override fun protect(block: ByteArray) = block.map { (it.toInt() xor 0x55).toByte() }.toByteArray()
            override fun unprotect(block: ByteArray) = protect(block)
        }
        override fun isReady() = connected
        override fun abortTransfer(reason: String) { aborts++ }
        override fun beginTransfer(start: NiuBleFileEvent.TransferStart) = error("Expected two controls")
        var now = 0L
        var expireAt = 0
        var silentAfterWrite = false
        val session = NiuBleMixedWriteSession(this, writeCompletionTimeoutMillis = 250L,
            clockMillis = { if (expireAt == 0) System.nanoTime() / 1_000_000L + clockOffset else now })
        private var tail = 0
        override fun wake() {
            val write = session.nextWrite() ?: return
            val frame = write.frame
            val v21 = protocolVersion == 21
            val child = if (v21) frame[6].toInt() else if (frame[0].toInt() == 1) {
                navigationModule.unprotect(frame.copyOfRange(3,19))!![1].toInt()
            } else 3
            order += child
            if (child == expireAt) {
                if (silentAfterWrite) session.onWriteCompleted(write.mode, true)
                now += 4_000L
                if (!silentAfterWrite) session.onWriteCompleted(write.mode, true)
                return
            }
            val payload = if (v21) frame.copyOfRange(7, frame.size-2) else if (child == 3)
                frame.copyOfRange(1,frame.size-1) else navigationModule.unprotect(frame.copyOfRange(3,19))!!.copyOfRange(2,16)
            if (child == 1) tail = (niuBleBeU32(payload,0).toInt() and 65535) - 1
            val index = if (child == 3) niuBleBeU32(payload,0).toInt() else -1
            if (child == 3) lengths += payload.size - 6 else headers += payload
            if (child == 2 && failInfo) {
                connected = false
                session.onWriteCompleted(write.mode, true)
                return
            }
            if (child != 3 || index == tail) {
                val reply = if (v21) {
                    val body = if (child == 3) payload.copyOfRange(0,4) + niuBleEncodeInnerAck(index.toLong(), emptyList()) else byteArrayOf()
                    val prefix = byteArrayOf(0x5A,0xA5.toByte(),0,(5+body.size).toByte(),0x8D.toByte(),target.toByte(),child.toByte()) + body
                    prefix + byteArrayOf(prefix.sum().toByte(),0x96.toByte())
                } else if (child < 3) {
                    val prefix = frame.copyOf(19).apply { this[1] = (if (rejection == child) 0xCD else 0x8D).toByte() }
                    prefix + prefix.sum().toByte()
                } else {
                    val prefix = byteArrayOf(4) + payload.copyOfRange(0,4) + niuBleEncodeInnerAck(index.toLong(), emptyList())
                    prefix + prefix.sum().toByte()
                }
                assertFalse(session.onNotificationForGeneration(reply, 41L))
                assertFalse(session.onNotificationForGeneration(reply.copyOf(reply.size-1), 42L))
                if (child != skipReply) {
                    if (rejection == child || status != 0) {
                        assertFalse(session.onNotificationForGeneration(reply, 42L))
                        return
                    }
                    assertTrue(session.onNotificationForGeneration(reply, 42L))
                    if (child < 3) assertFalse(session.onNotificationForGeneration(reply, 42L))
                }
            }
            session.onWriteCompleted(write.mode,true)
        }
    }

    @Test fun consecutiveImagesRequireFreshControlsAndMetadata() {
        for (version in listOf(10,20,21)) {
            val link = Link(version)
            for (length in listOf(8086,3180)) {
                val data = ByteArray(length) { it.toByte() }
                val result = NiuBleFileTransfer.transfer(data, NiuBleSettings(), link.session)
                assertTrue(result.reason, result.success)
                assertEquals(length, link.lengths.sum())
                val chunks = link.lengths.size
                assertEquals(listOf(1,2) + List(chunks) { 3 }, link.order)
                assertEquals(length.toLong(), niuBleBeU32(link.headers.last(), 6))
                assertEquals(niuBleSum16(data).toLong(), result.checksumValue)
                if (length == 8086 && version < 21) {
                    assertEquals(17, chunks)
                    assertEquals(70, link.lengths.last())
                }
                link.order.clear()
                link.lengths.clear()
            }
        }
    }

    @Test fun successfulGattWritesAloneNeverReleaseTheFirstImage() {
        for (version in listOf(10, 20, 21)) for (missing in 1..2) {
            val link = Link(version).apply { skipReply = missing }
            assertFalse(NiuBleFileTransfer.transfer(ByteArray(3000), NiuBleSettings(), link.session).success)
            assertEquals((1..missing).toList(), link.order)
            assertTrue(link.lengths.isEmpty())
        }
    }

    @Test fun prepareOncePerGrantAndRequireReadiness() {
        for (hid in listOf(false, true)) {
            val link = Link(20).apply {
                this.hid = hid
                baud = NiuPhotoPreparation.REQUIRED
                nav = NiuPhotoPreparation.REQUIRED
            }
            val startup = NiuPhotoStartup(42) { link.now }
            fun attempt() = startup.blocked(link.navigationModule, request = true) == null
            repeat(2) { assertFalse(attempt()) }
            assertEquals(if (hid) listOf("nav") else listOf("baud"), link.steps)
            link.baud = NiuPhotoPreparation.READY
            assertFalse(attempt())
            link.now += 2000
            assertFalse(attempt())
            assertEquals(if (hid) 0 else 2, link.probes.size)
            assertEquals(if (hid) listOf("nav") else listOf("baud","nav"), link.steps)
            assertTrue(link.order.isEmpty())
            link.nav = NiuPhotoPreparation.READY
            assertTrue(attempt())
        }
    }

    @Test fun automaticallyContinueAfterConfirmedPreparation() {
        val link = Link(20).apply {
            baud = NiuPhotoPreparation.REQUIRED
            nav = NiuPhotoPreparation.REQUIRED
        }
        val result = NiuBleFileTransfer.transfer(ByteArray(3000), NiuBleSettings(), link.session, isCancelled = {
            if (link.steps == listOf("baud")) {
                link.baud = NiuPhotoPreparation.READY
                link.clockOffset += 2000L
            }
            if (link.steps == listOf("baud", "nav")) link.nav = NiuPhotoPreparation.READY
            false
        })
        assertTrue(result.success)
        assertEquals(listOf("baud", "nav"), link.steps)
        assertEquals(listOf(1, 2), link.order.take(2))
    }

    @Test fun baudReadbackIsFreshBoundToGrantAndNeverInferredFromWrite() {
        for (timeout in listOf(false, true)) {
            val link = Link(20).apply { baud = NiuPhotoPreparation.REQUIRED; autoRead = false }
            val startup = NiuPhotoStartup(42) { link.now }
            fun poll() = startup.blocked(link.navigationModule, true)
            assertNotNull(poll())
            link.probes.single().complete(41, 0)
            assertNotNull(poll())
            assertTrue(link.steps.isEmpty())
            link.probes.single().complete(42, 0)
            assertNotNull(poll())
            link.baud = if (timeout) NiuPhotoPreparation.FAILED else NiuPhotoPreparation.READY
            link.replyTimeout = timeout
            assertNotNull(poll())
            link.now = if (timeout) 1199L else 1999L
            assertNotNull(poll())
            assertEquals(1, link.probes.size)
            link.now++
            assertNotNull(poll())
            assertEquals(2, link.probes.size)
            link.probes.first().complete(42, 1 shl 30)
            link.probes.last().complete(43, 1 shl 30)
            assertNotNull(poll())
            link.probes.last().complete(42, 1 shl 30)
            assertNull(poll())
            assertNull(poll())
            assertEquals(listOf("baud"), link.steps)
        }
    }

    @Test fun baudAlreadyEnabledOrStillOffOrCancelled() {
        for (case in 0..2) {
            val link = Link(20).apply { baud = NiuPhotoPreparation.REQUIRED; autoRead = false }
            val startup = NiuPhotoStartup(42) { link.now }
            fun poll() = startup.blocked(link.navigationModule, true)
            assertNotNull(poll())
            link.probes.single().complete(42, if (case == 0) 1 shl 30 else 0)
            if (case == 0) {
                assertNull(poll())
                assertTrue(link.steps.isEmpty())
            } else {
                assertNotNull(poll())
                link.baud = NiuPhotoPreparation.READY
                assertNotNull(poll())
                link.now = 2000
                assertNotNull(poll())
                if (case == 2) startup.cancelBaud()
                link.probes.last().complete(42, if (case == 2) 1 shl 30 else 1)
                assertNotNull(poll())
                assertFalse(startup.waiting)
                assertEquals(listOf("baud"), link.steps)
            }
        }
    }

    @Test fun noSwitchOnUnknownCapabilityOrAfterReadTimeout() {
        val link = Link(20).apply { autoRead = false }
        assertNull(link.session.awaitPhotoPreparation({ false }) {})
        assertTrue(link.probes.isEmpty())
        link.baud = NiuPhotoPreparation.REQUIRED
        val reason = link.session.awaitPhotoPreparation({ false }) {}
        assertTrue(reason?.contains("超时") == true)
        link.probes.single().complete(42, 0)
        assertNotNull(link.session.awaitPhotoPreparation({ false }) {})
        assertTrue(link.steps.isEmpty())
        assertTrue(link.order.isEmpty())
    }

    @Test fun lostPreparationOrCancellationStopsBeforeFirstControl() {
        for (cancel in listOf(true, false)) {
            val link = Link(20).apply { baud = NiuPhotoPreparation.REQUIRED }
            val result = NiuBleFileTransfer.transfer(ByteArray(3000), NiuBleSettings(), link.session, isCancelled = {
                if (link.steps.isNotEmpty()) link.baud = NiuPhotoPreparation.UNKNOWN
                cancel && link.steps.isNotEmpty()
            })
            assertFalse(result.success)
            assertTrue(link.order.isEmpty())
        }
    }

    @Test fun validatedStatusIsBoundToCommandAndTarget() {
        for (command in listOf(0xCD, 0x8D)) {
            val prefix = byteArrayOf(0x5A, 0xA5.toByte(), 0, 6, command.toByte(), 0x12, 2, 6)
            val frame = prefix + byteArrayOf(prefix.sum().toByte(), 0x96.toByte())
            assertTrue(NiuBleImageFrame.controlFailure21(frame, 0x12, 2)?.contains("图片信息") == true)
            assertNull(NiuBleImageFrame.reply(21, 0x12, frame, 2, null))
            assertNull(NiuBleImageFrame.controlFailure21(frame, 0x25, 2))
            assertNull(NiuBleImageFrame.controlFailure21(frame, 0x12, 1))
            frame[7] = 0
            assertNull(NiuBleImageFrame.controlFailure21(frame, 0x12, 2))
        }
    }

    @Test fun negativeControlOrBusinessFailureCannotReleaseData() {
        for (child in 0..2) {
            val link = Link(20).apply { rejection = child; status = if (child == 0) 1 else 0 }
            assertFalse(NiuBleFileTransfer.transfer(ByteArray(3000), NiuBleSettings(), link.session).success)
            assertTrue(link.lengths.isEmpty())
            assertTrue(link.session.lastAckError.orEmpty().contains("异常"))
        }
    }

    @Test fun speedSyncBlocksStartOnlyWhilePending() {
        val link = Link(21).apply { syncing = true }
        assertFalse(NiuBleFileTransfer.transfer(ByteArray(3000), NiuBleSettings(), link.session).success)
        assertTrue(link.order.isEmpty())
        link.syncing = false
        assertTrue(NiuBleFileTransfer.transfer(ByteArray(3000), NiuBleSettings(), link.session).success)
        assertEquals(listOf(1, 2), link.order.take(2))
    }

    @Test fun photoDeadlineRejectsLateControlAndNeverReleasesData() {
        for (version in listOf(10, 20, 21)) for (control in 1..2) {
            val link = Link(version).apply { expireAt = control }
            assertFalse(NiuBleFileTransfer.transfer(ByteArray(3000), NiuBleSettings(), link.session).success)
            assertEquals((1..control).toList(), link.order)
            assertTrue(link.lengths.isEmpty())
            assertFalse(link.session.ready)
            assertEquals(0, link.session.queuedWrites)
            val expected = if (control == 1) "开始传输" else "图片信息"
            assertTrue(link.session.lastAckError.orEmpty().startsWith(expected))
            assertTrue(link.session.lastAckError.orEmpty().contains("等待系统写入完成"))
            link.session.cancel()
            assertEquals(1, link.aborts)
            assertTrue(link.session.nextWrite() == null)
        }
    }

    @Test fun completedWriteWithoutBusinessReplyStopsAtTheCorrectStage() {
        for (child in 1..2) {
            val link = Link(20).apply { expireAt = child; silentAfterWrite = true }
            val result = NiuBleFileTransfer.transfer(ByteArray(7677), NiuBleSettings(), link.session)
            assertFalse(result.success)
            assertTrue(link.lengths.isEmpty())
            val stage = if (child == 1) "开始传输" else "图片信息"
            assertTrue(link.session.lastAckError.orEmpty().startsWith(stage + " · 系统写入完成，未收到仪表业务确认"))
        }
    }

    @Test fun timeoutFailureUsesOneBoundedRereadThenFallsBackOnlyToConfirmedOriginalRate() {
        val link = Link(20).apply { baud = NiuPhotoPreparation.REQUIRED; autoRead = false }
        val startup = NiuPhotoStartup(42) { link.now }
        fun poll() = startup.blocked(link.navigationModule, true)
        assertNotNull(poll())
        link.probes.single().complete(42, 0)
        assertNotNull(poll())
        assertEquals(listOf("baud"), link.steps)
        link.baud = NiuPhotoPreparation.FAILED
        link.replyTimeout = true
        assertNotNull(poll())
        link.now = 1199L
        assertNotNull(poll())
        assertEquals(1, link.probes.size)
        link.now = 1200L
        assertNotNull(poll())
        assertEquals(2, link.probes.size)
        link.probes.last()!!.complete(42, 0)
        assertNotNull(poll())
        link.now = 1499L
        assertNotNull(poll())
        assertEquals(2, link.probes.size)
        link.now = 1500L
        assertNotNull(poll())
        assertEquals(3, link.probes.size)
        link.probes.last()!!.complete(42, 0)
        assertNull(poll())
        assertNull(poll())
        assertEquals(listOf("baud"), link.steps)
        assertTrue(startup.baudNote.contains("回退原速"))
        assertEquals(3, link.probes.size)
    }

    @Test fun timeoutWithoutFreshOriginalReadbackFailsClosedAndCancellationStopsReads() {
        val link = Link(20).apply { baud = NiuPhotoPreparation.REQUIRED; autoRead = false }
        val startup = NiuPhotoStartup(42) { link.now }
        fun poll() = startup.blocked(link.navigationModule, true)
        assertNotNull(poll())
        link.probes.single().complete(42, 0)
        assertNotNull(poll())
        link.baud = NiuPhotoPreparation.FAILED
        link.replyTimeout = true
        assertNotNull(poll())
        link.now = 1200L
        assertNotNull(poll())
        assertEquals(2, link.probes.size)
        startup.cancelBaud()
        val cancelled = poll()
        assertNotNull(cancelled)
        assertTrue(cancelled!!.contains("重新连接"))
        link.probes.last()!!.complete(42, 0)
        assertNotNull(poll())
        assertEquals(listOf("baud"), link.steps)
        assertEquals(2, link.probes.size)
    }

    @Test fun inconsistentReadbackWithoutFailureEvidenceStopsWithoutBlindWrite() {
        val link = Link(20).apply { baud = NiuPhotoPreparation.REQUIRED; autoRead = false }
        val startup = NiuPhotoStartup(42) { link.now }
        fun poll() = startup.blocked(link.navigationModule, true)
        assertNotNull(poll())
        link.probes.single().complete(42, 0)
        assertNotNull(poll())
        link.baud = NiuPhotoPreparation.READY
        assertNotNull(poll())
        link.now = 2000L
        assertNotNull(poll())
        assertEquals(2, link.probes.size)
        link.probes.last()!!.complete(42, 0)
        val stopped = poll()
        assertNotNull(stopped)
        assertTrue(stopped!!.contains("重新连接"))
        assertEquals(listOf("baud"), link.steps)
        assertEquals(2, link.probes.size)
    }

    @Test fun disconnectDuringInfoDoesNotSendJpeg() {
        val link = Link(21).apply { failInfo = true }
        assertFalse(NiuBleFileTransfer.transfer(ByteArray(3000), NiuBleSettings(), link.session).success)
        assertEquals(listOf(1,2), link.order)
        assertFalse(link.session.ready)
    }
}
