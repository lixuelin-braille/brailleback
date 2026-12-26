/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * docs/251 实施方案的源码与文案契约（纯 JVM，不跑模拟器）。
 *
 * 这些行为大多散在 Activity / SAF 回调里，JVM 单测没法真的弹出悬浮窗或写 SAF；
 * 退一步用契约钉住「0 期与 1 期的关键接线没被后续改动删掉」以及两份 strings 同步。
 */

package com.linxi.brailleback

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Docs251ContractTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/linxi/brailleback/$rel"),
            File("brailleback/src/main/java/com/linxi/brailleback/$rel"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("找不到源文件：$rel")
    }

    private fun res(rel: String): String {
        val candidates = listOf(
            File("src/main/res/$rel"),
            File("brailleback/src/main/res/$rel"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("找不到资源：$rel")
    }

    @Test
    fun `0期新增与改名的文案中英文都齐`() {
        val keys = listOf(
            "braille_reader_number_invalid",
            "braille_reader_toc_loading",
            "braille_reader_toc_fallback_title",
            "braille_reader_bookmarks_title_count",
            "braille_reader_export_progress_working",
            "braille_reader_export_folder",
            "braille_reader_export_done_title",
            "braille_reader_export_open_folder",
            "braille_reader_audit_skipped_items",
            "braille_reader_audit_skipped_unmapped",
            "braille_reader_audit_skipped_contraction",
            "braille_reader_audit_skipped_txt",
            "braille_reader_opening",
            "braille_reader_translator_pending_status",
            "braille_reader_translating_status",
        )
        val zh = res("values-zh-rCN/strings.xml")
        val en = res("values/strings.xml")
        keys.forEach { key ->
            assertTrue("中文缺 $key", zh.contains("name=\"$key\""))
            assertTrue("英文缺 $key", en.contains("name=\"$key\""))
        }
        val zhSplit = res("values-zh-rCN/strings_brf_split.xml")
        val enSplit = res("values/strings_brf_split.xml")
        listOf("brf_split_cancelled", "brf_split_cleaned").forEach { key ->
            assertTrue("中文缺 $key", zhSplit.contains("name=\"$key\""))
            assertTrue("英文缺 $key", enSplit.contains("name=\"$key\""))
        }
    }

    @Test
    fun `数字输入有label与越界提示且不再静默关窗`() {
        val dialogs = source("compose/ReaderDialogs.kt")
        assertTrue("缺少共用的数字校验弹窗", dialogs.contains("private fun NumericInputDialog("))
        assertTrue("输入框说明应为 label 而非 placeholder", dialogs.contains("label = { Text(hint) }"))
        assertTrue("越界要行内报错", dialogs.contains("isError = error != null"))
        assertTrue("越界要主动播报", dialogs.contains("announceForAccessibility(invalidMessage)"))
        val bookmarks = source("ReaderBookmarks.kt")
        assertTrue("跳页弹窗要带上限与错误文案", bookmarks.contains("braille_reader_number_invalid"))
        assertTrue("书签夹标题带条数", bookmarks.contains("braille_reader_bookmarks_title_count"))
    }

    @Test
    fun `目录识别有加载占位与回落说明且关闭会取消检测`() {
        val toc = source("ReaderTocBookmarks.kt")
        assertTrue("点目录后没有加载占位", toc.contains("ReaderDialog.Loading("))
        assertTrue("加载占位要播报在识别", toc.contains("braille_reader_toc_loading"))
        assertTrue("检测失败/无章节回落要标 fallback", toc.contains("showPageGroupedToc(table, fallback = true)"))
        assertTrue("回落标题要说明按页分组", toc.contains("braille_reader_toc_fallback_title"))
        val activity = source("BrailleReaderActivity.kt")
        assertTrue("关闭加载占位时取消目录检测",
            activity.contains("if (readerDialog is ReaderDialog.Loading) cancelTocDetect()"))
    }

    @Test
    fun `旁路导出统一进度取消清理与写后回读`() {
        val export = source("ReaderExport.kt")
        val bypassCalls = Regex("""startBypassExportProgress\(\)""").findAll(export).count()
        assertTrue("原文件/汉字版/目录三条旁路都要起进度（实际 $bypassCalls）", bypassCalls >= 3)
        assertTrue("原文件复制要检查协作式取消", export.contains("isExportWorkCancelled()"))
        assertTrue("失败/取消要清半成品", export.contains("ExportFileCleanup.deletePartial"))
        assertTrue("写后要回读校验", export.contains("verifyExportReadback(committed, writtenBytes)"))
        assertTrue("完成卡要列所在目录", export.contains("folderUriOfDocument(uri)"))
        val excerpt = source("WriterExcerpt.kt")
        assertTrue("摘录也要接统一进度", excerpt.contains("startBypassExportProgress()"))
        assertTrue("摘录也要写后回读", excerpt.contains("writeVerifiedBytes"))
    }

    @Test
    fun `批量导出走临时文档原子提交`() {
        val runner = source("batch/BatchExportRunner.kt")
        assertTrue("批量开流要走原子写",
            runner.contains("SafDocuments.openWriteAtomic(context, tree, fileName, mime, overwrite)"))
        val saf = source("batch/SafDocuments.kt")
        assertTrue("临时文档后缀 .part", saf.contains("val tempName = \"\$fileName.part\""))
        assertTrue("写完才改名提交", saf.contains("DocumentsContract.renameDocument(resolver, tempDoc, fileName)"))
    }

    @Test
    fun `阅读页有常驻状态且读屏时不再Toast双发`() {
        val screen = source("compose/BrailleReaderScreen.kt")
        assertTrue("状态条字段缺失", screen.contains("val statusText: String"))
        assertTrue("状态条未渲染", screen.contains("uiState.statusText.isNotBlank()"))
        val activity = source("BrailleReaderActivity.kt")
        assertTrue("缺少统一结果反馈入口", activity.contains("fun notifyUser("))
        assertTrue("读屏开启时跳过 Toast",
            activity.contains("am?.isEnabled == true && am.isTouchExplorationEnabled"))
        val loader = source("ReaderFileLoader.kt")
        assertTrue("打开大书要立刻播报正在打开", loader.contains("braille_reader_opening"))
        assertTrue("翻译未就绪要挂常驻状态", activity.contains("braille_reader_translator_pending_status"))
    }
}