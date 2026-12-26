/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * docs/256 导出自定义版面接线契约（纯 JVM 源码钉）：
 *
 * 1. 阅读器导出弹窗含「方数」入口，两级弹窗（方数列表 / 双输入自定义）都接同一 store；
 * 2. 设置页与阅读器读写同一个 ExportSettingsStore，key 与存储格式不变；
 * 3. 新增文案中英两套齐全，带占位符的句子占位符一致。
 */

package com.linxi.brailleback.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExportCustomLayoutContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val base = "brailleback/"
    private val readerSource = base + "src/main/java/com/linxi/brailleback/ReaderExport.kt"
    private val formatSource = base + "src/main/java/com/linxi/brailleback/ReaderExportFormat.kt"
    private val settingsSource =
        base + "src/main/java/com/linxi/brailleback/export/ExportSettingsComposeActivity.kt"
    private val storeSource =
        base + "src/main/java/com/linxi/brailleback/export/ExportSettingsStore.kt"
    private val zhXml = base + "src/main/res/values-zh-rCN/strings_fix256_export.xml"
    private val enXml = base + "src/main/res/values/strings_fix256_export.xml"

    private val newKeys = listOf(
        "braille_reader_export_setup_cells",
        "braille_reader_export_setup_cells_desc",
        "braille_reader_export_cells_title",
        "braille_reader_export_cells_current",
        "braille_reader_export_custom_title",
        "braille_reader_export_custom_cells_hint",
        "braille_reader_export_custom_lines_hint",
        "braille_reader_export_custom_invalid_cells",
        "braille_reader_export_custom_invalid_lines",
        "export_settings_custom_cells_title",
        "export_settings_custom_lines_title",
        "export_settings_custom_cells_hint",
        "export_settings_custom_lines_hint",
        "export_settings_custom_invalid_cells",
        "export_settings_custom_invalid_lines",
    )

    private fun stringValue(xml: String, key: String): String =
        Regex("""<string name="${Regex.escape(key)}">(.*?)</string>""")
            .find(xml)?.groupValues?.get(1)?.trim('"')
            ?: error("缺少字符串键 $key")

    private fun placeholders(value: String): List<String> =
        Regex("""%\d+\$[sd]""").findAll(value).map { it.value }.sorted().toList()

    @Test
    fun `阅读器弹窗有格式和方数入口与两级自定义弹窗`() {
        val reader = text(readerSource)
        // 顶层四分派走纯模型，不在 Activity 里写死序号。
        assertTrue(reader.contains("ReaderExportDialogModel.actionAt(index)"))
        assertTrue(reader.contains("ExportSetupAction.FORMAT -> showExportFormatDialog()"))
        // 格式列表与导出格式 store 已接线，不能只留设置页（拆到 ReaderExportFormat.kt 控函数数）。
        val format = text(formatSource)
        assertTrue(format.contains("ReaderDialog.ExportFormatChoices("))
        assertTrue(format.contains("ExportSettingId.FORMAT"))
        assertTrue(format.contains("ExportSettingsStore.put(this, ExportSettingId.FORMAT, key)"))
        // 新增弹窗类型必须挂在 ExportDialogHost 路由里，漏了会静默不显示。
        val screen = text(base + "src/main/java/com/linxi/brailleback/compose/BrailleReaderScreen.kt")
        assertTrue(screen.contains("is ReaderDialog.ExportFormatChoices -> ListDialog("))
        assertTrue(
            Regex("""is ReaderDialog\.ExportFormat,\s+is ReaderDialog\.ExportFormatChoices,""")
                .containsMatchIn(screen),
        )
        // 方数列表与双输入弹窗都已接线。
        assertTrue(reader.contains("ReaderDialog.ExportCells("))
        assertTrue(reader.contains("ReaderDialog.ExportCustomGeometry("))
        // 固定档与自定义都写回同一个 store 的同一对 key。
        assertTrue(reader.contains("ExportSettingId.LINE_CELLS"))
        assertTrue(reader.contains("ExportSettingId.PAGE_LINES"))
        assertTrue(reader.contains("ExportSettingsStore.put(this, ExportSettingId.LINE_CELLS"))
        assertTrue(reader.contains("ExportSettingsStore.put(this, ExportSettingId.PAGE_LINES"))
        // 子列表取消/返回回主弹窗，而不是断掉导出链路。
        val activity = text(base + "src/main/java/com/linxi/brailleback/BrailleReaderActivity.kt")
        assertTrue(activity.contains("onExportFormatBack = ::showExportSetup"))
        assertTrue(activity.contains("onExportFormatPick = ::onExportFormatPicked"))
    }

    @Test
    fun `格式入口文案中英两套齐全且占位符一致`() {
        val zh = text(base + "src/main/res/values-zh-rCN/strings_fix259_export.xml")
        val en = text(base + "src/main/res/values/strings_fix259_export.xml")
        val keys = listOf(
            "braille_reader_export_setup_format",
            "braille_reader_export_setup_format_desc",
            "braille_reader_export_format_title",
        )
        keys.forEach { key ->
            assertTrue("中文缺少 $key", Regex("""<string name="$key">""").containsMatchIn(zh))
            assertTrue("英文缺少 $key", Regex("""<string name="$key">""").containsMatchIn(en))
        }
        assertEquals(
            placeholders(stringValue(zh, "braille_reader_export_setup_format")),
            placeholders(stringValue(en, "braille_reader_export_setup_format")),
        )
    }

    @Test
    fun `设置页自定义弹窗走同一 store 且不另留 key`() {
        val settings = text(settingsSource)
        assertTrue(settings.contains("SettingsCustomNumberDialog("))
        assertTrue(settings.contains("ExportSettingsStore.put(this, id,"))
        val store = text(storeSource)
        // 存储格式不变：方数字符串、行数 int，key 名沿用旧键。
        assertTrue(store.contains("K_CELLS = \"export_line_cells\""))
        assertTrue(store.contains("K_PAGE_LINES = \"export_page_lines\""))
        assertTrue(store.contains("ExportSettingId.LINE_CELLS -> editor.putString(K_CELLS, value)"))
        assertTrue(store.contains("ExportSettingId.PAGE_LINES -> editor.putInt(K_PAGE_LINES"))
    }

    @Test
    fun `新增文案中英两套齐全`() {
        val zh = text(zhXml)
        val en = text(enXml)
        newKeys.forEach { key ->
            assertTrue("中文缺少 $key", Regex("""<string name="$key">""").containsMatchIn(zh))
            assertTrue("英文缺少 $key", Regex("""<string name="$key">""").containsMatchIn(en))
        }
    }

    @Test
    fun `带占位符的句子中英占位符一致`() {
        val zh = text(zhXml)
        val en = text(enXml)
        // 方数条目带当前方数 %1$d，两套必须一致，否则格式化抛异常。
        assertEquals(
            placeholders(stringValue(zh, "braille_reader_export_setup_cells")),
            placeholders(stringValue(en, "braille_reader_export_setup_cells")),
        )
    }
}
