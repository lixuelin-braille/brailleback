/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 运动模式默认关闭的接线契约。
 *
 * 行为本身在 [com.linxi.brailleback.compose.SoundBehaviorLogic] 的单测里锁死了；
 * 这里只钉住在哪里调用 `applyMotionModeDefault`：点显器的连接回调可能早于
 * `displayManager` 建好（那时只能跳过），因此初始化链路结束时必须再补一次，
 * 否则旧版按 USB 推导写入的 `true` 会留在设置里显示「开」而运行时不生效。
 */
class MotionModeDefaultWiringContractTest {

    private fun projectFile(rel: String): File {
        val candidates = listOf(File(rel), File("..", rel), File("../..", rel))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $rel（cwd=${System.getProperty("user.dir")}）")
    }

    private fun src(name: String) =
        projectFile("brailleback/src/main/java/com/linxi/brailleback/$name").readText()

    private fun body(source: String, head: String): String {
        val start = source.indexOf(head)
        assert(start >= 0) { "找不到 $head" }
        val open = source.indexOf('{', start)
        var depth = 0
        for (i in open until source.length) {
            when (source[i]) {
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) return source.substring(start, i + 1)
                }
            }
        }
        error("$head 大括号不配对")
    }

    @Test
    fun `初始化链路结束时补一次运动模式默认值`() {
        val init = body(src("BrailleBackServiceAssembler.kt"),
            "fun BrailleBackService.initializeDependencies()")
        assertTrue("装配完点显器后必须补调一次",
            init.contains("applyMotionModeDefault(SettingsStore.get(this))"))
        assertTrue("补调必须在 initializeDisplayManager 之后，否则 displayManager 还是空",
            init.indexOf("initializeDisplayManager()") <
                init.indexOf("applyMotionModeDefault(SettingsStore.get(this))"))
    }

    @Test
    fun `默认值解析与写回都在 applyMotionModeDefault 里`() {
        val service = src("BrailleBackService.kt")
        val apply = body(service, "internal fun applyMotionModeDefault(prefs: SharedPreferences)")
        assertTrue(apply.contains("SoundBehaviorLogic.resolveMotionMode(explicit, stored)"))
        assertTrue("未显式拨过的旧 true 要写回 false",
            apply.contains("prefs.edit().putBoolean(motionKey, false).apply()"))
        assertTrue(apply.contains("displayManager?.setMotionMode(value)"))
        assertTrue("点显器连上时也要走同一套归一化",
            body(service, "override fun onConnectionStateChanged(state: Int)")
                .contains("applyMotionModeDefault(SettingsStore.get(this))"))
    }
}
