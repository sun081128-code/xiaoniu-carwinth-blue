package com.example.carwithin

import org.junit.Assert.*
import org.junit.Test

class NiuBleDiagnosticLogTest {
    @Test fun completeExportKeepsBluetoothEvenWithoutConnectionLines() {
        val log = NiuBleDiagnosticLog(capacity = 16384)
        assertNull(niuCompleteDiagnosticText(emptyList(), "test", 0, null, log.snapshot()))
        log.record("首个连接")
        repeat(500) { log.record("业务事件 $it") }
        log.record("设备名称：private-device")
        log.record("仅模拟", offline = true)
        log.acknowledged(8, 1, false)
        log.received(17)
        val text = niuCompleteDiagnosticText(emptyList(), "test", 0, null, log.snapshot())!!
        for (event in listOf("首个连接", "业务事件 499", "仅模拟", "业务 ACK", "17 字节")) {
            assertTrue(event, text.contains(event))
        }
        assertFalse(text.contains("private-device"))
        val combined = niuCompleteDiagnosticText(listOf("CarLife 开始"), "test", 0, null, log.snapshot())!!
        assertTrue(combined.indexOf("CarLife 开始") in 0 until combined.indexOf("首个连接"))
        log.clear()
        assertFalse(niuCompleteDiagnosticText(listOf("new"), "test", 0, null, log.snapshot())!!.contains("首个连接"))
    }

    @Test fun localSimulationCannotEvictRealVehicleEvents() {
        val log = NiuBleDiagnosticLog()
        log.record("车辆已授权")
        repeat(400) { log.record("模拟 $it", offline = true) }
        val snapshot = log.snapshot()
        assertTrue(snapshot.vehicle.single().endsWith("车辆已授权"))
        assertEquals(256, snapshot.simulation.size)
        assertTrue(snapshot.simulation.first().endsWith("模拟 144"))
        assertTrue(snapshot.simulation.last().endsWith("模拟 399"))
        assertTrue(snapshot.summary.contains("丢弃 144"))
        assertTrue(snapshot.summary.contains("业务 ACK 0 组"))
        val text = snapshot.export("1.1.5", 0)
        assertTrue(text.indexOf("车辆已授权") < text.indexOf("【本地预览"))
        assertTrue(text.contains("未发送至仪表"))
    }

    @Test fun exportFlushesBurstsOnceAndClearingDoesNotChangePriorSnapshot() {
        var time = 0L
        val log = NiuBleDiagnosticLog { time }
        log.received(9)
        log.received(10)
        log.submitted("导航", 100, noResponse = true)
        time += 1200
        log.received(4)
        val snapshot = log.snapshot()
        assertEquals(2, snapshot.vehicle.size)
        assertEquals(snapshot, log.snapshot())
        assertTrue(snapshot.summary.contains("RX 3 包 / 23 字节"))
        assertTrue(snapshot.summary.contains("TX 1 次 / 100 字节"))
        log.record("本地", offline = true)
        log.writeFailed("写入超时")
        log.acknowledged(30, 1, false)
        log.acknowledged(13, 0, true)
        assertTrue(log.snapshot().summary.contains("写入失败 1 次 · 业务 ACK 1 组"))
        log.clear()
        assertTrue(log.snapshot().empty)
        assertTrue(log.snapshot().summary.contains("RX 0 包 / 0 字节 · TX 0 次 / 0 字节"))
        assertTrue(log.snapshot().summary.contains("写入失败 0 次 · 业务 ACK 0 组"))
        assertEquals(2, snapshot.vehicle.size)
    }

    @Test fun removesIdentifiersAndPayloadsBeforeBuffering() {
        val log = NiuBleDiagnosticLog()
        val data = listOf("token=pass123", "AA:BB:CC:DD:EE:01", "SN=DEMO9876", "192.168.23.5",
            "01234567-89ab-cdef-0123-456789abcdef", "blePassword=demo", "00112233445566778899aabbccdd",
            "SSID:MyWifi", "NIU Link X123")
        data.forEach { log.record(it) }
        val text = log.snapshot().vehicle.joinToString()
        for (value in listOf("pass123", "AA:BB", "DEMO9876", "192.168", "89ab", "demo", "001122", "MyWifi", "X123")) {
            assertFalse(value, text.contains(value))
        }
    }

    @Test fun sharedLogIsProcessWideAndKeepsBoundedHistory() {
        val first = NiuBleDiagnosticLog.shared()
        val second = NiuBleDiagnosticLog.shared()
        assertSame(first, second)
        first.clear()
        assertTrue(second.snapshot().empty)
        first.record("权限被拒绝：蓝牙不可用")
        val exported = niuCompleteDiagnosticText(emptyList(), "test", 0, null, second.snapshot())
        assertNotNull(exported)
        assertTrue(exported!!.contains("权限被拒绝"))
        assertTrue(second.summary().contains("实车 1 条"))
        first.clear()
        assertTrue(second.snapshot().empty)
        repeat(16_384 + 3) { second.record("事件 $it") }
        val snapshot = first.snapshot()
        assertEquals(16_384, snapshot.vehicle.size)
        assertTrue(snapshot.summary.contains("丢弃 3"))
        assertTrue(snapshot.vehicle.first().contains("事件 3"))
        assertTrue(first.summary().contains("丢弃 3"))
        first.clear()
    }

    @Test fun networkReplyLogLabelsStayControlled() {
        assertEquals("StatusCode=42", niuNetworkReplyLogLabel(NiuNetworkReply.StatusCode(42)))
        assertEquals("Abnormal=9", niuNetworkReplyLogLabel(NiuNetworkReply.Abnormal(9)))
        assertEquals("DashboardReady", niuNetworkReplyLogLabel(
            NiuNetworkReply.DashboardReady(NiuJoinProfile("lab-ap", "test-only"))
        ))
        assertFalse(niuNetworkReplyLogLabel(NiuNetworkReply.Observing).contains("test-only"))
    }

    @Test fun validGroupReplyAndRetransmissionAreCountedSeparately() {
        val log = NiuBleDiagnosticLog()
        val settings = NiuBleSettings(imageWidth = 345, imageHeight = 255, mtu = 100,
            protocolVersion = 21, minImageBytes = 0, imageProfile = NiuBleImageProfile.LEGACY)
        val peer = NiuBleLocalLoopbackSession(100, 21, dropTwoChunks = true)
        val result = NiuBleFileTransfer.transfer(ByteArray(500), settings, peer, diagnostics = log)
        assertTrue(result.reason, result.success)
        val snapshot = log.snapshot()
        assertTrue(snapshot.summary.contains("业务 ACK ${result.ackGroups} 组"))
        assertEquals(2, snapshot.vehicle.count { it.contains("已提交补发") })
        assertTrue(snapshot.vehicle.any { it.contains("缺失 2 片") })
        assertTrue(snapshot.vehicle.any { it.contains("业务 ACK · 补发") })
    }
}
