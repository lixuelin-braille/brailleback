/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲汉翻译页的输入预处理与计数：纯逻辑单测。
 */

package com.linxi.brailleback.translate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleTextTranslateTest {

    @Test
    fun hanziInputNormalizesNewlinesAndTrims() {
        assertEquals("你好\n世界", BrailleTextTranslate.prepareHanziInput("  你好\r\n世界  "))
        assertEquals("", BrailleTextTranslate.prepareHanziInput("   \r\n "))
    }

    /** 小写英文句不是 Braille ASCII：0x20–0x5F 一个字符都没有，绝不能按表转。 */
    @Test
    fun lowerCaseSentenceIsNotBraille() {
        val sentence = "hello world"
        assertFalse(BrailleTextTranslate.isAsciiBraille(sentence))
        assertEquals(sentence, BrailleTextTranslate.prepareBrailleInput(sentence))
    }

    /** 全大写英文同样不能转：有字母无符号，判成明眼文字。 */
    @Test
    fun upperCaseSentenceIsNotBraille() {
        val sentence = "HELLO WORLD"
        assertFalse(BrailleTextTranslate.isAsciiBraille(sentence))
        assertEquals(sentence, BrailleTextTranslate.prepareBrailleInput(sentence))
    }

    /** BRF 片段按 NABCC 转：`#` 是数字号 U+283C，`A` 是点 1 U+2801。 */
    @Test
    fun brfAsciiIsConvertedToUnicode() {
        assertEquals("\u283C\u2801", BrailleTextTranslate.prepareBrailleInput("#A"))
    }

    @Test
    fun unicodeBraillePassesThrough() {
        val stream = "\u2801\u2802\u2800\u2803"
        assertTrue(BrailleTextTranslate.prepareBrailleInput(stream) == stream)
    }

    @Test
    fun cellCountIgnoresBlankAndNewline() {
        assertEquals(3, BrailleTextTranslate.cellCount("\u2801\u2800\u2802\n\u2803"))
        assertEquals(0, BrailleTextTranslate.cellCount("\u2800\u2800\n"))
    }

    @Test
    fun charCountIgnoresWhitespace() {
        assertEquals(3, BrailleTextTranslate.charCount("你好 ?"))
        assertEquals(0, BrailleTextTranslate.charCount(" \n\t "))
    }

    @Test
    fun hasAnyCellDetectsEmptyStream() {
        assertFalse(BrailleTextTranslate.hasAnyCell("\u2800\u2800\n"))
        assertTrue(BrailleTextTranslate.hasAnyCell("\u2800\u2801"))
    }
}
