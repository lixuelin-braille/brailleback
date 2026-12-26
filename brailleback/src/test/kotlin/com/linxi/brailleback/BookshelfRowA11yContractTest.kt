/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架条目朗读去重契约（纯 JVM）。
 *
 * 真机书架反馈：《贝伦与露西恩：插图本》整条被读两遍。实测书架数据只有一条，
 * uiautomator 层级却同时给出父节点 content-desc（整句朗读文案）和两个子 TextView
 * 文字（书名、副行）。读屏会把合并节点里的 contentDescription 与 text 先后念一遍。
 * 约束：父节点仍只给 entry.description 一条；视觉书名/副行必须清掉自身文字语义。
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookshelfRowA11yContractTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/linxi/brailleback/$rel"),
            File("brailleback/src/main/java/com/linxi/brailleback/$rel"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("找不到源文件：$rel")
    }

    @Test
    fun `01 条目父节点只保留整句朗读文案`() {
        val screen = source("compose/BookshelfScreen.kt")
        val start = screen.indexOf("private fun BookRow(")
        assertTrue("找不到 BookRow", start >= 0)
        val row = screen.substring(start)
        assertTrue("整行仍需 mergeDescendants 合成一个节点", row.contains("semantics(mergeDescendants = true)"))
        assertTrue("整句朗读仍由 entry.description 提供", row.contains("contentDescription = entry.description"))
        assertTrue("多选状态仍走 stateDescription", row.contains("stateDescription = if (checked) selectedLabel else unselectedLabel"))
    }

    @Test
    fun `02 视觉书名和副行已清掉文字语义，不会再被合并播报第二遍`() {
        val screen = source("compose/BookshelfScreen.kt")
        val row = screen.substring(screen.indexOf("private fun BookRow("))
        val nameStart = row.indexOf("text = entry.name,")
        val metaStart = row.indexOf("text = entry.meta,")
        assertTrue("找不到书名著 Text", nameStart >= 0)
        assertTrue("找不到副行 Text", metaStart >= 0)
        val nameBlock = row.substring(nameStart, metaStart)
        val metaBlock = row.substring(metaStart)
        assertTrue("书名著 Text 需 clearAndSetSemantics {} 清掉文字语义",
            nameBlock.contains("Modifier.clearAndSetSemantics {}"))
        assertTrue("副行 Text 需 clearAndSetSemantics {} 清掉文字语义",
            metaBlock.contains("Modifier.clearAndSetSemantics {}"))
        assertEquals("只有两处视觉 Text 需要清语义", 2, Regex("""clearAndSetSemantics \{\}""").findAll(row).count())
        assertFalse("视觉子节点不应再挂 contentDescription", row.substring(nameStart).contains("contentDescription ="))
        assertTrue("clearAndSetSemantics 已导入", screen.contains("import androidx.compose.ui.semantics.clearAndSetSemantics"))
    }
}