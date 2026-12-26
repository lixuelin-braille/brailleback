/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 04-06 补：pdf-ocr 交接给阅读器的中间 txt 回收。
 *
 * 静态修正：原实现每批/每次转交都新建 pdf-ocr-<时间戳>.txt 从不删除；
 * 现在写新交接件前清掉同目录旧交接件，转交启动失败时删除刚写的文件。
 */

package com.linxi.brailleback.ocr

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfOcrTempStoreTest {

    private fun tempDir(): File = Files.createTempDirectory("pdf-ocr-temp-test").toFile()

    @Test
    fun `01 prepare 清掉旧交接件并保留无关文件`() {
        val dir = tempDir()
        val old1 = File(dir, "pdf-ocr-1000.txt").apply { writeText("old1") }
        val old2 = File(dir, "pdf-ocr-2000.txt").apply { writeText("old2") }
        val keep = File(dir, "other.txt").apply { writeText("keep") }
        val nested = File(dir, "pdf-ocr-3000.txt").apply { mkdirs() }

        val target = PdfOcrTempStore.prepare(dir, now = 5000)

        assertEquals("pdf-ocr-5000.txt", target.name)
        assertFalse("旧交接件应被清理", old1.exists())
        assertFalse("旧交接件应被清理", old2.exists())
        assertTrue("无关文件不能动", keep.exists())
        assertTrue("同名目录不按文件误删", nested.exists())
        assertFalse("目标文件先不创建，由调用方写入", target.exists())
    }

    @Test
    fun `02 时间戳撞名时顺延，cleanup 只保留 keepName`() {
        val dir = tempDir()
        val existing = File(dir, "pdf-ocr-7000.txt").apply { writeText("existing") }
        val target = PdfOcrTempStore.prepare(dir, now = 7000)
        assertEquals("pdf-ocr-7001.txt", target.name)
        // prepare 的清理发生在目标名确定后：旧撞名文件已被删掉，不会覆盖复用它。
        assertFalse(existing.exists())

        val a = File(dir, "pdf-ocr-8000.txt").apply { writeText("a") }
        val b = File(dir, "pdf-ocr-8001.txt").apply { writeText("b") }
        val kept = File(dir, "other.bin").apply { writeText("x") }
        val deleted = PdfOcrTempStore.cleanup(dir, keepName = a.name)
        assertEquals(1, deleted)
        assertTrue(a.exists())
        assertFalse(b.exists())
        assertTrue(kept.exists())
    }

    @Test
    fun `03 目录缺失与全清安全处理`() {
        val missing = File(tempDir(), "not-here")
        assertEquals(0, PdfOcrTempStore.cleanup(missing, keepName = null))
        val dir = tempDir()
        File(dir, "pdf-ocr-1.txt").writeText("x")
        assertEquals(1, PdfOcrTempStore.cleanup(dir, keepName = null))
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `04 PdfOcrActivity 走统一交接件管理并在启动失败时删文件`() {
        val src = listOf(
            File("brailleback/src/main/java/com/linxi/brailleback/ocr/PdfOcrActivity.kt"),
            File("../brailleback/src/main/java/com/linxi/brailleback/ocr/PdfOcrActivity.kt"),
            File("../../brailleback/src/main/java/com/linxi/brailleback/ocr/PdfOcrActivity.kt"),
        ).firstOrNull { it.isFile }?.readText() ?: error("找不到 PdfOcrActivity.kt")
        assertTrue("应走 PdfOcrTempStore.prepare", src.contains("PdfOcrTempStore.prepare(dir)"))
        assertTrue("启动失败应回收刚写的临时 txt", src.contains("runCatching { tempFile?.delete() }"))
        assertFalse("不应再手工拼 pdf-ocr-时间戳 文件名", src.contains("\"pdf-ocr-"))
    }
}