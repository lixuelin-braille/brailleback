/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 导出收敛与取消/进度反馈的接线契约：纯文本断言源码与双语文案。
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleExportConvergenceContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val base = "brailleback/"
    private val exporterSource = base + "src/main/java/com/linxi/brailleback/BrailleExporter.kt"
    private val exportSource = base + "src/main/java/com/linxi/brailleback/ReaderExport.kt"
    private val screenSource = base + "src/main/java/com/linxi/brailleback/compose/BrailleReaderScreen.kt"
    private val dialogsSource = base + "src/main/java/com/linxi/brailleback/compose/ReaderDialogs.kt"
    private val actionsSource = base + "src/main/java/com/linxi/brailleback/compose/ReaderActions.kt"
    private val activitySource = base + "src/main/java/com/linxi/brailleback/BrailleReaderActivity.kt"
    private val cleanupSource = base + "src/main/java/com/linxi/brailleback/ExportFileCleanup.kt"
    private val zhPath = base + "src/main/res/values-zh-rCN/strings.xml"
    private val enPath = base + "src/main/res/values/strings.xml"

    private fun stringValue(xml: String, key: String): String =
        Regex("""<string name="${Regex.escape(key)}">(.*?)</string>""")
            .find(xml)?.groupValues?.get(1)?.trim('"')
            ?: error("缺少字符串键 $key")

    private fun placeholders(value: String): List<String> =
        Regex("""%\d+\$[sd]""").findAll(value).map { it.value }.sorted().toList()

    @Test
    fun exporterHasSingleStreamingImplementation() {
        val source = text(exporterSource)
        assertTrue("普通导出必须委托 exportStreaming",
            source.contains("val result = exportStreaming("))
        listOf("private fun exportBrf", "private fun exportBrl", "private fun exportUnicodeTxt")
            .forEach { gone ->
                assertFalse("不得保留第二套整份导出实现：$gone", source.contains(gone))
            }
    }

    @Test
    fun readerExportCancelsAndCleansPartialFile() {
        val source = text(exportSource)
        assertTrue("写盘路径必须传协作式取消",
            source.contains("isCancelled = cancelled"))
        assertTrue("写盘路径必须传进度回调",
            source.contains("onProgress = onProgress"))
        assertTrue("取消异常必须清理半成品 SAF 文件",
            source.contains("ExportFileCleanup.deletePartial(contentResolver, uri)"))
        assertTrue("取消清理后要有明确播报",
            source.contains("braille_reader_export_cancelled_cleaned"))
        assertTrue("进度对话框必须接入 ReaderDialog.ExportProgress",
            source.contains("ReaderDialog.ExportProgress"))
        assertTrue("必须提供显式取消动作",
            source.contains("fun BrailleReaderActivity.cancelExport()"))
        assertTrue("预检页数也要响应取消",
            source.contains("isCancelled = { mExportCancelled || isFinishing }") ||
                source.contains("isCancelled = { mExportCancelled || isFinishing })"))
        val cleanup = text(cleanupSource)
        assertTrue("优先用 DocumentsContract.deleteDocument",
            cleanup.contains("DocumentsContract.deleteDocument"))
        assertTrue("不支持时回退 ContentResolver.delete",
            cleanup.contains("resolver.delete(uri, null, null)"))
    }

    @Test
    fun auditReportUsesStreamingAdapter() {
        val source = text(exportSource)
        assertTrue("体检必须走流式适配入口",
            source.contains("ExportAuditAdapter.audit("))
        assertFalse("不得再整本 build 后用非流式 audit",
            source.contains("BrailleAudit.audit("))
        assertTrue("仍必须用进线程前拍好的流快照",
            source.contains("stream = stream"))
        assertTrue("仍必须用进线程前拍好的逐格源区间",
            source.contains("cellSources = cellSources"))
    }

    @Test
    fun progressDialogWiredThroughActionsAndCompose() {
        val screen = text(screenSource)
        assertTrue("ReaderDialogHost 必须分流 ExportProgress",
            screen.contains("ReaderDialog.ExportProgress"))
        assertTrue("导出进度由 ExportProgressDialog 承载",
            screen.contains("ExportProgressDialog("))
        val dialogs = text(dialogsSource)
        assertTrue("进度对话框必须画出进度条",
            dialogs.contains("LinearProgressIndicator("))
        assertTrue("进度对话框必须有取消按钮",
            dialogs.contains("onClick = onCancel"))
        val actions = text(actionsSource)
        assertTrue("动作包必须提供 onExportCancel",
            actions.contains("val onExportCancel: () -> Unit"))
        val activity = text(activitySource)
        assertTrue("Activity 必须接线 cancelExport",
            activity.contains("onExportCancel = ::cancelExport"))
    }

    @Test
    fun progressAndCleanedStringsLocalizedInBothLocales() {
        val zh = text(zhPath)
        val en = text(enPath)
        listOf(
            "braille_reader_export_progress_title",
            "braille_reader_export_progress_message",
            "braille_reader_export_progress_preparing",
            "braille_reader_export_progress_checking",
            "braille_reader_export_cancel_action",
            "braille_reader_export_cancelling",
            "braille_reader_export_cancelled_cleaned",
        ).forEach { key ->
            val zhValue = stringValue(zh, key)
            val enValue = stringValue(en, key)
            assertTrue("中文缺少 $key", zhValue.isNotEmpty())
            assertTrue("英文缺少 $key", enValue.isNotEmpty())
            assertTrue("中英占位符不一致：$key",
                placeholders(zhValue) == placeholders(enValue))
        }
    }
}