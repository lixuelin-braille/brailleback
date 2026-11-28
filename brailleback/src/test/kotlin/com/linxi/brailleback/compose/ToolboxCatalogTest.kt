/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 工具 Tab 的目录契约（纯 JVM，无 Android 依赖）：
 *
 * 1. [ToolboxTool] 恰好三条，顺序固定为「图片转点显 → 数学公式转盲文 → 触觉图导出」，
 *    这是读屏用户的常用顺序，不许按字母或笔画重排；
 * 2. [HomeTab] 的序号固定为 READING、SETTINGS、TOOLBOX——TOOLBOX 必须追加在末尾。
 *    `fromOrdinal` 按序号还原 Tab，一旦有人把 TOOLBOX 插到中间，老用户进程恢复
 *    就会静默落到错的 Tab，所以这条不变量必须由单测钉死；
 * 3. 默认 Tab 仍是设置（用户 2026-11-26 要求进主屏落设置）；
 * 4. `fromOrdinal` 对合法序号正确、越界回落到默认 Tab。
 */

package com.linxi.brailleback.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ToolboxCatalogTest {

    @Test
    fun `工具清单恰好三项且顺序固定`() {
        assertEquals(
            "工具清单只能有这几个入口",
            listOf(ToolboxTool.STRIP, ToolboxTool.MATH, ToolboxTool.EXPORT),
            ToolboxTool.entries.toList(),
        )
    }

    @Test
    fun `主屏 Tab 顺序固定为阅读 设置 工具`() {
        assertEquals(
            "TOOLBOX 必须追加在枚举末尾；插到中间会改掉已有 Tab 的 ordinal，" +
                "进程恢复时按序号还原就会落到错的 Tab",
            listOf(HomeTab.READING, HomeTab.SETTINGS, HomeTab.TOOLBOX),
            HomeTab.entries.toList(),
        )
    }

    @Test
    fun `默认 Tab 仍是设置`() {
        assertEquals("进入主屏仍默认落到设置档", HomeTab.SETTINGS, HomeTab.DEFAULT)
    }

    @Test
    fun `按序号还原 Tab 且越界回落默认`() {
        assertEquals(HomeTab.READING, HomeTab.fromOrdinal(0))
        assertEquals(HomeTab.SETTINGS, HomeTab.fromOrdinal(1))
        assertEquals(HomeTab.TOOLBOX, HomeTab.fromOrdinal(2))

        // 越界（旧版本多存了一位、或存量脏数据）一律回落默认，不抛异常。
        assertEquals(HomeTab.DEFAULT, HomeTab.fromOrdinal(3))
        assertEquals(HomeTab.DEFAULT, HomeTab.fromOrdinal(-1))
    }

    @Test
    fun `工具列表不对实验开关做门控`() {
        // 用户 2026-11-28 明确要求把「触觉图导出」（代码里仍挂着 TactileExperiment
        // 实验开关、默认关）收进工具箱，所以列表必须无条件铺出三条：
        // 一旦有人补一道 isEnabled() 判断，用户会突然少一行而读屏不会给任何解释。
        val screen = listOf(
            File("brailleback/src/main/java/com/linxi/brailleback/compose/ToolboxScreen.kt"),
            File("../brailleback/src/main/java/com/linxi/brailleback/compose/ToolboxScreen.kt"),
            File("../../brailleback/src/main/java/com/linxi/brailleback/compose/ToolboxScreen.kt"),
        ).firstOrNull { it.isFile } ?: error("找不到 ToolboxScreen.kt")

        val source = screen.readText()
        assertEquals(
            "工具 Tab 不得按实验开关过滤行",
            false,
            source.contains("isEnabled("),
        )
        assertTrue(
            "三条工具必须整体铺出",
            source.contains("ToolboxTool.entries.forEach"),
        )
    }
}
