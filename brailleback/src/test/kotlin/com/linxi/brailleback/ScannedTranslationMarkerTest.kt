/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描件翻译缓存前缀标记的纯逻辑回归。
 */

package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScannedTranslationMarkerTest {

    @Test
    fun prefixHashMatchesStringHashCode() {
        val text = "扫描件第一页正文\n第二页正文"
        assertEquals(text.substring(0, 8).hashCode(), ScannedTranslationMarker.prefixHash(text, 8))
        assertEquals(text.hashCode(), ScannedTranslationMarker.prefixHash(text, text.length))
    }

    @Test
    fun exactSourceMatchesWholeLength() {
        val source = "第 1 页\n正文甲\n\n第 2 页\n正文乙"
        val marker = ScannedTranslationMarker.encode(source)
        assertEquals(source.length, ScannedTranslationMarker.matchingPrefixLength(marker, source))
    }

    @Test
    fun grownSourceReusesOldPrefix() {
        val old = "第 1 页\n正文甲"
        val grown = old + "\n\n第 2 页\n新认出的正文"
        val marker = ScannedTranslationMarker.encode(old)
        assertEquals(old.length, ScannedTranslationMarker.matchingPrefixLength(marker, grown))
    }

    @Test
    fun changedOrShorterSourceDoesNotReuse() {
        val old = "第 1 页\n正文甲"
        val marker = ScannedTranslationMarker.encode(old)
        assertNull(ScannedTranslationMarker.matchingPrefixLength(marker, "第 1 页\n正文乙"))
        assertNull(ScannedTranslationMarker.matchingPrefixLength(marker, "第 1 页"))
    }

    @Test
    fun legacyOrMalformedMarkerIsRejected() {
        assertNull(ScannedTranslationMarker.matchingPrefixLength("1", "正文"))
        assertNull(ScannedTranslationMarker.matchingPrefixLength("scan:abc:1", "正文"))
        assertNull(ScannedTranslationMarker.matchingPrefixLength("scan:0:0", "正文"))
        assertNull(ScannedTranslationMarker.matchingPrefixLength(null, "正文"))
    }
}