/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import com.linxi.brailleback.compose.BrailleTableCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * 谷歌方案（[GoogleBrailleCodes]）与 `tablelist.xml`、表包的一致性契约。
 *
 * 两份数据必须逐条互指，任何一处漂移都会让盲用户「界面上看到方案、点显器上没反应」：
 * - Kotlin 里的方案表列出 91 个方案 / 109 个表 id；
 * - XML 里必须正好有这 109 条 `google-*` 条目，locale、点数与方案属性一致；
 * - 二级表必须是 6 点 grade 2（八点方案除外，八点不能带 grade）；
 * - 每张表文件必须真的打进 `translationtables.zip`。
 */
class GoogleBrailleCodesContractTest {

    private fun locate(path: String): File {
        for (prefix in listOf("", "../", "../../", "service/", "../service/")) {
            val f = File(prefix + path)
            if (f.isFile) {
                return f
            }
        }
        error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private data class Row(
        val id: String,
        val locale: String,
        val dots: Int,
        val grade: Int?,
        val fileName: String,
    )

    private fun rows(): List<Row> {
        val xml = locate("src/main/res/xml/tablelist.xml").readText()
            .replace(Regex("""<!--[\s\S]*?-->"""), "")
        return Regex("""<table\b([^>]*?)/>""").findAll(xml).map { match ->
            val attrs = match.groupValues[1]
            fun attr(name: String) =
                Regex("""$name="([^"]+)"""").find(attrs)?.groupValues?.get(1)
                    ?: error("table 条目缺 $name：$attrs")
            Row(
                id = attr("id"),
                locale = attr("locale"),
                dots = attr("dots").toInt(),
                grade = Regex("""grade="(\d+)"""").find(attrs)?.groupValues?.get(1)?.toInt(),
                fileName = attr("fileName"),
            )
        }.toList()
    }

    private fun archiveEntries(): List<String> {
        val zip = ZipFile(locate("src/main/res/raw/translationtables.zip"))
        return zip.use { z -> z.entries().toList().filter { !it.isDirectory }.map { it.name } }
    }

    @Test
    fun catalogHasNinetyOneCodesAndHundredNineTables() {
        assertEquals("谷歌方案 91 个（STUB 不对外）", 91, GoogleBrailleCodes.entries.size)
        assertEquals(
            "方案 key 不能重复",
            GoogleBrailleCodes.entries.size,
            GoogleBrailleCodes.entries.map { it.key }.toSet().size,
        )
        val ids = GoogleBrailleCodes.entries.flatMap {
            listOfNotNull(it.tableId, it.contractedTableId)
        }
        assertEquals("方案表条目 109 条（91 基础 + 18 二级）", 109, ids.size)
        assertEquals("表 id 不能重复", ids.size, ids.toSet().size)
    }

    @Test
    fun everyCodeTableIsRegisteredExactlyOnce() {
        val rows = rows()
        val googleRows = rows.filter { it.id.startsWith(GoogleBrailleCodes.ID_PREFIX) }
        val expected = GoogleBrailleCodes.entries.flatMap {
            listOfNotNull(it.tableId, it.contractedTableId)
        }.toSet()
        assertEquals("XML 里的 google-* 条目数必须与 Kotlin 侧一致", expected.size, googleRows.size)
        assertEquals(
            "XML 与 Kotlin 的表 id 必须完全一致",
            expected,
            googleRows.map { it.id }.toSet(),
        )
        assertTrue("XML 里不能出现方案表之外的 google-* 孤儿条目",
            googleRows.all { it.id in expected })
    }

    @Test
    fun everyCodeTableMatchesItsCodeAttributes() {
        val byId = rows().associateBy { it.id }
        GoogleBrailleCodes.entries.forEach { entry ->
            val base = byId[entry.tableId]
                ?: error("方案 ${entry.key} 的基础表 ${entry.tableId} 不在清单里")
            assertEquals(
                "方案 ${entry.key} 的 locale 与表条目不一致",
                entry.localeTag.replace('-', '_'),
                base.locale,
            )
            assertEquals(
                "方案 ${entry.key} 的点数与表条目不一致",
                if (entry.eightDot) 8 else 6,
                base.dots,
            )
            if (!entry.eightDot) {
                assertEquals("六点基础表必须是 grade 1：${entry.tableId}", 1, base.grade)
            }
            entry.contractedTableId?.let { g2Id ->
                val g2 = byId[g2Id]
                    ?: error("方案 ${entry.key} 的二级表 $g2Id 不在清单里")
                assertEquals("二级表与基础表同 locale：$g2Id", base.locale, g2.locale)
                if (!entry.eightDot) {
                    assertEquals("六点二级表必须是 grade 2：$g2Id", 2, g2.grade)
                }
            }
        }
    }

    @Test
    fun everyCodeTableFileShipsInTheArchive() {
        val entries = archiveEntries()
        val files = rows()
            .filter { it.id.startsWith(GoogleBrailleCodes.ID_PREFIX) }
            .map { it.fileName }
            .distinct()
        val missing = files.filter { "liblouis/tables/$it" !in entries }
        assertTrue("登记了但没打进表包的文件：$missing", missing.isEmpty())
    }

    @Test
    fun everyCodeKeyIsARealGoogleCode() {
        // key 必须能在谷歌的 Code 枚举里找到，否则名字资源取不到、朗读为空。
        GoogleBrailleCodes.entries.forEach { entry ->
            val code = runCatching {
                Class.forName(
                    "com.google.android.accessibility.braille.common.translate.BrailleLanguages\$Code"
                ).getMethod("valueOf", String::class.java)
                    .invoke(null, entry.key)
            }.getOrNull()
            assertTrue("方案 key 不是谷歌 Code：${entry.key}", code != null)
        }
    }

    @Test
    fun contractedSwitchPicksTheSecondTableOfTheSameCode() {
        // 缩写开关只对「确实有二级表」的方案生效；旧表 id 一律原样返回。
        assertEquals(
            "google-en-us-ebae",
            GoogleBrailleCodes.resolveTableId("google-en-us-ebae", contracted = false),
        )
        assertEquals(
            "google-en-us-ebae-g2",
            GoogleBrailleCodes.resolveTableId("google-en-us-ebae", contracted = true),
        )
        assertEquals(
            "没有二级表的中文方案不能被缩写开关改写",
            "google-chinese-china-common",
            GoogleBrailleCodes.resolveTableId("google-chinese-china-common", contracted = true),
        )
        assertEquals(
            "旧表 id 与缩写开关无关，行为不能变",
            "zh-CN-g1",
            GoogleBrailleCodes.resolveTableId("zh-CN-g1", contracted = true),
        )
    }
    @Test
    fun uncoveredLegacyTablesAreListedAfterTheGoogleGroups() {
        val rows = rows()
        // zhcn-cbs-ext 是 2026-12-04 新增的独立扩展表，不属于老用户 braille_table 引用的旧表；
        // 单列检查它进没进清单，再从「旧表去向」的统计里排除，否则 81 条这杆秤会被新表带偏。
        assertEquals(
            "新增扩展表要在清单里",
            1,
            rows.count { it.id == "zhcn-cbs-ext" },
        )
        val legacy = rows.filterNot { it.id.startsWith(GoogleBrailleCodes.ID_PREFIX) || it.id == "zhcn-cbs-ext" }
        assertEquals("旧表条目 81 条", 81, legacy.size)
        val covered = legacy.filter { GoogleBrailleCodes.legacyEquivalent(it.id) != null }
        val extras = legacy.filter { GoogleBrailleCodes.legacyEquivalent(it.id) == null }
        assertEquals(
            "仍留在清单里、但归一到谷歌方案的旧表 28 条（文件名不同的包装表，删不得）",
            28,
            covered.size,
        )
        assertEquals(
            "谷歌没有等价方案的旧表 53 条（六点、八点、词级表都算），全部要能选到",
            53,
            extras.size,
        )
        assertEquals(
            "旧表要么迁移到谷歌方案、要么补进对应语言组，不能有第三种去向",
            legacy.size,
            covered.size + extras.size,
        )
        assertEquals(
            "53 条补充表必须全部进清单，不再按语言丢弃",
            53,
            extras.size,
        )
        val googleLanguages = GoogleBrailleCodes.entries
            .map { BrailleTableCatalog.groupLanguage(it.locale.language) }
            .toSet()
        val extraLanguages = extras
            .map { BrailleTableCatalog.groupLanguage(it.locale.substringBefore('_')) }
            .toSet()
        assertEquals("53 条补充表分布在 39 种语言上", 39, extraLanguages.size)
        assertTrue(
            "zh（含台湾）与 no 谷歌已有组，补充表要并进去而不是另起一组",
            extraLanguages.containsAll(listOf("zh", "no")),
        )
        assertTrue("zh/no 必须在谷歌语言集合里，才谈得上并入", googleLanguages.containsAll(listOf("zh", "no")))
    }

    @Test
    fun settingsPageContinuesTheGoogleGroupingWithTheUncoveredTables() {
        // 分组逻辑本身只管种子；「谷歌方案之外还要补旧表、并接着按语言补组」这一步
        // 在 Activity 里，改漏了就会出现「泰语在表包里、界面上选不到」。
        val activity = locate(
            "src/main/java/com/linxi/brailleback/compose/BrailleDisplayComposeActivity.kt"
        ).readText()
        assertTrue(
            "清单必须 = 谷歌方案 + 谷歌未收录的旧表",
            activity.contains("val seeds = googleSeeds + extraSeeds"),
        )
        assertTrue(
            "补进来的表要作为独立参数传给分组逻辑，才能排在谷歌组之后",
            activity.contains("extraSeeds,"),
        )
        assertTrue(
            "补充项要排除 google-* 方案表，否则同一张表出现两次",
            activity.contains("!GoogleBrailleCodes.isCodeTable(id)"),
        )
        assertTrue(
            "补充项要排除已迁移到谷歌方案的旧表",
            activity.contains("GoogleBrailleCodes.legacyEquivalent(id) == null"),
        )
        assertFalse(
            "不再按语言过滤：同一门语言的补充表要并进原组（中文 8 项、挪威语 2 项）",
            activity.contains("!in googleLanguages"),
        )
    }

    @Test
    fun legacyTableIdsMigrateToTheirExactEquivalent() {
        // 迁移只换 id 不换表：老用户存的 EBAE 一级表不能被换成 UEB。
        assertEquals("google-en-us-ebae", GoogleBrailleCodes.legacyEquivalent("en-US-g1"))
        assertEquals("google-en-us-ebae-g2", GoogleBrailleCodes.legacyEquivalent("en-US-g2"))
        assertEquals(
            "google-chinese-china-current-with-tones",
            GoogleBrailleCodes.legacyEquivalent("zh-CN-g1"),
        )
        assertEquals(
            "google-chinese-china-current-without-tones",
            GoogleBrailleCodes.legacyEquivalent("zh-CN-current"),
        )
        assertEquals(
            "google-chinese-china-common",
            GoogleBrailleCodes.legacyEquivalent("zh-CN-cbs"),
        )
        assertEquals(
            "google-chinese-china-two-cells",
            GoogleBrailleCodes.legacyEquivalent("zh-CN-g2"),
        )
        // 谷歌未收录的语言不对应任何方案：保持旧 id，归一逻辑会原样保留。
        assertNull(GoogleBrailleCodes.legacyEquivalent("th-g1"))
        assertNull(GoogleBrailleCodes.legacyEquivalent("lo-g1"))
    }
}