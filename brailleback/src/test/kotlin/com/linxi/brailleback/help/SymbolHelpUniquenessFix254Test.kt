package com.linxi.brailleback.help

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * 254 审查 05-08：符号帮助去重。
 * - 不存在的 U+2313 死映射必须删除；
 * - U+2312 弧号只归「弧号」一组，不在「几何与形状」重复出现；
 * - 锁定唯一性：每个来源字符在整页帮助里至多出现一次。
 */
class SymbolHelpUniquenessFix254Test {

    @Test
    fun `不存在的 U+2313 不再出现在帮助里`() {
        val catalog = MathSymbolHelp.catalog()
        catalog.nonEmptyGroups.forEach { group ->
            group.rows.forEach { row ->
                assertFalse("2313 死映射残留于「${group.label}」", row.sourceChar == '\u2313')
                assertFalse("名称里仍含 2313 残留", row.name.contains("2313"))
            }
        }
    }

    @Test
    fun `U+2312 弧号只在弧号组出现一次`() {
        val catalog = MathSymbolHelp.catalog()
        val occurrences = catalog.nonEmptyGroups.flatMap { group ->
            group.rows.filter { it.sourceChar == '\u2312' }.map { group.label }
        }
        assertEquals("弧号 ⌒ 只能出现在一个分组", 1, occurrences.size)
        assertEquals("弧号 ⌒ 应归在「弧号」组", "弧号", occurrences.first())
    }

    @Test
    fun `几何与形状组不再重复弧号`() {
        val catalog = MathSymbolHelp.catalog()
        val shape = catalog.groups.firstOrNull { it.label.startsWith("几何与形状") }
        requireNotNull(shape)
        assertFalse(shape.rows.any { it.sourceChar == '\u2312' })
    }

    @Test
    fun `每个来源字符在整页帮助里至多出现一次`() {
        val catalog = MathSymbolHelp.catalog()
        val seen = mutableMapOf<Char, String>()
        catalog.nonEmptyGroups.forEach { group ->
            group.rows.forEach { row ->
                val ch = row.sourceChar ?: return@forEach
                val previous = seen[ch]
                assertEquals(
                    "字符 '$ch' 重复出现在「$previous」与「${group.label}」",
                    null,
                    previous,
                )
                seen[ch] = group.label
            }
        }
    }
}
