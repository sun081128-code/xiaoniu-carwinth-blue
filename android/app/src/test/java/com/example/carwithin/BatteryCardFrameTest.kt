package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatteryCardFrameTest {
    private val example = BmsReading(78, 82.78, -12.3, 131.92, 170.0,
        cells = listOf(4.1, 4.106), temperature = 14.0, power = -1018)

    @Test
    fun readingShowsStatusBeforeSelectingADevice() {
        val frame = BatteryCardFrame(BatteryCardConfig(), null, null, readingEnabled = true)

        assertTrue(frame.visible)
        assertEquals("BMS · 未选择设备", frame.statusLabel)
        assertEquals("蚂蚁 · 等待电池数据", frame.copy(name = "蚂蚁").statusLabel)
    }

    @Test
    fun explicitHideSettingsStillApply() {
        val frame = BatteryCardFrame(BatteryCardConfig(), null, "蚂蚁", readingEnabled = true)

        assertFalse(frame.copy(readingEnabled = false).visible)
        assertFalse(frame.copy(config = frame.config.copy(enabled = false)).visible)
        assertFalse(frame.copy(config = frame.config.copy(loss = 1)).visible)
    }

    @Test
    fun legacyStyleRemainsDefaultAndInstrumentStripIsAppendedLast() {
        val legacy = BatteryCardConfig()
        assertEquals(0, legacy.styleIndex)
        assertFalse(legacy.prominent)
        assertFalse(legacy.instrumentStrip)

        val prominent = legacy.withStyle(1)
        assertEquals(1, prominent.styleIndex)
        assertTrue(prominent.prominent)
        assertFalse(prominent.instrumentStrip)

        val strip = legacy.withStyle(2)
        assertEquals(2, strip.styleIndex)
        assertTrue(strip.instrumentStrip)
        assertFalse(strip.prominent)

        val invalid = legacy.copy(prominent = true).withStyle(99)
        assertEquals(0, invalid.styleIndex)
        assertFalse(invalid.prominent)
        assertFalse(invalid.instrumentStrip)
    }

    @Test
    fun switchingInstrumentStripAndBackPreservesFieldsAndOtherSettings() {
        val original = BatteryCardConfig(
            automatic = true,
            fields = listOf(BatteryField.DELTA, BatteryField.VOLTAGE),
            prominent = true,
            size = 2,
            position = 3,
            background = 0,
            loss = 1,
            anchorX = 0.2f,
            anchorY = 0.6f,
        )
        val strip = original.withStyle(2)
        assertEquals(original.copy(prominent = false, instrumentStrip = true), strip)
        assertEquals(original.fields, strip.fields)
        assertEquals(original.size, strip.size)
        assertEquals(original.position, strip.position)
        assertEquals(original.background, strip.background)
        assertEquals(original.loss, strip.loss)
        assertEquals(original.anchorX, strip.anchorX)
        assertEquals(original.anchorY, strip.anchorY)
        assertEquals(original.automatic, strip.automatic)

        val restored = strip.copy(
            fields = listOf(BatteryField.DELTA, BatteryField.VOLTAGE),
            automatic = true,
            size = 2,
            position = 3,
            background = 0,
            loss = 1,
            anchorX = 0.2f,
            anchorY = 0.6f,
        )
        assertEquals(strip, restored)
        assertEquals(original, strip.withStyle(original.styleIndex))
    }

    @Test
    fun instrumentStripUsesFirstThreeFieldsInOrderWithoutDeviceName() {
        val fields = listOf(BatteryField.POWER, BatteryField.VOLTAGE, BatteryField.CHARGE,
            BatteryField.TEMPERATURE, BatteryField.CURRENT)
        val tokens = batteryStripTokens(fields, example)

        assertEquals(listOf("-1018W", "82.78V", "78%"), tokens)
        assertEquals("-1018W  82.78V  78%", batteryStripText(tokens, example.hasAlarm))
        val riding = BatteryCardConfig(fields = BatteryScene.RIDING.fields, instrumentStrip = true)
        assertEquals(listOf("78%", "82.78V", "-1018W"),
            batteryStripTokens(riding.fieldsFor(example), example))
        assertFalse(batteryStripText(tokens, false).contains("蚂蚁"))
    }

    @Test
    fun instrumentStripKeepsAlarmAndUnknownValuesWithoutFakeData() {
        val missing = BmsReading(null, null, null, null, null)
        val config = BatteryCardConfig(
            fields = listOf(BatteryField.TEMPERATURE, BatteryField.DELTA, BatteryField.POWER),
            instrumentStrip = true,
        )
        val tokens = batteryStripTokens(config.fieldsFor(missing), missing)
        assertEquals(listOf("--°C", "--mV", "--W"), tokens)
        assertEquals("--°C  --mV  --W", batteryStripText(tokens, missing.hasAlarm))
        assertEquals("--°C  --mV  --W · 告警", batteryStripText(tokens, true))

        val frame = BatteryCardFrame(config.copy(loss = 1), null, "蚂蚁", readingEnabled = true)
        assertFalse(frame.visible)
        assertFalse(frame.copy(readingEnabled = false).visible)
        assertTrue(frame.copy(config = frame.config.copy(loss = 0)).visible)
        assertEquals("蚂蚁 · 未同步", frame.copy(config = frame.config.copy(loss = 0)).statusLabel)
    }

    @Test
    fun instrumentStripLayoutShrinksThenDropsItemsWhenOverwide() {
        val tokens = batteryStripTokens(
            listOf(BatteryField.CHARGE, BatteryField.VOLTAGE, BatteryField.POWER), example)
        val measure = { text: String, size: Float -> text.length * size }

        val full = batteryStripLayout(tokens, false, 1000f, 20f, 10f, measure)
        assertEquals("78%  82.78V  -1018W", full.text)
        assertEquals(3, full.itemCount)
        assertEquals(20f, full.fontSize, 0.001f)

        val shrunk = batteryStripLayout(tokens, false, 300f, 20f, 10f, measure)
        assertEquals(3, shrunk.itemCount)
        assertTrue(shrunk.fontSize < 20f)
        assertTrue(shrunk.fontSize >= 10f)
        assertTrue(measure(shrunk.text, shrunk.fontSize) <= 300f)

        val reduced = batteryStripLayout(tokens, false, 100f, 20f, 10f, measure)
        assertEquals(1, reduced.itemCount)
        assertEquals("78%", reduced.text)
        assertEquals(20f, reduced.fontSize, 0.001f)
    }

    @Test
    fun instrumentStripLayoutRetainsAlarmAndHandlesInvalidRanges() {
        val tokens = batteryStripTokens(
            listOf(BatteryField.CHARGE, BatteryField.VOLTAGE, BatteryField.POWER), example)
        val measure = { text: String, size: Float -> text.length * size }

        val alarm = batteryStripLayout(tokens, true, 80f, 20f, 10f, measure)
        assertEquals(1, alarm.itemCount)
        assertTrue(alarm.text.contains("告警"))
        assertTrue(measure(alarm.text, alarm.fontSize) <= 80f)

        val zeroWidth = batteryStripLayout(tokens, true, 0f, 20f, 10f, measure)
        assertEquals(1, zeroWidth.itemCount)
        assertTrue(zeroWidth.text.contains("告警"))
        assertTrue(zeroWidth.fontSize >= 1f)
        assertTrue(zeroWidth.fontSize.isFinite())

        val invalid = batteryStripLayout(tokens, true, Float.NaN, -4f, Float.NaN, measure)
        assertEquals(1, invalid.itemCount)
        assertTrue(invalid.text.contains("告警"))
        assertTrue(invalid.fontSize.isFinite())
        assertTrue(invalid.fontSize in 1f..20f)

        val manyFields = BatteryField.entries.toList()
        assertEquals(BATTERY_STRIP_FIELD_LIMIT, batteryStripTokens(manyFields, example).size)
        assertEquals(3, BATTERY_STRIP_FIELD_LIMIT)
        val empty = batteryStripLayout(emptyList(), true, 100f, measure = measure)
        assertEquals("告警", empty.text)
        assertEquals(1, empty.itemCount)
    }
}
