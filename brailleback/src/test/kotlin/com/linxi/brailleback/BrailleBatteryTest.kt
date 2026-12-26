/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

class BrailleBatteryTest {

    @Test
    fun formatsPercentChargingAndFull() {
        assertEquals("85%", BrailleBattery.format(85))
        assertEquals("85% 充电中", BrailleBattery.format(85, charging = true))
        assertEquals("100% 已充满", BrailleBattery.format(100, full = true))
    }

    @Test
    fun clampsOutOfRangePercent() {
        assertEquals("0%", BrailleBattery.format(-5))
        assertEquals("100%", BrailleBattery.format(150))
    }
}