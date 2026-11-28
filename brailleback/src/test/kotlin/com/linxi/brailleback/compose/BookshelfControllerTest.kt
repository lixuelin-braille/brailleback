/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架条目朗读与排序的纯逻辑单测（零 Android 依赖，不依赖 Robolectric）。
 *
 * 守的是两件用户能直接听出来的事：
 * 1「一本书念什么」—— 百分比只在算得出来时出现，且不能念「已读 0%」；
 * 2「谁在最上面」—— 最近打开的必须置顶，同一分钟打开的两本也要有稳定次序。
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.readPercent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookshelfControllerTest {

    private fun seg(vararg parts: String): String = parts.joinToString(BookshelfController.SEP)

    // ------------------------------------------------ 编码格式兼容

    @Test
    fun decodesFiveSegmentFormatWithSeq() {
        val books = BookshelfController.decode(
            setOf(seg("content://a.txt", "甲书", "txt", "1700000000000", "7")))
        assertEquals(1, books.size)
        val book = books.single()
        assertEquals("content://a.txt", book.uri)
        assertEquals("甲书", book.name)
        assertEquals("txt", book.ext)
        assertEquals(1700000000000L, book.openedAt)
        assertEquals(7L, book.seq)
    }

    @Test
    fun decodesLegacyFourSegmentFormat() {
        // 2026-11 之前只有四段：没有序号，按 0 处理，不能被丢掉。
        val books = BookshelfController.decode(
            setOf(seg("content://b.brf", "乙书", "brf", "1700000000001")))
        val book = books.single()
        assertEquals("乙书", book.name)
        assertEquals("brf", book.ext)
        assertEquals(1700000000001L, book.openedAt)
        assertEquals(0L, book.seq)
    }

    @Test
    fun decodesTwoSegmentFormatByInferringExtAndUnknownTime() {
        // 最早只有 uri + 书名两段：格式按 uri 推断，时间未知（0）。
        val books = BookshelfController.decode(
            setOf(seg("content://dir/丙书.EPUB", "丙书")))
        val book = books.single()
        assertEquals("丙书", book.name)
        assertEquals("epub", book.ext)
        assertEquals(0L, book.openedAt)
    }

    @Test
    fun encodeRoundTripsAllFiveSegments() {
        val book = ShelfBook("content://c.md", "丁书", "md", 1700000000002L, 3L)
        val decoded = BookshelfController.decode(BookshelfController.encode(listOf(book)))
        assertEquals(book, decoded.single())
    }

    @Test
    fun malformedEntryIsDroppedNotCrashed() {
        // 一段（残缺）记录直接丢弃：宁可少一行，也不能让整屏书架打不开。
        assertEquals(0, BookshelfController.decode(setOf("content://x")).size)
        assertEquals(0, BookshelfController.decode(null).size)
    }

    // ------------------------------------------------ 排序

    @Test
    fun decodePutsMostRecentlyOpenedFirst() {
        // 故意用 HashSet 打乱写入顺序：Set 不保证迭代顺序，顺序只能靠解码时排。
        val raw = hashSetOf(
            seg("content://old.txt", "旧书", "txt", "1000", "1"),
            seg("content://new.txt", "新书", "txt", "3000", "3"),
            seg("content://mid.txt", "中书", "txt", "2000", "2"),
        )
        val names = BookshelfController.decode(raw).map { it.name }
        assertEquals(listOf("新书", "中书", "旧书"), names)
    }

    @Test
    fun sameTimestampStillHasStableOrderBySeq() {
        // 同一毫秒打开两本书：只比时间就会退回 Set 的任意顺序，序号负责定先后。
        val raw = hashSetOf(
            seg("content://first.txt", "先开", "txt", "5000", "1"),
            seg("content://second.txt", "后开", "txt", "5000", "2"),
        )
        assertEquals(
            listOf("后开", "先开"),
            BookshelfController.decode(raw).map { it.name },
        )
    }

    @Test
    fun duplicateUriKeepsMostRecentEntry() {
        // 同一本书被写了两遍（新编码 + 老编码残留）：保留最新那条，不出现两行。
        val raw = setOf(
            seg("content://dup.txt", "旧名", "txt", "1000", "1"),
            seg("content://dup.txt", "新名", "txt", "9000", "9"),
        )
        val books = BookshelfController.decode(raw)
        assertEquals(1, books.size)
        assertEquals("新名", books.single().name)
    }

    @Test
    fun nextSeqContinuesAfterMax() {
        val books = listOf(
            ShelfBook("content://a", "a", "txt", 1L, 4L),
            ShelfBook("content://b", "b", "txt", 2L, 9L),
        )
        assertEquals(10L, BookshelfController.nextSeq(books))
        assertEquals(1L, BookshelfController.nextSeq(emptyList()))
    }

    // ------------------------------------------------ 百分比口径

    @Test
    fun percentFloorsAndCapsAt99WhileUnfinished() {
        // 68% 的常规定位。
        assertEquals(68, readPercent(680, 1000))
        // 0.5%：向下取整是 0，界面层面按「没有进度」处理（见下一个用例）。
        assertEquals(0, readPercent(1, 200))
        // 99.6% 封顶 99：没到流末尾就不许念 100%。
        assertEquals(99, readPercent(996, 1000))
        assertEquals(99, readPercent(9999, 10000))
    }

    @Test
    fun onlyStreamEndCountsAsFinished() {
        assertEquals(100, readPercent(1000, 1000))
        assertEquals(100, readPercent(1500, 1000))
        assertEquals(ProgressLabel.FINISHED, progressLabel(readPercent(1000, 1000)))
    }

    @Test
    fun zeroPercentIsNotAnnounced() {
        // 用户会把「已读 0%」听成进度丢了：0 一律不念。
        assertNull(progressLabel(readPercent(1, 200)))
        assertNull(progressLabel(readPercent(0, 1000)))
        assertNull(progressLabel(0))
    }

    @Test
    fun missingTotalMeansNoPercent() {
        // 老数据只有偏移、没有总长：算不出比例，整段省略而不是瞎猜。
        assertNull(readPercent(500, 0))
        assertNull(readPercent(500, -1))
        assertNull(progressLabel(readPercent(500, 0)))
    }

    @Test
    fun percentLabelIsSpokenForMiddleProgress() {
        assertEquals(ProgressLabel.PERCENT, progressLabel(readPercent(680, 1000)))
        assertEquals(ProgressLabel.PERCENT, progressLabel(99))
        assertNull(progressLabel(null))
    }
}
