/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 纯 JVM 单测：工具导入落架后的条目合并规则（BookshelfController.mergeToolImport）。
 * 不碰 Context / SAF / 偏好：去重、保留用户改名与已知大小、类型写入与扩展名兜底，
 * 这些纯逻辑在这里钉住。
 */

package com.linxi.brailleback.compose

import com.linxi.brailleback.bookshelf.BookKind
import com.linxi.brailleback.bookshelf.TitleSource
import org.junit.Assert.assertEquals
import org.junit.Test

class ToolImportPolicyTest {

    private fun book(
        uri: String,
        name: String = "old.docx",
        sizeBytes: Long = 999L,
        kind: BookKind? = BookKind.DOCUMENT,
        title: String = "",
        titleSource: TitleSource = TitleSource.NONE,
    ) = ShelfBook(
        uri = uri,
        name = name,
        ext = "docx",
        openedAt = 1L,
        seq = 1L,
        sizeBytes = sizeBytes,
        kind = kind,
        title = title,
        titleSource = titleSource,
    )

    @Test
    fun newBookKeepsSuppliedNameSizeAndKind() {
        val merged = BookshelfController.mergeToolImport(
            existing = null,
            uri = "content://documents/primary:Books/題.docx",
            name = "題.docx",
            sizeBytes = 1234L,
            kind = BookKind.MATH,
            now = 10L,
            nextSeq = 2L,
        )

        assertEquals("content://documents/primary:Books/題.docx", merged.uri)
        assertEquals("題.docx", merged.name)
        assertEquals("docx", merged.ext)
        assertEquals(1234L, merged.sizeBytes)
        assertEquals(BookKind.MATH, merged.kind)
        assertEquals("", merged.title)
        assertEquals(TitleSource.NONE, merged.titleSource)
        assertEquals(10L, merged.openedAt)
        assertEquals(2L, merged.seq)
    }

    @Test
    fun reImportPreservesUserRenameAndKnownSize() {
        val existing = book(
            uri = "content://documents/primary:Books/題.docx",
            title = "我的题集",
            titleSource = TitleSource.USER,
            sizeBytes = 999L,
            kind = BookKind.DOCUMENT,
        )

        val merged = BookshelfController.mergeToolImport(
            existing = existing,
            uri = "content://documents/primary:Books/題.docx",
            name = "new.docx",
            sizeBytes = -1L,
            kind = BookKind.MATH,
            now = 20L,
            nextSeq = 3L,
        )

        // 用户改名不被覆盖。
        assertEquals("我的题集", merged.title)
        assertEquals(TitleSource.USER, merged.titleSource)
        // 本次没给大小，沿用已知大小；本次通道非空，写入数理化类型。
        assertEquals(999L, merged.sizeBytes)
        assertEquals(BookKind.MATH, merged.kind)
        // 已有书名保留，不用这次末段名冲掉。
        assertEquals("old.docx", merged.name)
    }

    @Test
    fun existingKindKeptWhenIncomingNull() {
        val existing = book(uri = "content://x/題.docx", kind = BookKind.MATH)

        val merged = BookshelfController.mergeToolImport(
            existing = existing,
            uri = "content://x/題.docx",
            name = "題.docx",
            sizeBytes = -1L,
            kind = null,
            now = 30L,
            nextSeq = 4L,
        )

        assertEquals(BookKind.MATH, merged.kind)
    }

    @Test
    fun unknownKindFallsBackToExtension() {
        val merged = BookshelfController.mergeToolImport(
            existing = null,
            uri = "content://documents/primary:Books/手譜.brf",
            name = "手譜.brf",
            sizeBytes = -1L,
            kind = null,
            now = 40L,
            nextSeq = 5L,
        )

        assertEquals(BookKind.BRAILLE, merged.kind)
    }

    @Test
    fun extLessUriFallsBackToDocument() {
        val merged = BookshelfController.mergeToolImport(
            existing = null,
            uri = "content://media/external/file/1000000123",
            name = "",
            sizeBytes = -1L,
            kind = null,
            now = 50L,
            nextSeq = 6L,
        )

        assertEquals(BookKind.DOCUMENT, merged.kind)
    }

    @Test
    fun suppliedSizeOverridesExisting() {
        val existing = book(uri = "content://x/題.docx", sizeBytes = 999L)

        val merged = BookshelfController.mergeToolImport(
            existing = existing,
            uri = "content://x/題.docx",
            name = "題.docx",
            sizeBytes = 500L,
            kind = null,
            now = 60L,
            nextSeq = 7L,
        )

        assertEquals(500L, merged.sizeBytes)
    }
}
