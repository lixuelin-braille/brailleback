/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 报时/报电量闪现期间，7、8 点闪烁循环不能翻点重画。 */
class ReaderCursorBlinkPolicyTest {

    @Test
    fun blinkAdvancesOnlyWhenConnectedAndNotFlashing() {
        assertTrue(shouldAdvanceCursorBlink(connected = true, flashActive = false))
        assertFalse(shouldAdvanceCursorBlink(connected = true, flashActive = true))
        assertFalse(shouldAdvanceCursorBlink(connected = false, flashActive = false))
        assertFalse(shouldAdvanceCursorBlink(connected = false, flashActive = true))
    }
}