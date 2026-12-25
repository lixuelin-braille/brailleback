/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.reader

import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderDisplayKeyTest {

    @Test
    fun panKeysStepOneLine() {
        assertEquals(ReaderDisplayAction.PREV_LINE,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_PAN_LEFT))
        assertEquals(ReaderDisplayAction.NEXT_LINE,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_PAN_RIGHT))
    }

    @Test
    fun lineKeysTurnOneScreen() {
        assertEquals(ReaderDisplayAction.PREV_PAGE,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_LINE_PREVIOUS))
        assertEquals(ReaderDisplayAction.NEXT_PAGE,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_LINE_NEXT))
    }

    @Test
    fun topAndBottomJumpToCurrentPageStartAndEnd() {
        assertEquals(ReaderDisplayAction.PAGE_START,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_TOP))
        assertEquals(ReaderDisplayAction.PAGE_END,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_BOTTOM))
    }

    @Test
    fun enterAnnouncesPosition() {
        assertEquals(ReaderDisplayAction.ANNOUNCE_PAGE,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_KEY_ENTER))
    }

    @Test
    fun paragraphAndStatusKeysUseNewCommands() {
        assertEquals(ReaderDisplayAction.PREV_PARAGRAPH,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_PARAGRAPH_PREVIOUS))
        assertEquals(ReaderDisplayAction.NEXT_PARAGRAPH,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_PARAGRAPH_NEXT))
        assertEquals(ReaderDisplayAction.LINE_START,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_LINE_START))
        assertEquals(ReaderDisplayAction.LINE_END,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_LINE_END))
        assertEquals(ReaderDisplayAction.SHOW_TIME,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_SHOW_TIME))
        assertEquals(ReaderDisplayAction.SHOW_BATTERY,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_SHOW_BATTERY))
        assertEquals(ReaderDisplayAction.TOGGLE_CURSOR_DOTS,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_TOGGLE_CURSOR_DOTS))
        // 在软件里按「打开本软件」应忽略。
        assertEquals(ReaderDisplayAction.NONE,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_OPEN_BRAILLE_APP))
    }

    @Test
    fun unrelatedKeysAreNotSwallowed() {
        assertEquals(ReaderDisplayAction.NONE,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_BRAILLE_KEY))
        assertEquals(ReaderDisplayAction.NONE,
            ReaderDisplayKey.resolve(BrailleInputEvent.CMD_NAV_WORD_NEXT))
        // 未定义/负数命令码同样放过，不崩。
        assertEquals(ReaderDisplayAction.NONE, ReaderDisplayKey.resolve(0))
        assertEquals(ReaderDisplayAction.NONE, ReaderDisplayKey.resolve(-1))
    }
}
