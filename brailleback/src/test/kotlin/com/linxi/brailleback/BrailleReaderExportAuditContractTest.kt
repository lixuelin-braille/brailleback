/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 「导出体检」接线契约。纯文本断言：读 strings.xml 与 ReaderExport.kt 源码，不启动 Android。
 *
 * 为什么要这层测试：体检文案键与拼句逻辑被三次并行合流（p1-1 查找、p2-1 两级目录）
 * 一起动过同一个 strings.xml，键被吃掉、占位符被改错都不会让任何单测变红。
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrailleReaderExportAuditContractTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val base = "brailleback/"
    private val zhPath = base + "src/main/res/values-zh-rCN/strings.xml"
    private val enPath = base + "src/main/res/values/strings.xml"
    private val exportSource =
        base + "src/main/java/com/linxi/brailleback/ReaderExport.kt"

    /** 体检文案键（加键时同步这里：这条清单本身就是「不许悄悄消失」的契约）。 */
    private val auditKeys = listOf(
        "title", "close", "summary", "item", "item_line", "item_noline", "omitted", "skipped",
    ).map { "braille_reader_audit_$it" }

    private fun stringValue(xml: String, key: String): String =
        Regex("""<string name="${Regex.escape(key)}">(.*?)</string>""")
            .find(xml)?.groupValues?.get(1)?.trim('"')
            ?: error("缺少字符串键 $key")

    /** 位置参数 `%1$d` / `%2$s` 的集合，用于核对中英两套占位符是否一致。 */
    private fun placeholders(value: String): List<String> =
        Regex("""%\d+\$[sd]""").findAll(value).map { it.value }.sorted().toList()

    @Test
    fun auditKeysExistInBothLocales() {
        val zhXml = text(zhPath)
        val enXml = text(enPath)
        auditKeys.forEach { key ->
            val pattern = """<string name="$key">""".toRegex()
            assertTrue("中文缺少 $key", pattern.containsMatchIn(zhXml))
            assertTrue("英文缺少 $key", pattern.containsMatchIn(enXml))
        }
    }

    @Test
    fun auditPlaceholdersMatchBetweenLocales() {
        val zhXml = text(zhPath)
        val enXml = text(enPath)
        auditKeys.forEach { key ->
            assertEquals(
                "中英占位符不一致：$key",
                placeholders(stringValue(zhXml, key)),
                placeholders(stringValue(enXml, key)),
            )
        }
    }

    @Test
    fun titleCarriesNoCountsAndSummaryDoesNotClaimListIsOpen() {
        val zhXml = text(zhPath)
        val enXml = text(enPath)
        // 类数与条数只保留在播报句里：弹窗标题再念同一组数字就是第二遍。
        assertEquals("标题不得带计数（中文）", emptyList<String>(),
            placeholders(stringValue(zhXml, "braille_reader_audit_title")))
        assertEquals("标题不得带计数（英文）", emptyList<String>(),
            placeholders(stringValue(enXml, "braille_reader_audit_title")))
        // 弹窗是播报之后才设的，播报句里说「清单已打开」在中间出错时就是假话。
        assertFalse("播报句不得硬断言清单已打开",
            stringValue(zhXml, "braille_reader_audit_summary").contains("已打开"))
        assertFalse("播报句不得硬断言清单已打开",
            stringValue(enXml, "braille_reader_audit_summary").contains("list is open"))
    }

    @Test
    fun exportSuccessWiresEveryAuditBranch() {
        val source = text(exportSource)
        // 汇总、没跑完、三种定位口径、省略提示，一个都不能缺。
        auditKeys.forEach { key ->
            assertTrue("ReaderExport 未使用 $key", source.contains(key))
        }
        // 20 条上限是读屏可用性的硬约束，改大要有人看见。
        assertTrue("清单上限必须是 20", source.contains("AUDIT_ROWS_PER_KIND = 20"))
        assertTrue("清单必须按上限截断", source.contains("take(AUDIT_ROWS_PER_KIND)"))
        // 纯文本导出不折行不分页，不能对它体检。
        assertTrue("纯文本导出必须跳过体检",
            source.contains("BrailleExportFormat.UNICODE_TXT"))
    }

    @Test
    fun auditReadsSnapshotInsteadOfActivityFields() {
        val source = text(exportSource)
        // 导出期间换书会改写 mStream / mCellSpans / mSourceText：
        // 体检必须用进线程前拍好的局部快照，否则检的是新书、写的是旧书。
        assertTrue("进线程前必须拍流快照", source.contains("val streamSnapshot = mStream"))
        // 流已放宽成 CharSequence：紧凑流必须在后台线程展开成文本，
        // 快照仍要在进线程前拍，否则检的是新书、写的是旧书。
        // 展开后立刻做点位归一（阳光 PUA → Unicode）：导出与体检必须看同一份编码。
        assertTrue("进线程后按快照展开并归一点位",
            source.contains("BrailleExporter.normalizeStream(streamSnapshot.sliceOf(0))"))
        assertTrue("进线程前必须拍源区间快照", source.contains("val cellSources = mCellSpans"))
        assertTrue("进线程前必须拍原文快照", source.contains("val sourceText = mSourceText"))
        assertTrue("体检必须用快照", source.contains("stream = stream"))
        assertTrue("体检必须用快照", source.contains("cellSources = cellSources"))
    }

    @Test
    fun continuousLineNumberIsOneBasedAcrossPages() {
        // 不分页的格式（BRL）只能报连续行号：第 1 页第 1 行 = 第 1 行。
        assertEquals(1, auditContinuousLine(page = 1, lineInPage = 1, linesPerPage = 25))
        assertEquals(25, auditContinuousLine(page = 1, lineInPage = 25, linesPerPage = 25))
        assertEquals(26, auditContinuousLine(page = 2, lineInPage = 1, linesPerPage = 25))
        assertEquals(57, auditContinuousLine(page = 3, lineInPage = 7, linesPerPage = 25))
    }
}
