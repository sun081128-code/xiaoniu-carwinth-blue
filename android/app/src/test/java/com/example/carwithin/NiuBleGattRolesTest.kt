package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NiuBleGattRolesTest {
    private fun characteristic(uuid: String, properties: Int) = NiuBleCharacteristic(uuid, properties)

    private fun service(
        uuid: String = "8ec94e30-f315-4f60-9fb8-838830daea52",
        characteristicsChecked: Boolean = true,
        vararg characteristics: NiuBleCharacteristic,
    ) = NiuBleService(uuid, characteristics.toList(), characteristicsChecked)

    private val notifyUuid = "8ec94e31-f315-4f60-9fb8-838830daea52"
    private val txUuid = "8ec94e32-f315-4f60-9fb8-838830daea52"

    private fun completeService(node: String = "52") = service(
        "8ec94e30-f315-4f60-9fb8-838830daea$node",
        true,
        characteristic("8ec94e31-f315-4f60-9fb8-838830daea$node", NiuBlePropertyNotify),
        characteristic("8ec94e32-f315-4f60-9fb8-838830daea$node", NiuBlePropertyWrite),
    )

    @Test fun exactPrimaryServiceResolvesNotifyAndAcknowledgedTxRoles() {
        val result = niuBleResolveGattRoles(
            listOf(
                completeService("52"),
                service(
                    "00001812-0000-1000-8000-00805f9b34fb",
                    true,
                    characteristic("00002a4d-0000-1000-8000-00805f9b34fb", NiuBlePropertyNotify),
                ),
            ),
        )
        val roles = result.roles!!
        assertEquals(21, roles.protocolVersion)
        assertEquals("8ec94e31-f315-4f60-9fb8-838830daea52", roles.notifyUuid)
        assertEquals("8ec94e32-f315-4f60-9fb8-838830daea52", roles.txUuid)
        assertTrue(roles.txAcknowledgedWrite)
        assertFalse(roles.txWriteNoResponse)
        assertNull(result.failure)
        assertEquals("支持有响应写入（本页不发送）", niuBleTxSupportText(roles))
    }

    @Test fun writeNoResponseOnlyIsReportedButNeverAcknowledged() {
        val roles = niuBleResolveGattRoles(
            listOf(
                service(
                    "8ec94e30-f315-4f60-9fb8-838830daea51",
                    true,
                    characteristic("8ec94e31-f315-4f60-9fb8-838830daea51", NiuBlePropertyNotify),
                    characteristic(
                        "8ec94e32-f315-4f60-9fb8-838830daea51",
                        NiuBlePropertyWriteNoResponse,
                    ),
                ),
            ),
        ).roles!!
        assertFalse(roles.txAcknowledgedWrite)
        assertTrue(roles.txWriteNoResponse)
        assertEquals("仅支持无响应写入（本页不发送）", niuBleTxSupportText(roles))
    }

    @Test fun missingOrUnsupportedCharacteristicsFailClosedWithoutFallback() {
        // Primary v10 exists but its notify property is missing; v21 must not be used instead.
        val unsupportedNotify = niuBleResolveGattRoles(
            listOf(
                service(
                    "8ec94e30-f315-4f60-9fb8-838830daea50",
                    true,
                    characteristic("8ec94e31-f315-4f60-9fb8-838830daea50", NiuBlePropertyRead),
                    characteristic("8ec94e32-f315-4f60-9fb8-838830daea50", NiuBlePropertyWrite),
                ),
                completeService("52"),
            ),
        )
        assertEquals(NiuBleGattRoleFailure.NOTIFY_PROPERTY_MISSING, unsupportedNotify.failure)
        assertNull(unsupportedNotify.roles)

        assertEquals(
            NiuBleGattRoleFailure.NOTIFY_MISSING,
            niuBleResolveGattRoles(
                listOf(
                    service(
                        "8ec94e30-f315-4f60-9fb8-838830daea52",
                        true,
                        characteristic(txUuid, NiuBlePropertyWrite),
                    ),
                ),
            ).failure,
        )
        assertEquals(
            NiuBleGattRoleFailure.TX_MISSING,
            niuBleResolveGattRoles(
                listOf(
                    service(
                        "8ec94e30-f315-4f60-9fb8-838830daea52",
                        true,
                        characteristic(notifyUuid, NiuBlePropertyNotify),
                    ),
                ),
            ).failure,
        )
        assertEquals(
            NiuBleGattRoleFailure.TX_PROPERTY_MISSING,
            niuBleResolveGattRoles(
                listOf(
                    service(
                        "8ec94e30-f315-4f60-9fb8-838830daea52",
                        true,
                        characteristic(notifyUuid, NiuBlePropertyNotify),
                        characteristic(txUuid, NiuBlePropertyRead),
                    ),
                ),
            ).failure,
        )
        assertEquals(
            NiuBleGattRoleFailure.NO_SERVICE,
            niuBleResolveGattRoles(
                listOf(
                    service(
                        "8ec94e30-f315-4f60-9fb8-838830daea53",
                        true,
                        characteristic("8ec94e31-f315-4f60-9fb8-838830daea53", NiuBlePropertyNotify),
                        characteristic("8ec94e32-f315-4f60-9fb8-838830daea53", NiuBlePropertyWrite),
                    ),
                ),
            ).failure,
        )
    }

    @Test fun duplicateServiceOrCharacteristicIsNeverUnambiguous() {
        assertEquals(
            NiuBleGattRoleFailure.DUPLICATE_SERVICE,
            niuBleResolveGattRoles(listOf(completeService(), completeService())).failure,
        )
        assertEquals(
            NiuBleGattRoleFailure.NOTIFY_DUPLICATE,
            niuBleResolveGattRoles(
                listOf(
                    service(
                        "8ec94e30-f315-4f60-9fb8-838830daea52",
                        true,
                        characteristic(notifyUuid, NiuBlePropertyNotify),
                        characteristic(notifyUuid.uppercase(), NiuBlePropertyNotify),
                        characteristic(txUuid, NiuBlePropertyWrite),
                    ),
                ),
            ).failure,
        )
        assertEquals(
            NiuBleGattRoleFailure.TX_DUPLICATE,
            niuBleResolveGattRoles(
                listOf(
                    service(
                        "8ec94e30-f315-4f60-9fb8-838830daea52",
                        true,
                        characteristic(notifyUuid, NiuBlePropertyNotify),
                        characteristic(txUuid, NiuBlePropertyWrite),
                        characteristic(txUuid.uppercase(), NiuBlePropertyWrite),
                    ),
                ),
            ).failure,
        )
        assertEquals(
            NiuBleGattRoleFailure.UNCHECKED,
            niuBleResolveGattRoles(
                listOf(service(characteristicsChecked = false)),
            ).failure,
        )
    }

    @Test fun maxWritePayloadOnlyUsesObservedMtu() {
        assertEquals(0, niuBleMaxWritePayload(null))
        assertEquals(20, niuBleMaxWritePayload(23))
        assertEquals(514, niuBleMaxWritePayload(517))
        assertEquals(0, niuBleMaxWritePayload(22))
        assertEquals(0, niuBleMaxWritePayload(518))
        assertEquals(0, niuBleAcknowledgedWriteLimit(null))
        assertEquals(20, niuBleAcknowledgedWriteLimit(23))
        assertEquals(247, niuBleAcknowledgedWriteLimit(250))
        assertEquals(512, niuBleAcknowledgedWriteLimit(517))
        assertEquals(0, niuBleAcknowledgedWriteLimit(22))
    }

    @Test fun notificationTrackerIgnoresStaleGenerationsAndWrongPhases() {
        val tracker = NiuBleNotifyTracker()
        assertEquals(NiuBleNotifyPhase.OFF, tracker.state.phase)

        assertFalse(tracker.notification(7L, 10))
        assertTrue(tracker.begin(7L))
        assertEquals(NiuBleNotifyPhase.ENABLING, tracker.state.phase)
        assertFalse(tracker.begin(7L))
        // Before the CCCD acknowledgement nothing may be counted.
        assertFalse(tracker.notification(7L, 10))
        assertEquals(0, tracker.state.packets)

        assertFalse(tracker.subscribed(8L))
        assertTrue(tracker.subscribed(7L))
        assertTrue(tracker.notification(7L, 10))
        assertFalse(tracker.notification(7L, 0)) // rejected, no count
        assertEquals(1, tracker.state.packets)
        assertEquals(10L, tracker.state.bytes)
        assertFalse(tracker.notification(8L, 99))
        assertEquals(1, tracker.state.packets)

        assertTrue(tracker.beginStop(7L))
        assertEquals(NiuBleNotifyPhase.STOPPING, tracker.state.phase)
        assertFalse(tracker.notification(7L, 5))
        assertFalse(tracker.stopped(8L))
        assertTrue(tracker.stopped(7L))
        assertEquals(NiuBleNotifyPhase.OFF, tracker.state.phase)
        // Counters belong to the closed attempt and stay visible until the next begin/reset.
        assertEquals(1, tracker.state.packets)
        assertEquals(10L, tracker.state.bytes)

        assertTrue(tracker.begin(9L))
        assertTrue(tracker.fail(NiuBleNotifyPhase.TIMEOUT))
        assertEquals(NiuBleNotifyPhase.TIMEOUT, tracker.state.phase)
        assertFalse(tracker.subscribed(9L))
        tracker.reset()
        assertEquals(NiuBleNotifyState(), tracker.state)
    }

    @Test fun txGateIsSingleFlightAndInvalidatedOnDisconnect() {
        val gate = NiuBleTxGate()
        assertFalse(gate.isBound)
        assertEquals(NiuBleTxDecision.NOT_BOUND, gate.tryBegin(5L, true, 10))

        gate.bind(5L, acknowledgedWrite = true, maxPayload = 20)
        assertTrue(gate.isBound)
        assertEquals(NiuBleTxDecision.NOT_BOUND, gate.tryBegin(4L, true, 10))
        assertEquals(NiuBleTxDecision.NOT_READY, gate.tryBegin(5L, false, 10))
        assertEquals(NiuBleTxDecision.EMPTY, gate.tryBegin(5L, true, 0))
        assertEquals(NiuBleTxDecision.TOO_LARGE, gate.tryBegin(5L, true, 21))
        assertEquals(NiuBleTxDecision.ALLOWED, gate.tryBegin(5L, true, 20))
        assertEquals(NiuBleTxDecision.BUSY, gate.tryBegin(5L, true, 1))
        // Rebinding during the in-flight write must not move the gate to another generation.
        gate.bind(6L, acknowledgedWrite = true, maxPayload = 10)
        assertEquals(NiuBleTxDecision.BUSY, gate.tryBegin(5L, true, 1))
        assertEquals(NiuBleTxDecision.NOT_BOUND, gate.tryBegin(6L, true, 1))
        gate.complete()
        assertEquals(NiuBleTxDecision.ALLOWED, gate.tryBegin(5L, true, 1))
        gate.complete()
        gate.unbind()
        assertFalse(gate.isBound)
        assertEquals(NiuBleTxDecision.NOT_BOUND, gate.tryBegin(5L, true, 1))

        gate.bind(6L, acknowledgedWrite = false, maxPayload = 20)
        assertFalse(gate.isBound)
        assertEquals(NiuBleTxDecision.NOT_BOUND, gate.tryBegin(6L, true, 1))
        gate.bind(6L, acknowledgedWrite = true, maxPayload = 0)
        assertFalse(gate.isBound)
    }

    @Test fun notifyPhaseTextNeverClaimsAuthorization() {
        val texts = NiuBleNotifyPhase.entries.joinToString(" ") { it.text }
        assertFalse(texts.contains("已授权"))
        assertFalse(texts.contains("可用"))
    }
}
