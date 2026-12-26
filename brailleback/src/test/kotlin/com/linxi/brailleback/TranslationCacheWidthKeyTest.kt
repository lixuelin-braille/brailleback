/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 02-03 补：翻译缓存键纳入排版宽度。
 *
 * 为什么必须：docx/epub/html/md 的标题居中按宽度补左空方（ReaderTranslation.kt
 * 调 HeadingLayout.layout(res, layoutWidth, ...)），缓存里存的是已经补过空方的译文；
 * 40 方下翻的缓存拿到 32 方点显器上读就会多出一截左边距。纯文本与扫描件译文
 * 与宽度无关，宽度 0 不加后缀、继续共用同一份缓存。
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationCacheWidthKeyTest {

    private val uri = "content://books/demo"
    private val table = "zhcn-cbs|zh_CN|1|false"
    private val fp = "size=1024;mtime=1700000000"

    @Test
    fun `01 同一排版宽度键稳定，不同宽度键不同`() {
        val w0 = TranslationCacheKey.build(uri, table, fp)
        val explicit0 = TranslationCacheKey.build(uri, table, fp, 0)
        val w32 = TranslationCacheKey.build(uri, table, fp, 32)
        val w40 = TranslationCacheKey.build(uri, table, fp, 40)
        assertEquals("默认宽度 0 应与显式传 0 一致", w0, explicit0)
        assertNotEquals("32 方与 0（无宽度）必须分开", w32, w0)
        assertNotEquals("32 方与 40 方必须分开", w32, w40)
        assertEquals(w32, TranslationCacheKey.build(uri, table, fp, 32))
        assertTrue("抽取链路版本应已抬升", TranslationCacheKey.PIPELINE_VERSION > "extract-4")
    }

    @Test
    fun `02 阅读器按译文依赖宽度读写缓存并固定本轮宽度`() {
        val reader = projectText("brailleback/src/main/java/com/linxi/brailleback/BrailleReaderActivity.kt")
        assertTrue("应有 translationLayoutWidth 判定", reader.contains("fun translationLayoutWidth(): Int"))
        assertTrue("只有结构化文档（带标题版面）才随宽度变化",
            reader.contains("if (mDocumentLayout != null) mDisplayCells else 0"))
        assertTrue("缓存命中按当前宽度查",
            reader.contains("ReaderTranslationCache.read(this, cacheUri, table, layoutWidth)"))
        assertTrue("开始翻译按本轮宽度建缓存",
            reader.contains("ReaderTranslationCache.begin(this, cacheUri, table, layoutWidth)"))
        assertTrue("落盘追加按本轮宽度写",
            reader.contains("ReaderTranslationCache.append(this, cacheUri, table, deltaText, deltaCells, layoutWidth)"))
        assertTrue("完成标记按本轮固定宽度写",
            reader.contains("ReaderTranslationCache.complete(this, cacheUri, cacheTable, mTranslationLayoutWidth)"))
        assertTrue("翻译菜单是否显示清缓存也按当前宽度判定",
            reader.contains("translationTableName(), translationLayoutWidth())"))
    }

    @Test
    fun `03 清缓存覆盖所有宽度变体，批量导出另走任意宽度查找`() {
        val cache = projectText("brailleback/src/main/java/com/linxi/brailleback/ReaderTranslationCache.kt")
        assertTrue(cache.contains("|w=\$layoutWidth"))
        assertTrue("clear 应遍历全部宽度", cache.contains("for (width in 0..MAX_LAYOUT_WIDTH)"))
        assertTrue("批量导出需要任意宽度查找", cache.contains("fun readAnyWidth("))
        val batch = projectText("brailleback/src/main/java/com/linxi/brailleback/batch/BatchExportRunner.kt")
        assertTrue("批量导出改走 readAnyWidth，避免结构化书缓存全 miss",
            batch.contains("ReaderTranslationCache.readAnyWidth(context, uri, job.tableName)"))
    }

    private fun projectText(rel: String): String {
        val candidates = listOf(File(rel), File("..", rel), File("../..", rel))
        return candidates.firstOrNull { it.isFile }?.readText() ?: error("找不到 $rel")
    }
}