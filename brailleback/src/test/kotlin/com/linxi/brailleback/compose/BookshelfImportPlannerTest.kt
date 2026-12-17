/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 多选导入纯计划单测（UI-02）：选取顺序、重复 uri 去重、重导入替换旧条目、
 * 未选中旧书保留字段、超上限挤掉最旧、元数据兜底与计数口径。
 *
 * 不碰 Context / SAF / 偏好，与 BookshelfControllerTest 同一套纯 JVM 桩环境。
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.batch.BatchImports
import com.linxi.brailleback.bookshelf.BookKind
import com.linxi.brailleback.bookshelf.TitleSource
import org.junit.Assert.assertEquals
import org.junit.Test

class BookshelfImportPlannerTest {

    private fun book(
        uri: String,
        seq: Long = 1L,
        openedAt: Long = 1000L,
        name: String = uri,
        title: String = "",
        titleSource: TitleSource = TitleSource.NONE,
        size: Long = -1L,
        kind: BookKind? = null,
    ) = ShelfBook(
        uri = uri,
        name = name,
        ext = BookshelfController.extOf(uri),
        openedAt = openedAt,
        seq = seq,
        sizeBytes = size,
        kind = kind,
        title = title,
        titleSource = titleSource,
    )

    private fun meta(uri: String, name: String, size: Long = 2048L, kind: BookKind? = null) =
        ImportMetadata(uri, name, size, kind)

    @Test
    fun `新书按选取顺序置顶`() {
        val (books, tally) = BookshelfController.planBatchImport(
            picked = listOf("content://a.txt", "content://b.brf", "content://c.epub"),
            existing = emptyList(),
            metadata = emptyMap(),
            now = 5000L,
            limit = 200,
        )
        assertEquals(
            listOf("content://a.txt", "content://b.brf", "content://c.epub"),
            books.map { it.uri },
        )
        assertEquals(3, tally.added)
        assertEquals(0, tally.duplicates)
        assertEquals(0, tally.dropped)
        // 序号按插入先后递增：同一毫秒导入时，解码排序仍有稳定次序。
        assertEquals(listOf(3L, 2L, 1L), books.map { it.seq })
    }

    @Test
    fun `同一本被选两次只入架一行`() {
        val (books, tally) = BookshelfController.planBatchImport(
            picked = listOf("content://a.txt", "content://a.txt", "content://b.txt"),
            existing = emptyList(),
            metadata = emptyMap(),
            now = 5000L,
            limit = 200,
        )
        assertEquals(2, books.size)
        assertEquals(listOf("content://a.txt", "content://b.txt"), books.map { it.uri })
        assertEquals(2, tally.added)
    }

    @Test
    fun `已在架上的书重导入时旧条目被新条目替换并置顶`() {
        val existing = listOf(
            book(
                "content://x.txt", seq = 1, openedAt = 9000L, title = "旧名",
                titleSource = TitleSource.USER, size = 100L, kind = BookKind.MUSIC,
            ),
            book("content://y.txt", seq = 2, openedAt = 8000L),
        )
        val (books, tally) = BookshelfController.planBatchImport(
            picked = listOf("content://x.txt"),
            existing = existing,
            metadata = emptyMap(),
            now = 9500L,
            limit = 200,
        )
        assertEquals("x 被提到首位", "content://x.txt", books.first().uri)
        // 与原逐本 addBook 一致：重导入清掉旧改名 / 旧大小 / 旧类型，按这次查到的落。
        assertEquals("", books.first().title)
        assertEquals(TitleSource.NONE, books.first().titleSource)
        assertEquals(-1L, books.first().sizeBytes)
        assertEquals("y 排在 x 之后", "content://y.txt", books[1].uri)
        assertEquals(1, tally.duplicates)
        assertEquals(0, tally.added)
    }

