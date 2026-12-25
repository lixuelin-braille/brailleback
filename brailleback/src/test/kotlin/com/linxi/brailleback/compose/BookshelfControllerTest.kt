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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    // ------------------------------------------------ 八段（2026-12 起）新增字段

    @Test
    fun encodeRoundTripsSizeKindTitleAndTitleSource() {
        // 大小 / 类型 / 标题来源：重开一次书架不能丢，用户改名的优先级也要一起存下来。
        val book = ShelfBook(
            "content://d.musicxml", "01.musicxml", "musicxml", 1700000000003L, 5L,
            sizeBytes = 20480L,
            kind = com.linxi.brailleback.bookshelf.BookKind.MUSIC,
            title = "月光",
            titleSource = com.linxi.brailleback.bookshelf.TitleSource.USER,
        )
        val decoded = BookshelfController.decode(BookshelfController.encode(listOf(book)))
        assertEquals(book, decoded.single())
    }

    @Test
    fun legacySegmentsGetUnknownSizeAndNoKind() {
        // 老五段记录没有后四样：大小按 -1（「不知道」，别念成 0 字节），类型/标题来源留空。
        val five = BookshelfController.decode(
            setOf(seg("content://a.txt", "甲书", "txt", "1700000000000", "7"))).single()
        assertEquals(-1L, five.sizeBytes)
        assertNull(five.kind)
        assertEquals("", five.title)
        assertEquals(com.linxi.brailleback.bookshelf.TitleSource.NONE, five.titleSource)
    }

    @Test
    fun eightSegmentFormatHasNoTitleSource() {
        // 上一版八段记录：标题还在、来源未知，按 NONE 处理（下次写得进来）。
        val eight = BookshelfController.decode(
            setOf(seg("content://f.txt", "书名", "txt", "1000", "1", "-1", "", "旧标题"))
        ).single()
        assertEquals("旧标题", eight.title)
        assertEquals(com.linxi.brailleback.bookshelf.TitleSource.NONE, eight.titleSource)
    }

    @Test
    fun unknownKindOrTitleSourceNameIsNotRemembered() {
        // 以后删掉枚举值、或手工写坏的类型名/来源名，都当「没记」处理，不让整行丢掉。
        val raw = seg("content://e.docx", "数学", "docx", "1000", "1", "-1", "GONE", "", "GONE")
        val book = BookshelfController.decode(setOf(raw)).single()
        assertNull(book.kind)
        assertEquals(com.linxi.brailleback.bookshelf.TitleSource.NONE, book.titleSource)
    }

    // ------------------------------------------------ 百分比口径
    //
    // 书架侧的换算已迁到 bookshelf/BookProgress（见 BookProgressTest：≥200 方念方数、
    // 短书念百分比、0 偏移念「未读」）。这里只守阅读器还在用的 readPercent。

    @Test
    fun percentFloorsAndCapsAt99WhileUnfinished() {
        // 68% 的常规定位。
        assertEquals(68, readPercent(680, 1000))
        // 0.5%：向下取整是 0（书架现在念「未读」，不再念「已读 0%」）。
        assertEquals(0, readPercent(1, 200))
        // 99.6% 封顶 99：没到流末尾就不许念 100%。
        assertEquals(99, readPercent(996, 1000))
        assertEquals(99, readPercent(9999, 10000))
    }

    @Test
    fun onlyStreamEndCountsAsFinished() {
        assertEquals(100, readPercent(1000, 1000))
        assertEquals(100, readPercent(1500, 1000))
    }

    @Test
    fun missingTotalMeansNoPercent() {
        // 老数据只有偏移、没有总长：算不出比例，整段省略而不是瞎猜。
        assertNull(readPercent(500, 0))
        assertNull(readPercent(500, -1))
        assertNull(readPercent(0, 1000))
    }

    @Test
    fun temporaryPdfOcrTextIsNotATemporaryBook() {
        // 扫描 PDF 的中转 txt 要清掉；用户主动“存入书架”的识字文本不能误删。
        assertTrue(BookshelfController.isTemporaryPdfOcrUri(
            "content://com.linxi.brailleback.fileprovider/ocr-cache/pdf-ocr-1798022479148.txt"))
        assertFalse(BookshelfController.isTemporaryPdfOcrUri(
            "content://com.linxi.brailleback.fileprovider/ocr-shelf/ocr-1798022479148.txt"))
        assertFalse(BookshelfController.isTemporaryPdfOcrUri(
            "content://com.linxi.brailleback.fileprovider/ocr-cache/p0001.txt"))
    }
}
