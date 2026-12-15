/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「盲文导出设置」契约（纯 JVM）：
 *
 * 1. 五组固定为「格式 / 版面 / 拆分 / 内容 / 批量」，项数 1+3+3+2+3 = 12；
 * 2. 默认值与现有导出流程一致（BRF、跟随点显、25 行、不带页码、按页拆、书名+序号、同名改名），
 *    搬家不改行为；
 * 3. 每行读「项名 → 当前值 → 改动后影响」；
 * 4. 旧 key 迁移保值：旧 key 有值、新 key 还没有时搬过去；新 key 已有值绝不覆盖；
 * 5. 拆分命名规则由同一份模型给出（书名+序号 → `书名-01.brf`）。
 */

package com.linxi.brailleback.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ExportSettingsModelTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val base = "brailleback/"

    @Test
    fun `五组与项数固定`() {
        val groups = ExportSettingsModel.groups(ExportSettingsValues())
        assertEquals(
            listOf("格式", "版面", "拆分", "内容", "批量"),
            groups.map { it.label },
        )
        assertEquals(listOf(1, 3, 3, 2, 3), groups.map { it.rows.size })
        assertEquals(12, groups.sumOf { it.rows.size })
    }

    @Test
    fun `默认值与现有导出流程一致`() {
        val values = ExportSettingsValues()
        assertEquals("brf", values.format)
        assertEquals("follow", values.lineCells)
        assertEquals(25, values.pageLines)
        assertFalse("页码默认不带（沿用现有）", values.pageNumbers)
        assertEquals("拆分默认沿用 500 页一卷", 500, values.volumeLimit)
        assertEquals("page", values.splitMode)
        assertEquals("book_index", values.nameRule)
        assertEquals("rename", values.duplicatePolicy)
        assertTrue("原标记默认保留", values.keepMarkers)
    }

    @Test
    fun `每行读项名当前值与影响`() {
        val row = ExportSettingsModel.groups(ExportSettingsValues())
            .flatMap { it.rows }
            .first { it.id == ExportSettingId.FORMAT }
        assertTrue(row.readText.startsWith("导出格式，当前值 BRF（盲文原字符），改动后影响"))
    }

    @Test
    fun `未选导出目录时读成暂不可用`() {
        val row = ExportSettingsModel.groups(ExportSettingsValues())
            .flatMap { it.rows }
            .first { it.id == ExportSettingId.EXPORT_DIR }
        assertTrue("空目录必须读成暂不可用：${row.value}", row.value.contains("暂不可用"))
        assertTrue("还要说明原因", row.value.contains("还没选过目录"))
    }

    @Test
    fun `迁移保留旧值且不覆盖新值`() {
        // 旧 key 有值、新 key 没有：搬过去。
        val moved = ExportSettingsModel.migrations(
            mapOf("braille_export_format" to "unicode", "brf_split_pages_per_volume" to 50),
        )
        assertEquals("unicode", moved["export_format"])
        assertEquals(50, moved["export_volume_limit"])

        // 新 key 已有值：不覆盖（否则用户新设的值会被旧值打回）。
        val kept = ExportSettingsModel.migrations(
            mapOf("braille_export_format" to "brf", "export_format" to "unicode"),
        )
        assertFalse("新 key 已有值就不该再搬旧值", kept.containsKey("export_format"))
    }

    @Test
    fun `拆分命名规则`() {
        assertEquals(
            "书-01.brf",
            ExportSettingsModel.splitFileName("书", 1, ".brf", "book_index"),
        )
        assertEquals(
            "书-12.unbrf",
            ExportSettingsModel.splitFileName("书", 12, "unbrf", "book_index"),
        )
        assertEquals(
            "书.brf",
            ExportSettingsModel.splitFileName("书", 3, "brf", "book_only"),
        )
    }

    @Test
    fun `按钮侧读同一份默认值`() {
        val split = text(base + "src/main/java/com/linxi/brailleback/split/BrfSplitActivity.kt")
        assertTrue(
            "拆分页必须从导设置读默认值，不能留第二套硬编码",
            split.contains("ExportSettingsStore.load("),
        )
        assertTrue(
            "读到的值必须真的被用作每卷上限",
            split.contains("BrfSplit.clampPerVolume(unit, values.volumeLimit)"),
        )
        assertTrue(
            "页内加减按钮必须写回设置，不许留页内临时值",
            split.contains("ExportSettingsStore.put(this, ExportSettingId.VOLUME_LIMIT"),
        )
        // 设置页与 store 同属一个包，键名只在这里出现一次。
        val store = text(base + "src/main/java/com/linxi/brailleback/export/ExportSettingsStore.kt")
        assertEquals(
            "store 里每个新 key 只能定义一次",
            1,
            Regex("""const val K_FORMAT = "export_format"""").findAll(store).count(),
        )
    }

    @Test
    fun `阅读器导出只认设置且不再留页内版面选择`() {
        val reader = text(base + "src/main/java/com/linxi/brailleback/ReaderExport.kt")
        assertTrue(
            "导出方案只能由 ExportRuntime.plan 算",
            reader.contains("ExportRuntime.plan(ExportSettingsStore.load(this), mReportedCells)"),
        )
        assertTrue(
            "版面必须取自方案",
            reader.contains("internal fun BrailleReaderActivity.resolvedGeometry(): PageGeometry = exportPlan().geometry"),
        )
        assertTrue(
            "页码必须取自方案",
            reader.contains("internal fun BrailleReaderActivity.pageNumbersEnabled(): Boolean = exportPlan().pageNumbers"),
        )
        // 页内选版面、自定义方数、页内改页码一律不该再存在。
        listOf("showGeometryDialog", "onGeometryPicked", "onCustomGeometryConfirmed",
            "saveGeometry(", "saveFollowDisplay(", "savePageNumbers(").forEach { gone ->
            assertFalse("$gone 必须删掉（版面只从设置页改）", reader.contains(gone))
        }
    }
}
