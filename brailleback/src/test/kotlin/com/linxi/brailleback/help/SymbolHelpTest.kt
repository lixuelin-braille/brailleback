/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 两页「符号帮助」的契约（纯 JVM）：
 *
 * 1. 帮助内容必须**逐条**来自 MathTables / MusicTables —— 这里不逐字比对点位字符串，
 *    而是拿帮助里的点位去表里查，查不到就算失败；同时把「帮助条目数」和「表内条目数」
 *    对齐（音符 4 形 × 7 级 = 28、音组号 = octaveSigns.size、希腊字母 = 小写 + 大写），
 *    一旦有人手写第二份点位，这两条会立刻炸；
 * 2. 点位文案必须是数字点序（「点 一 四 五 六」）：不许出现盲文字符（U+2800..U+28FF），
 *    这是盲人用户的硬要求；
 * 3. 改名之后不许再有旧文案残留（「数学公式转盲文」「数学翻译」/ 对应的英文旧串）；
 * 4. 空分组不显示：非空分组的每一组都必须至少一行。
 */

package com.linxi.brailleback.help

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.linxi.brailleback.math.MathTables
import com.linxi.brailleback.music.MusicShape
import com.linxi.brailleback.music.MusicTables
import java.io.File

class SymbolHelpTest {

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private fun text(path: String) = projectFile(path).readText()

    private val base = "brailleback/"

    private fun groupOf(catalog: SymbolHelpCatalog, label: String): SymbolHelpGroup =
        catalog.groups.firstOrNull { it.label.startsWith(label) }
            ?: error("帮助里没有分组「$label」（现有：${catalog.groups.map { it.label }}）")

    // ------------------------------------------------------------ 乐谱：条目数与表一致

    @Test
    fun `乐谱音符是四形乘七级共二十八行且点位与表一致`() {
        val notes = groupOf(MusicSymbolHelp.catalog(), "音符")
        assertEquals("音符必须是四形 × 七级", 28, notes.rows.size)
        MusicShape.entries.forEach { shape ->
            (1..7).forEach { degree ->
                val expected = listOf(MusicTables.noteCells(shape, degree))
                val hit = notes.rows.filter { it.cells == expected }
                assertEquals("表里的 $shape 第 $degree 级必须恰好出现在帮助里一次", 1, hit.size)
            }
        }
    }

    @Test
    fun `乐谱其余分组条目数与表对齐`() {
        val catalog = MusicSymbolHelp.catalog()
        assertEquals(4, groupOf(catalog, "休止符").rows.size)
        assertEquals(MusicTables.octaveSigns.size, groupOf(catalog, "音组号").rows.size)
        assertEquals(2, groupOf(catalog, "附点").rows.size)
        assertEquals(5, groupOf(catalog, "升、降、还原").rows.size)
        assertEquals(6, groupOf(catalog, "小节线").rows.size)
        assertEquals(4, groupOf(catalog, "拍号").rows.size)
        assertEquals(2, groupOf(catalog, "调号").rows.size)
        assertEquals(3, groupOf(catalog, "连音线").rows.size)
        assertEquals(
            "连音符 = 起始 + 结束 + 三连音 + 表里的 loweredNumerals",
            3 + MusicTables.loweredNumerals.size,
            groupOf(catalog, "连音符").rows.size,
        )
        assertEquals(MusicTables.intervals.size, groupOf(catalog, "音程").rows.size)
    }

    // ------------------------------------------------------------ 数理化：条目数与表一致

    @Test
    fun `数理化希腊字母与弧号条目数与表一致`() {
        val catalog = MathSymbolHelp.catalog()
        assertEquals(
            MathTables.greekLower.size + MathTables.greekUpper.size,
            groupOf(catalog, "希腊字母").rows.size,
        )
        assertEquals("表里只有 U+2312 一个弧号", 1, groupOf(catalog, "弧号").rows.size)
    }

    @Test
    fun `数理化每一行点位都能在表里查到`() {
        val catalog = MathSymbolHelp.catalog()
        // 表里所有点位集合：符号裸点、结构、函数。
        val tableCells = buildSet {
            MathTables.symbols.values.forEach { add(it.cells) }
            MathTables.structures.values.forEach { add(it) }
            MathTables.functions.values.forEach { add(it) }
            MathTables.greekLower.values.forEach { add(listOf(it)) }
            MathTables.greekUpper.values.forEach { add(listOf(it)) }
        }
        catalog.nonEmptyGroups.forEach { group ->
            group.rows.forEach { row ->
                assertTrue(
                    "「${group.label}」里的 ${row.name} 点位不在表里：${row.dots}",
                    tableCells.contains(row.cells),
                )
            }
        }
    }

