/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 路由键与点 8 的落点。
 *
 * 守三件用户按下去就能听出来的事：
 * 1) 键表用 `ROUTE+127` 表示「激活当前项」，这个哨兵不能当成第 127 个字——
 *    旧实现取不到节点就播「命令失败」，摇杆中心按下去只听到失败；
 * 2) 界内位置仍然按点位找节点，不能因为顺手兜底就把精确路由也变成「激活当前焦点」；
 * 3) 没有输入框时按点 8，不能再落到末尾的「未知命令」。
 *
 * 前两件用纯逻辑覆盖；第三件依赖 Android 分支，用源码契约钉住接线顺序。
 */
class RouteTargetActivationTest {

    // ---------------------------------------------------------------- 纯逻辑

    @Test
    fun sentinelPositionFallsBackToCurrentItem() {
        // 20 方屏、10 个字：127 远超文本，必须视为「当前项」。
        assertTrue(RoutePositionPolicy.meansCurrentItem(RoutePositionPolicy.CURRENT_ITEM, 10))
        assertEquals(-1, RoutePositionPolicy.resolve(RoutePositionPolicy.CURRENT_ITEM, 10))
        // 40 方密集页也远不到 127 字，同样兜底。
        assertEquals(-1, RoutePositionPolicy.resolve(RoutePositionPolicy.CURRENT_ITEM, 40))
    }

    @Test
    fun firstPositionPastEndIsOutOfRange() {
        // 边界：最后一个合法下标是 length-1，length 本身已经越界。
        assertEquals(9, RoutePositionPolicy.resolve(9, 10))
        assertEquals(-1, RoutePositionPolicy.resolve(10, 10))
        assertEquals(-1, RoutePositionPolicy.resolve(11, 10))
    }

    @Test
    fun insidePositionKeepsWalkingToNode() {
        // 界内不能被兜底吞掉：精确路由是路由键的全部价值。
        assertEquals(0, RoutePositionPolicy.resolve(0, 10))
        assertEquals(33, RoutePositionPolicy.resolve(33, 40))
        assertFalse(RoutePositionPolicy.meansCurrentItem(33, 40))
    }

    @Test
    fun emptyScreenAlwaysMeansCurrentItem() {
        // 空屏时任何位置都不指向字，包括 0——否则 0 会去找一个不存在的节点。
        assertEquals(-1, RoutePositionPolicy.resolve(0, 0))
        assertEquals(-1, RoutePositionPolicy.resolve(RoutePositionPolicy.CURRENT_ITEM, 0))
        assertTrue(RoutePositionPolicy.meansCurrentItem(0, 0))
    }

    @Test
    fun negativePositionNeverBecomesValidIndex() {
        // 负数若被当成下标，getSpans(-1, -1) 会抛异常而不是返回空。
        assertEquals(-1, RoutePositionPolicy.resolve(-1, 10))
        assertEquals(-1, RoutePositionPolicy.resolve(-127, 10))
    }

    @Test
    fun sentinelMatchesKeyTableValue() {
        // 常量必须与硬件键表里实际写的 127 对齐，改一个不改另一个就会静默退化。
        assertEquals(127, RoutePositionPolicy.CURRENT_ITEM)
    }

    // ---------------------------------------------------------------- 源码契约

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    private val dir = "brailleback/src/main/java/com/linxi/brailleback/"

    private fun routeBranch(source: String, command: String): String {
        val start = source.indexOf("BrailleInputEvent.$command ->")
        assertTrue("$command 分支已不存在", start >= 0)
        val end = source.indexOf("BrailleInputEvent.CMD_", start + 1)
        return source.substring(start, if (end > start) end else source.length)
    }

    @Test
    fun routeAndLongPressRouteNormalizeBeforeLookup() {
        val source = projectFile(dir + "DefaultNavigationMode.kt").readText()
        for (command in listOf("CMD_ROUTE", "CMD_LONG_PRESS_ROUTE")) {
            val branch = routeBranch(source, command)
            assertTrue(
                "$command 未走 RoutePositionPolicy，越界位会退回「命令失败」",
                branch.contains("RoutePositionPolicy.resolve(event.argument, text.length)"))
            assertFalse(
                "$command 仍在用原始 argument 直接取节点",
                Regex("getAccessibilityNodeFromPosition\\(\\s*event\\.argument")
                    .containsMatchIn(branch))
            assertTrue(
                "$command 越界时未回到当前焦点",
                branch.contains("currentFocusedNode(false)"))
        }
    }

    @Test
    fun dot8FallbackSitsBeforeUnknownCommand() {
        val source = projectFile(dir + "BrailleBackServiceDispatcher.kt").readText()
        val dot8 = source.indexOf("event.argument == BrailleInputPolicy.DOT8")
        val unknown = source.indexOf("TYPE_UNKNOWN_COMMAND")
        assertTrue("点 8 兜底分支缺失", dot8 >= 0)
        assertTrue("点 8 兜底排在了「未知命令」之后，等于没接", dot8 < unknown)
        assertTrue(
            "点 8 兜底没有转成 CMD_ACTIVATE_CURRENT",
            source.substring(dot8, unknown).contains("CMD_ACTIVATE_CURRENT"))
    }
}
