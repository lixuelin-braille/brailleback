/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架多选批量操作栏移到底部的布局契约（纯 JVM，不跑模拟器）。
 *
 * 约束：只调位置，不动操作项与功能；栏必须挂在 Scaffold.bottomBar，
 * 列表顶部不再插入那四个批量按钮，且四个回调与文案顺序保持原样。
 */

package com.linxi.brailleback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BookshelfBatchBarLayoutTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/linxi/brailleback/$rel"),
            File("brailleback/src/main/java/com/linxi/brailleback/$rel"),
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("找不到源文件：$rel")
    }

    private fun slice(text: String, startMarker: String, endMarker: String): String {
        val start = text.indexOf(startMarker)
        assertTrue("找不到起点标记：$startMarker", start >= 0)
        val end = text.indexOf(endMarker, start + startMarker.length)
        assertTrue("找不到终点标记：$endMarker", end > start)
        return text.substring(start, end)
    }

    @Test
    fun `01 多选批量栏挂在 Scaffold 底部而不是列表顶部`() {
        val screen = source("compose/BookshelfScreen.kt")
        val bottomBar = slice(screen, "bottomBar = {", "},")
        assertTrue("bottomBar 内应仅在多选时显示批量栏", bottomBar.contains("if (selecting)"))
        assertTrue("bottomBar 应调用 BatchBottomBar", bottomBar.contains("BatchBottomBar(labels.batch, actions)"))

        val items = slice(screen, "private fun LazyListScope.shelfItems(", "private fun ShelfDialogs(")
        assertFalse("列表顶部不应再有 batch-all", items.contains("\"batch-all\""))
        assertFalse("列表顶部不应再有 batch-start", items.contains("\"batch-start\""))
        assertFalse("列表顶部不应再有 batch-more", items.contains("\"batch-more\""))
        assertFalse("列表顶部不应再有 batch-exit", items.contains("\"batch-exit\""))
    }

    @Test
    fun `02 底部批量栏保留原有四项操作与顺序`() {
        val screen = source("compose/BookshelfScreen.kt")
        val bar = slice(screen, "private fun BatchBottomBar(", "private fun RowScope.BatchBarButton(")
        val order = listOf(
            "onBatchSelectAll" to "batch.selectAll",
            "onBatchStart" to "batch.start",
            "onBatchMore" to "batch.more",
            "onBatchExit" to "batch.exit",
        )
        var last = -1
        order.forEach { (callback, label) ->
            val pos = bar.indexOf(callback)
            assertTrue("底部批量栏缺少回调 $callback", pos >= 0)
            assertTrue("底部批量栏缺少文案 $label", bar.contains(label))
            assertTrue("批量栏操作顺序应保持 全选→导出→更多→退出：$callback", pos > last)
            last = pos
        }
        // 「更多操作」常驻，不应按选中数显隐。
        assertFalse("批量栏不应再显示旧版已选数量格式", bar.contains("batch.start.format"))
    }
}