    // ------------------------------------------------------------ 点位文案格式（硬要求）

    @Test
    fun `所有帮助行的点位文案是数字点序且不含盲文字符`() {
        listOf(MathSymbolHelp.catalog(), MusicSymbolHelp.catalog()).forEach { catalog ->
            catalog.nonEmptyGroups.forEach { group ->
                group.rows.forEach { row ->
                    assertTrue(
                        "点位串必须是 1-6 或 空方：${group.label}/${row.name} = ${row.dots}",
                        DOTS_STRING.matches(row.dots),
                    )
                    // 读法只能是「点 一 二 三 …」这类中文点序，或「空方」。
                    assertTrue(
                        "读法必须是中文点序：${row.name} = ${row.read}",
                        POINTS_READING.matches(row.read),
                    )
                    assertFalse(
                        "读法不许混入盲文字符：${row.name} = ${row.read}",
                        row.read.any { it.code in 0x2800..0x28FF },
                    )
                }
            }
        }
    }

    @Test
    fun `点序转换覆盖单方与多方`() {
        // dot1 + dot4 + dot5 + dot6，即位掩码 0b111001。
        val oneFive = intArrayOf(0b111001)
        assertEquals("1-4-5-6", SymbolHelpFormat.dotsOf(listOf(oneFive)))
        assertEquals("点 一 四 五 六", SymbolHelpFormat.pointsText(listOf(oneFive)))
        assertEquals("空方", SymbolHelpFormat.pointsText(listOf(intArrayOf(0))))
        // dot2 + dot6（掩码 0b100010），然后是一方只有 dot6。
        assertEquals(
            "点 二 六，点 六",
            SymbolHelpFormat.pointsText(listOf(intArrayOf(0b100010), intArrayOf(0b100000))),
        )
        // 第 7/8 点必须拒绝（8 点表不进这张 6 点帮助）。
        var failed = false
        try {
            SymbolHelpFormat.dotsOf(listOf(intArrayOf(0b1000000)))
        } catch (e: IllegalArgumentException) {
            failed = true
        }
        assertTrue("带第 7 点的掩码必须报错", failed)
    }

    // ------------------------------------------------------------ 空分组不显示

    @Test
    fun `非空分组没有空组`() {
        listOf(MathSymbolHelp.catalog(), MusicSymbolHelp.catalog()).forEach { catalog ->
            assertTrue("帮助页至少要有一组", catalog.nonEmptyGroups.isNotEmpty())
            catalog.nonEmptyGroups.forEach { group ->
                assertTrue("分组「${group.label}」是空的，不该显示", group.rows.isNotEmpty())
            }
            assertEquals(
                "rowCount 必须是各非空组的行数之和",
                catalog.nonEmptyGroups.sumOf { it.rows.size },
                catalog.rowCount,
            )
        }
    }

    // ------------------------------------------------------------ 改名无残留

    @Test
    fun `改名后没有旧文案残留`() {
        // 只看字符串值：XML 注释里保留的「原名叫什么」是给维护者看的，读屏用户听不到。
        val sources = listOf(
            "src/main/res/values/strings.xml",
            "src/main/res/values/strings_math_ext.xml",
            "src/main/res/values/strings_music_help.xml",
            "src/main/res/values-zh-rCN/strings.xml",
            "src/main/res/values-zh-rCN/strings_math_ext.xml",
            "src/main/res/values-zh-rCN/strings_music_help.xml",
        ).joinToString("\n") { XML_COMMENT.replace(text(base + it), "") }
        listOf("数学公式转盲文", "数学翻译", "Math formula to braille").forEach { old ->
            assertFalse("旧文案还在：$old", sources.contains(old))
        }
        // 新名字必须到位，否则会出现「改名只改了一半」。
        assertTrue("中文标题必须是「数理化翻译」", sources.contains(">数理化翻译<"))
        assertTrue("英文标题必须已改", sources.contains(">Math and science to braille<"))
    }

    private companion object {
        /** XML 注释块：改名测试只看值，注释里的历史说明不算残留。 */
        val XML_COMMENT = Regex("""<!--[\s\S]*?-->""")

        /** 点位串：`1-4-5-6`、`1-2-6、1-3`、`空方`。 */
        val DOTS_STRING = Regex("""空方|[1-6](?:-[1-6])*(?:、空方|、[1-6](?:-[1-6])*)*""")

        /** 读法：`点 一 四 五 六`、`点 一 二 六，点 一 三`、空方。 */
        val POINTS_READING = Regex(
            """空方|点(?: [一二三四五六])+(?:，点(?: [一二三四五六])+)*"""
        )
    }
}
