package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the NIU instruction identifiers. A wrong constant here would make a
 * sender target the wrong vehicle function.
 */
class NiuInstructionTest {
    @Test
    fun tableContainsEveryInstruction() {
        assertEquals(31, NiuInstruction.entries.size)
    }

    @Test
    fun idsAreUnique() {
        val ids = NiuInstruction.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun keyCommandIdsMatchLibrary() {
        assertEquals(0x0000000CL, NiuInstruction.POWER_TOGGLE.id)
        assertEquals(0x00000D01L, NiuInstruction.PAIR_KEY_1.id)
        assertEquals(0x00000D02L, NiuInstruction.PAIR_KEY_2.id)
        assertEquals(0x0000000EL, NiuInstruction.HID_PAIR.id)
        assertEquals(0x0000001FL, NiuInstruction.ANCS_APPID_DOWNLOAD.id)
        assertEquals(0x00000013L, NiuInstruction.MULTIMEDIA_PAIR.id)
    }

    @Test
    fun lookupByIdRoundTrips() {
        for (instruction in NiuInstruction.entries) {
            assertEquals(instruction, NiuInstruction.fromId(instruction.id))
        }
        assertNull(NiuInstruction.fromId(0x0000DEADL))
    }

    @Test
    fun categoriesCoverEveryInstruction() {
        assertTrue(NiuInstruction.entries.all { it.category.title.isNotBlank() })
        assertEquals(
            NiuInstruction.entries.size,
            NiuInstruction.entries.map { it.category }.distinct().sumOf { category ->
                NiuInstruction.entries.count { it.category == category }
            },
        )
    }

    @Test
    fun hexIdIsDisplayOnly() {
        assertEquals("0x00000D01", NiuInstruction.PAIR_KEY_1.hexId)
    }
}
