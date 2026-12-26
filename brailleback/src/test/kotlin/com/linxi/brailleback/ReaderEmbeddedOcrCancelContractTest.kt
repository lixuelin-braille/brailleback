/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 04-05 补：阅读器内嵌图 OCR 取消控件接线契约。
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderEmbeddedOcrCancelContractTest {

    private val base = "brailleback/src/main/java/com/linxi/brailleback/"

    private fun text(rel: String): String {
        val candidates = listOf(File(base + rel), File("..", base + rel), File("../..", base + rel))
        return candidates.firstOrNull { it.isFile }?.readText() ?: error("找不到 $rel")
    }

    @Test
    fun `01 弹窗类型与取消按钮已接入阅读器`() {
        val screen = text("compose/BrailleReaderScreen.kt")
        assertTrue(screen.contains("data class OcrProgress("))
        assertTrue(screen.contains("is ReaderDialog.OcrProgress -> OcrProgressDialog("))
        assertTrue(screen.contains("actions.dialogs.onOcrCancel"))
        val dialogs = text("compose/ReaderDialogs.kt")
        assertTrue(dialogs.contains("fun OcrProgressDialog("))
        assertTrue("取消键与点窗外都回调 onCancel",
            dialogs.contains("onDismissRequest = onCancel") && dialogs.contains("onClick = onCancel"))
        val actions = text("compose/ReaderActions.kt")
        assertTrue(actions.contains("val onOcrCancel: () -> Unit"))
        val activity = text("BrailleReaderActivity.kt")
        assertTrue("Activity 已接线取消回调", activity.contains("onOcrCancel = ::cancelEmbeddedOcr"))
    }

    @Test
    fun `02 内嵌 OCR 传入取消判定并区分取消与打开失败`() {
        val loader = text("ReaderFileLoader.kt")
        assertTrue("加载器应把取消标记传给 OCR", loader.contains("isCancelled = { mEmbeddedOcrCancelled"))
        assertTrue("进度回来要刷新弹窗文案", loader.contains("readerDialog = current.copy(message = message)"))
        assertTrue("取消时置标记、关窗、中断线程并播报", loader.contains("fun BrailleReaderActivity.cancelEmbeddedOcr()"))
        assertTrue(loader.contains("mEmbeddedOcrThread?.interrupt()"))
        assertTrue(loader.contains("announce(getString(R.string.ocr_cancelled))"))
        assertTrue("取消不当成打开失败", loader.contains("catch (e: EmbeddedOcrCancelledException)"))
        assertTrue("取消异常单独定义", loader.contains("class EmbeddedOcrCancelledException"))
    }

    @Test
    fun `03 进度弹窗双语标题齐全`() {
        assertTrue(projectText("brailleback/src/main/res/values-zh-rCN/strings_fix257_ocr.xml")
            .contains("name=\"reader_ocr_progress_title\""))
        assertTrue(projectText("brailleback/src/main/res/values/strings_fix257_ocr.xml")
            .contains("name=\"reader_ocr_progress_title\""))
    }

    private fun projectText(rel: String): String {
        val candidates = listOf(File(rel), File("..", rel), File("../..", rel))
        return candidates.firstOrNull { it.isFile }?.readText() ?: error("找不到 $rel")
    }
}