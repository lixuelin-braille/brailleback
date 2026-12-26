/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * OCR 缓存容量上限与 LRU 淘汰的纯文件逻辑回归。
 */

package com.linxi.brailleback.ocr

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrCacheStoreTest {

    private fun tempRoot(): File = Files.createTempDirectory("ocr-cache-test").toFile()

    private fun write(file: File, bytes: Int) {
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(bytes) { 1 })
    }

    @Test
    fun evictsOldestEntriesUntilUnderLimit() {
        val root = tempRoot()
        try {
            val pdfOld = File(root, "pdf-ocr/aaa")
            write(File(pdfOld, "p0001.txt"), 40)
            write(File(pdfOld, "p0002.txt"), 40)
            val imageNew = File(root, "image-bbb.txt")
            write(imageNew, 40)
            val docMid = File(root, "doc-ccc.txt")
            write(docMid, 40)
            pdfOld.setLastModified(1_000L)
            File(pdfOld, "p0001.txt").setLastModified(1_000L)
            File(pdfOld, "p0002.txt").setLastModified(1_000L)
            docMid.setLastModified(2_000L)
            imageNew.setLastModified(3_000L)

            val freed = OcrCacheStore.enforceLimitOnRoot(root, maxBytes = 40L)
            assertEquals(120L, freed)
            assertFalse(pdfOld.exists())
            assertFalse(docMid.exists())
            assertTrue(imageNew.exists())
            assertEquals(40L, OcrCacheStore.totalBytes(root))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun keepsCurrentEntryEvenWhenAloneItExceedsLimit() {
        val root = tempRoot()
        try {
            val old = File(root, "image-old.txt")
            write(old, 30)
            old.setLastModified(1_000L)
            val currentDir = File(root, "pdf-ocr/current")
            val currentPage = File(currentDir, "p0001.txt")
            write(currentPage, 80)
            currentPage.setLastModified(2_000L)

            val freed = OcrCacheStore.enforceLimitOnRoot(
                root, maxBytes = 60L, preserve = currentPage)
            assertEquals(30L, freed)
            assertFalse(old.exists())
            assertTrue(currentPage.exists())
            assertTrue(OcrCacheStore.totalBytes(root) > 60L)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun noEvictionWhenUnderLimit() {
        val root = tempRoot()
        try {
            val file = File(root, "image-one.txt")
            write(file, 10)
            assertEquals(0L, OcrCacheStore.enforceLimitOnRoot(root, maxBytes = 10L))
            assertTrue(file.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun cacheKeyIsStableSha256Prefix() {
        val uri = "content://com.example/doc.pdf"
        val first = OcrCacheStore.key(uri)
        val second = OcrCacheStore.key(uri)
        assertEquals(first, second)
        assertEquals(16, first.length)
        assertTrue(first.all { it in '0'..'9' || it in 'a'..'f' })
        // 不同 uri 不应落到同一缓存键。
        val other = OcrCacheStore.key("content://com.example/other.pdf")
        assertFalse(first == other)
    }

    @Test
    fun legacyKeyStillMatchesHashCodeHex() {
        val uri = "content://com.example/doc.pdf"
        assertEquals(
            Integer.toHexString(uri.hashCode()),
            OcrCacheStore.legacyKey(uri),
        )
    }

    @Test
    fun blankTextIsNotCacheable() {
        assertFalse(OcrCacheStore.shouldCacheText(""))
        assertFalse(OcrCacheStore.shouldCacheText("   \n\t "))
        assertTrue(OcrCacheStore.shouldCacheText("识别到的正文"))
    }
}