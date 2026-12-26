/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读界面的可达性/交互契约：
 *  1. 根布局不得 mergeDescendants，否则整屏合成一个语义节点，正文读不出来；
 *  2. 没有内容时不摆一排停用按钮，只留提示；
 *  3. 阅读界面不再有「打开书籍」按钮，入口统一在书架；
 *  4. 翻译服务未就绪时先铺原文，不让用户对着空屏等。
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderScreenUxContractTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/linxi/brailleback/$rel"),
            File("brailleback/src/main/java/com/linxi/brailleback/$rel"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("找不到源文件：$rel")
        return file.readText()
    }

    @Test
    fun `根布局不再整屏合并语义`() {
        val screen = source("compose/BrailleReaderScreen.kt")
        // 根 Column 的修饰符链里不能出现 mergeDescendants；
        // 弹窗里的合并是另一回事，它只包住单行选项。
        val rootBlock = screen.substringAfter("Column(")
            .substringBefore(") {")
        assertTrue("根布局仍在合并整屏语义：$rootBlock",
            !rootBlock.contains("mergeDescendants"))
    }

    @Test
    fun `无内容时不摆一排停用按钮`() {
        val screen = source("compose/BrailleReaderScreen.kt")
        assertTrue("按钮区没有被 hasContent 包住",
            screen.contains("if (uiState.hasContent) {"))
        assertTrue("状态里缺少 hasContent", screen.contains("val hasContent: Boolean"))
    }

    @Test
    fun `阅读界面没有打开书籍按钮`() {
        val screen = source("compose/BrailleReaderScreen.kt")
        assertTrue("阅读界面仍有「打开」按钮", !screen.contains("labels.open"))
        assertTrue("onOpen 回调没清掉", !screen.contains("onOpen"))
    }

    @Test
    fun `翻译未就绪先显示原文而不是空屏`() {
        val activity = source("BrailleReaderActivity.kt")
        val waitingBlock = activity.substringAfter("if (translator == null) {")
            .substringBefore("return\n        }")
        assertTrue("未就绪时没有铺原文：$waitingBlock",
            waitingBlock.contains("setBrailleStream(") &&
                waitingBlock.contains("isTranslated = false"))
        assertTrue("未就绪时没有给出提示", waitingBlock.contains(
            "braille_reader_translator_pending"))
    }

    @Test
    fun `阅读界面没有发送点显按钮`() {
        val screen = source("compose/BrailleReaderScreen.kt")
        assertTrue("发送点显按钮又回来了", !screen.contains("labels.send"))
        assertTrue("onSend 回调没清掉", !screen.contains("onSend"))
        assertTrue("sendEnabled 状态没清掉", !screen.contains("sendEnabled"))
        // 去掉按钮不等于去掉推屏：连上点显器/翻页仍要自动发当前屏。
        val activity = source("BrailleReaderActivity.kt")
        assertTrue("自动推屏被误删", activity.contains("sendToDisplay()"))
    }

    @Test
    fun `阅读器底部不再显示导航提示`() {
        val screen = source("compose/BrailleReaderScreen.kt")
        assertTrue("提示字段还在", !screen.contains("navHint"))
        assertTrue("提示文案还在", !screen.contains("braille_reader_nav_hint"))
        assertTrue("段号小字还在", !screen.contains("scrollState.pageInfo"))
    }

    @Test
    fun `打开书籍后标题改为书名`() {
        val loader = source("ReaderFileLoader.kt")
        assertTrue("打开成功后没有设置标题", loader.contains("setTitle("))
        assertTrue("ActionBar 标题没有显式刷新", loader.contains("actionBar?.title"))
        assertTrue("标题没有走书名清洗", loader.contains("readerBookTitle(name)"))
        assertTrue("书名清洗没有剥扩展名", loader.contains("OpenWithFormats.SUPPORTED_EXT"))
    }

    @Test
    fun `汉字书打开不自动翻译，导出时按需翻译`() {
        val loader = source("ReaderFileLoader.kt")
        val textBranch = loader.substringAfter("BrailleFileDecoder.ContentKind.TEXT -> {")
            .substringBefore("BrailleFileDecoder.ContentKind.ASCII -> {")
        assertTrue("打开汉字书仍会自动翻译", !textBranch.contains("startTranslation("))
        assertTrue("打开汉字书没有铺原文流", textBranch.contains("showSourceText("))
        val activity = source("BrailleReaderActivity.kt")
        val exportBlock = activity.substringAfter("private fun showExportMenu() {")
            .substringBefore("// 标题与说明都按")
        assertTrue("导出没有检查未翻译的原文流",
            exportBlock.contains("mSourceKind == ReaderSourceKind.TEXT && !mIsTranslated"))
        assertTrue("导出时没有按需启动翻译",
            exportBlock.contains("startTranslation("))
        assertTrue("没说明「正在翻译，翻完导出」", exportBlock.contains(
            "braille_reader_export_wait_translate"))
        assertTrue("翻译完没接着打开导出（mPendingExport 未落地）",
            activity.contains("if (mPendingExport)"))
    }

    @Test
    fun `翻译服务久不就绪会说一次不可用`() {
        val activity = source("BrailleReaderActivity.kt")
        assertTrue("没有翻译不可用提示",
            activity.contains("braille_reader_translator_unavailable"))
        assertTrue("延时没走 lifecycleScope（裸 Handler 会在销毁后回调）",
            activity.contains("lifecycleScope.launch {") &&
                activity.contains("TRANSLATOR_WARN_DELAY_MS"))
    }
}
