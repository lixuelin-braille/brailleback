/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * docs/254 分区 C（阅读界面交互与书架）01 修复契约（纯 JVM，不跑模拟器）。
 *
 * 与既有 Docs251/OpenWith 契约同一套「读源码钉接线 + 双语案齐全」的写法：
 * 弹窗/播报/起组件的行为散在 Activity 与 Compose 里，JVM 单测弹不出界面，
 * 退一步把关键接线与文案钉住，防止后续改动把已修的问题退回去。
 */

package com.linxi.brailleback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ReaderFix254Partition01ContractTest {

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

    private val newKeys = listOf(
        "braille_reader_bm_clear_all_confirm",
        "braille_reader_bm_clear_cancelled",
        "braille_reader_open_failed_title",
        "braille_reader_open_failed_retry",
        "braille_reader_open_failed_back_shelf",
        "braille_reader_progress_restore_failed",
        "braille_reader_font_size_picked",
        "bookshelf_name_empty",
        "bookshelf_rename_done",
        "bookshelf_import_single_done",
        "bookshelf_import_single_failed",
    )

    @Test
    fun `01 新增文案中英文都齐`() {
        val zh = res("values-zh-rCN/strings_fix254_01.xml")
        val en = res("values/strings_fix254_01.xml")
        newKeys.forEach { key ->
            assertTrue("中文缺 $key", zh.contains("name=\"$key\""))
            assertTrue("英文缺 $key", en.contains("name=\"$key\""))
        }
    }

    @Test
    fun `01-01 清空书签走二次确认且取消有播报`() {
        val bookmarks = source("ReaderBookmarks.kt")
        assertTrue("清空入口应先弹确认弹窗",
            bookmarks.contains("ReaderDialog.ClearAllBookmarks"))
        assertTrue("确认回调真正清空", bookmarks.contains("onBookmarkClearAllConfirmed"))
        assertTrue("取消回调只播报不清空", bookmarks.contains("onBookmarkClearAllCancelled"))
        val screen = source("compose/BrailleReaderScreen.kt")
        assertTrue("确认弹窗接到确认回调", screen.contains("onClearConfirm"))
        assertTrue("确认弹窗接到取消回调", screen.contains("onClearCancel"))
    }

    @Test
    fun `01-02 残留 announce+Toast 双发已并入 notifyUser`() {
        val activity = source("BrailleReaderActivity.kt")
        assertFalse("导出空内容仍 announce+Toast 双发",
            activity.contains("announce(getString(R.string.braille_reader_export_empty))"))
        assertFalse("翻译等待仍 announce+Toast 双发",
            activity.contains("announce(getString(R.string.braille_reader_export_wait_translate))"))
        assertFalse("翻译未就绪仍 announce+Toast 双发",
            activity.contains("announce(getString(R.string.braille_reader_export_need_translate))"))
        assertFalse("清缓存仍 announce+Toast 双发",
            activity.contains("val msg = getString(R.string.braille_reader_translate_cache_cleared)"))
        val layout = source("ReaderLayoutMode.kt")
        assertFalse("排版开关仍 announce+Toast 双发",
            layout.contains("announce(message)"))
    }

    @Test
    fun `01-03 失败有兜底弹窗与重试回架入口`() {
        val screen = source("compose/BrailleReaderScreen.kt")
        assertTrue("定义打开失败弹窗", screen.contains("data class OpenFailed("))
        val activity = source("BrailleReaderActivity.kt")
        assertTrue("失败弹窗接重试动作", activity.contains("onRetryOpen"))
        assertTrue("失败弹窗接返回书架动作", activity.contains("onBackToShelf"))
        val loader = source("ReaderFileLoader.kt")
        assertTrue("OCR 空结果走统一提示", loader.contains("notifyUser(R.string.ocr_empty"))
        val intake = source("OpenWithIntake.kt")
        assertTrue("外部打开失败走统一 feedback", intake.contains("private fun feedback("))
        val progress = source("ReaderProgressStore.kt")
        assertTrue("进度还原失败有提示",
            progress.contains("braille_reader_progress_restore_failed"))
    }

    @Test
    fun `01-04 书架删书重识别改名走统一提示`() {
        val shelf = source("compose/BookshelfController.kt")
        assertTrue("删书走统一提示", shelf.contains("notifyUser(activity.getString(R.string.bookshelf_deleted))"))
        assertTrue("重识别走统一提示", shelf.contains("R.string.bookshelf_reocr_cleared"))
        assertTrue("空名不静默", shelf.contains("R.string.bookshelf_name_empty"))
        assertTrue("改名成功有播报", shelf.contains("R.string.bookshelf_rename_done"))
    }

    @Test
    fun `01-05 选完字号播报所选档位`() {
        val bookmarks = source("ReaderBookmarks.kt")
        assertTrue("字号选中后播报档位",
            bookmarks.contains("braille_reader_font_size_picked"))
    }

    @Test
    fun `01-06 更多菜单 FIND 死分支已删`() {
        val screen = source("compose/BrailleReaderScreen.kt")
        assertFalse("MoreAction 枚举仍含 FIND", screen.contains("FIND"))
        val activity = source("BrailleReaderActivity.kt")
        assertFalse("when 仍有不可达的 FIND 分支", activity.contains("MoreAction.FIND ->"))
    }

    @Test
    fun `01-07 滑块不再重复 stateDescription 播报`() {
        val scrubber = source("compose/ScrubberBar.kt")
        assertFalse("滑块仍把 stateDescription 设成同值",
            scrubber.contains("stateDescription = description"))
        assertFalse("stateDescription 导入已清", scrubber.contains("semantics.stateDescription"))
    }

    @Test
    fun `01-08 滑块回调读最新状态而非旧闭包`() {
        val scrubber = source("compose/ScrubberBar.kt")
        assertTrue("setProgress 读最新下标", scrubber.contains("currentIndex.value"))
        assertTrue("setProgress 读最新 seek 回调", scrubber.contains("currentOnSeek.value"))
        assertTrue("setProgress 读最新溢出回调", scrubber.contains("currentOnOverflow.value"))
        assertTrue("双击动作读最新编辑回调", scrubber.contains("currentOnEdit.value"))
    }

    @Test
    fun `01-09 未消费禁用字段已从状态与调用方删除`() {
        val removed = listOf("prevEnabled", "nextEnabled", "gotoEnabled", "exportEnabled", "translateEnabled")
        val screen = source("compose/BrailleReaderScreen.kt")
        val navigator = source("ReaderPageNavigator.kt")
        removed.forEach { field ->
            assertFalse("ReaderUiState 仍含 $field", screen.contains(field))
            assertFalse("updateUiState 仍写 $field", navigator.contains(field))
        }
    }

    @Test
    fun `01-10 单本导入成功先播报再跳转`() {
        val shelf = source("compose/BookshelfController.kt")
        assertTrue("单本导入成功有播报", shelf.contains("bookshelf_import_single_done"))
        assertTrue("起阅读器失败走统一提示", shelf.contains("bookshelf_import_single_failed"))
    }
}
