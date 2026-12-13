/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 标题来源优先级测试：谁可以盖掉谁。
 */

package com.linxi.brailleback.bookshelf

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleSourceTest {

    @Test
    fun userRenameBeatsEverything() {
        assertTrue(titleSourceWins(TitleSource.USER, TitleSource.METADATA))
        assertTrue(titleSourceWins(TitleSource.USER, TitleSource.FIRST_LINE))
    }

    @Test
    fun metadataBeatsFirstLine() {
        // MusicXML 的 <work-title> 比正文首行可靠：换过一次书名不能再被首行顶回去。
        assertTrue(titleSourceWins(TitleSource.METADATA, TitleSource.FIRST_LINE))
    }

    @Test
    fun sameLevelDoesNotOverwrite() {
        // 同级不覆盖：同一本书每次打开都读首行，不该每次都换个名字。
        assertFalse(titleSourceWins(TitleSource.FIRST_LINE, TitleSource.FIRST_LINE))
        assertFalse(titleSourceWins(TitleSource.USER, TitleSource.USER))
    }

    @Test
    fun anythingBeatsNothing() {
        assertTrue(titleSourceWins(TitleSource.FIRST_LINE, TitleSource.NONE))
        assertFalse(titleSourceWins(TitleSource.NONE, TitleSource.FIRST_LINE))
    }
}