    @Test
    fun `未被选中的旧书保留标题大小类型与序号`() {
        val existing = listOf(
            book(
                "content://x.txt", seq = 5, openedAt = 7000L, title = "保留名",
                titleSource = TitleSource.USER, size = 333L, kind = BookKind.MATH,
            ),
            book("content://y.txt", seq = 6, openedAt = 6000L),
        )
        val (books, _) = BookshelfController.planBatchImport(
            picked = listOf("content://z.txt"),
            existing = existing,
            metadata = mapOf("content://z.txt" to meta("content://z.txt", "新书")),
            now = 8000L,
            limit = 200,
        )
        assertEquals(
            listOf("content://z.txt", "content://x.txt", "content://y.txt"),
            books.map { it.uri },
        )
        val x = books.first { it.uri == "content://x.txt" }
        assertEquals("保留名", x.title)
        assertEquals(TitleSource.USER, x.titleSource)
        assertEquals(333L, x.sizeBytes)
        assertEquals(BookKind.MATH, x.kind)
        assertEquals(5L, x.seq)
    }

    @Test
    fun `超上限时挤掉最旧的一本`() {
        // 现有按最近在前：x 较新、y 较旧；新入 a,b,c 后共 5 本，上限 4 挤掉末位 y。
        val existing = listOf(
            book("content://x.txt", seq = 1, openedAt = 9000L),
            book("content://y.txt", seq = 2, openedAt = 8000L),
        )
        val (books, tally) = BookshelfController.planBatchImport(
            picked = listOf("content://a.txt", "content://b.txt", "content://c.txt"),
            existing = existing,
            metadata = emptyMap(),
            now = 9500L,
            limit = 4,
        )
        assertEquals(
            setOf("content://a.txt", "content://b.txt", "content://c.txt", "content://x.txt"),
            books.map { it.uri }.toSet(),
        )
        assertEquals(0, books.count { it.uri == "content://y.txt" })
        assertEquals(1, tally.dropped)
    }

    @Test
    fun `元数据缺失时名字兜底末段大小记未知类型按扩展名`() {
        val (books, _) = BookshelfController.planBatchImport(
            picked = listOf("content://dir/甲书.txt?q=1#frag"),
            existing = emptyList(),
            metadata = emptyMap(),
            now = 1L,
            limit = 200,
        )
        val imported = books.single()
        assertEquals("甲书.txt", imported.name)
        assertEquals(-1L, imported.sizeBytes)
        assertEquals(BookKind.DOCUMENT, imported.kind)
        assertEquals("txt", imported.ext)
    }

    @Test
    fun `元数据齐全时采用查到的名字大小类型`() {
        val (books, _) = BookshelfController.planBatchImport(
            picked = listOf("content://x.xml"),
            existing = emptyList(),
            metadata = mapOf(
                "content://x.xml" to meta(
                    "content://x.xml", "月光乐谱", size = 8192L, kind = BookKind.MUSIC)),
            now = 1L,
            limit = 200,
        )
        val imported = books.single()
        assertEquals("月光乐谱", imported.name)
        assertEquals(8192L, imported.sizeBytes)
        assertEquals(BookKind.MUSIC, imported.kind)
    }

    @Test
    fun `计数与 BatchImports 口径一致`() {
        val existing = listOf(book("content://x.txt"))
        val picked = listOf("content://x.txt", "content://a.txt", "content://a.txt")
        val (_, tally) = BookshelfController.planBatchImport(
            picked = picked, existing = existing, metadata = emptyMap(), now = 1L, limit = 200)
        assertEquals(BatchImports.tally(picked, existing.map { it.uri }.toSet(), 200), tally)
    }

    @Test
    fun `兜底名字去掉查询片段末段为空给 file`() {
        assertEquals("甲书.txt", BookshelfController.fallbackName("content://d/甲书.txt?q=1#f"))
        assertEquals("file", BookshelfController.fallbackName("content://d/"))
        assertEquals("file", BookshelfController.fallbackName(""))
    }
}
