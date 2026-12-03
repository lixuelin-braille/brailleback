/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 提示闪现（[DisplayMessageFlash]）的两层验证。
 *
 * 行为层用虚拟时间：显示、让位、超时还原、新提示顶替旧提示，这些在真机上要
 * 「盯着点显器数两秒」，这里直接推进时钟断言次数与顺序。
 *
 * 接线层是源码契约：[DisplayManager] 与 [FeedbackManager] 都离不开 Android 运行时，
 * 单测里建不起来，所以钉住「谁调谁、先后如何」——正是这些位置决定提示能不能留下来。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DisplayMessageFlashTest {

    /** 文案 → 点位：每个字符占一方，点位 = 字符码。够用来断言「画的是哪句、裁到多宽」。 */
    private fun cellsOf(text: String) = ByteArray(text.length) { text[it].code.toByte() }

    private class Recorder {
        var painted = mutableListOf<ByteArray>()
        var restores = 0
    }

    private fun build(scope: kotlinx.coroutines.CoroutineScope, rec: Recorder, width: Int = 20,
                      translate: (String) -> ByteArray? = { cellsOf(it) }) =
        DisplayMessageFlash(
            scope, { width }, translate,
            { cells -> rec.painted.add(cells) },
            { rec.restores += 1 })

    // ---- 行为 ----

    @Test
    fun `空白文案不闪也不画`() = runTest {
        val rec = Recorder()
        assertFalse(build(backgroundScope, rec).show("   "))
        runCurrent()
        advanceTimeBy(5_000)
        assertTrue(rec.painted.isEmpty())
        assertEquals(0, rec.restores)
    }

    @Test
    fun `画出翻译结果并在到时后还原一次`() = runTest {
        val rec = Recorder()
        val flash = build(backgroundScope, rec)
        assertTrue(flash.show("  已复制 "))
        runCurrent()
        assertArrayEquals(cellsOf("已复制"), rec.painted.single())
        assertTrue(flash.isActive)
        assertNotNull(flash.overlay())

        advanceTimeBy(DisplayMessageFlash.FLASH_MILLIS - 1)
        assertEquals("到时之前不该还原", 0, rec.restores)
        assertTrue(flash.isActive)

        // 多推 1ms：advanceTimeBy 只执行「严格早于」目标时刻的任务。
        advanceTimeBy(2)
        assertEquals("到时还原正文", 1, rec.restores)
        assertFalse(flash.isActive)
        assertNull(flash.overlay())

        advanceTimeBy(60_000)
        assertEquals("还原不是周期性的", 1, rec.restores)
    }

    @Test
    fun `超宽的提示截到屏宽`() {
        assertArrayEquals(cellsOf("abc"), DisplayMessageFlash.fitToWidth(cellsOf("abcdef"), 3))
        assertArrayEquals(cellsOf("abc"), DisplayMessageFlash.fitToWidth(cellsOf("abc"), 3))
        assertNull("翻不出来就不画", DisplayMessageFlash.fitToWidth(null, 20))
        assertNull("没有点位就不画", DisplayMessageFlash.fitToWidth(ByteArray(0), 20))
        assertNull("屏宽未知就不画", DisplayMessageFlash.fitToWidth(cellsOf("a"), 0))
    }

    @Test
    fun `翻译失败不进入闪现`() = runTest {
        val rec = Recorder()
        val flash = build(backgroundScope, rec, translate = { null })
        assertTrue("受理与画得出来是两回事", flash.show("已复制"))
        runCurrent()
        assertFalse(flash.isActive)
        assertTrue(rec.painted.isEmpty())
        assertEquals(0, rec.restores)
        advanceTimeBy(5_000)
        assertEquals(0, rec.restores)
    }

    @Test
    fun `翻译失败顶替了正在闪的提示时把正文画回来`() = runTest {
        val rec = Recorder()
        var translateOk = true
        val flash = build(backgroundScope, rec, translate = { if (translateOk) cellsOf(it) else null })
        flash.show("已复制")
        runCurrent()
        advanceTimeBy(500)
        translateOk = false
        flash.show("已粘贴")
        runCurrent()
        assertFalse("旧提示已被撤下", flash.isActive)
        assertEquals("屏上要回到正文而不是停在旧提示", 1, rec.restores)
        advanceTimeBy(5_000)
        assertEquals("旧计时已作废，不能还原第二次", 1, rec.restores)
    }

    @Test
    fun `新提示顶替旧提示且重新计时`() = runTest {
        val rec = Recorder()
        val flash = build(backgroundScope, rec)
        flash.show("已复制")
        runCurrent()
        advanceTimeBy(1_500)
        flash.show("已剪切")
        runCurrent()
        advanceTimeBy(1_000)
        assertEquals("旧提示的到时时刻不能把新提示一起收掉", 0, rec.restores)
        assertArrayEquals(cellsOf("已剪切"), rec.painted.last())
        assertTrue(flash.isActive)

        advanceTimeBy(1_001)
        assertEquals(1, rec.restores)
        assertFalse(flash.isActive)
    }

    @Test
    fun `按键收起提示且不再到时还原`() = runTest {
        val rec = Recorder()
        val flash = build(backgroundScope, rec)
        assertFalse("没有提示时按键不被吞", flash.dismissIfActive())

        flash.show("已复制")
        runCurrent()
        advanceTimeBy(200)
        assertTrue("有提示时这一下归提示", flash.dismissIfActive())
        assertEquals("立刻回到正文", 1, rec.restores)
        assertNull(flash.overlay())

        advanceTimeBy(10_000)
        assertEquals(1, rec.restores)
        assertFalse(flash.dismissIfActive())
    }

    // ---- 接线 ----

    private fun projectFile(rel: String): File {
        val candidates = listOf(File(rel), File("..", rel), File("../..", rel))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $rel（cwd=${System.getProperty("user.dir")}）")
    }

    private fun src(name: String) =
        projectFile("brailleback/src/main/java/com/linxi/brailleback/$name").readText()

    private fun body(source: String, head: String): String {
        val start = source.indexOf(head)
        assertTrue("找不到 $head", start >= 0)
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
        throw AssertionError("$head 的花括号没有闭合")
    }

    @Test
    fun `刷新期间提示压住正文且不转正正文指纹`() {
        val refresh = body(src("DisplayManager.kt"), "private fun doRefresh()")
        val overlayAt = refresh.indexOf("messageFlash.overlay()")
        assertTrue("刷新必须先看有没有提示在闪", overlayAt >= 0)
        val commitAt = refresh.indexOf("refreshGate.onDelivered(")
        assertTrue("提示分支必须转正之前返回，否则正文指纹会凭空转正、提示结束后不补发",
            overlayAt < commitAt)
        val overlayBlock = refresh.substring(overlayAt, commitAt)
        assertTrue("提示分支里必须提前返回", overlayBlock.contains("return"))
        assertFalse("提示分支不许把正文指纹转正", overlayBlock.contains("onDelivered"))
    }

    @Test
    fun `路由键在提示期间只用来收起提示`() {
        val input = body(src("DisplayManager.kt"), "override fun onInputEvent(")
        val dismissAt = input.indexOf("messageFlash.dismissIfActive()")
        assertTrue("任何按键都要让提示让位", dismissAt >= 0)
        val dispatchAt = input.indexOf("applyCustomKeyMap(event)")
        assertTrue("收起必须发生在分发之前", dismissAt in 0 until dispatchAt)
        val swallow = input.substring(dismissAt, dispatchAt)
        assertTrue("被吞的只能是有屏上位置的命令", swallow.contains("ARGUMENT_POSITION"))
        assertTrue("吞掉的那一下必须直接返回", swallow.contains("return"))
    }

    @Test
    fun `提示用当前盲文表翻译且只画屏宽以内`() {
        val manager = src("DisplayManager.kt")
        assertTrue(manager.contains("DisplayMessageFlash("))
        assertTrue(manager.contains("{ getNumTextCells() }"))
        assertTrue("翻译必须用用户当前选的表",
            manager.contains("translatorManager.getTranslator()?.translate("))
    }

    @Test
    fun `暂停与独占期间不闪`() {
        val show = body(src("DisplayManager.kt"), "fun showMessage(")
        assertTrue(show.contains("!state.connected || state.frozen || hostOwned"))
    }

    @Test
    fun `公告同时上点显器且任一通道受理即算成功`() {
        val feedback = src("FeedbackManager.kt")
        val announce = body(feedback, "fun announce(text: CharSequence?)")
        assertTrue(announce.contains("displayAnnouncer?.invoke(text)"))
        assertTrue("没有读屏时点显器受理也算成功",
            announce.contains("announceForSpeech(text) || shownOnDisplay"))
        assertTrue("空白公告什么都不做", announce.contains("text.isNullOrEmpty()"))

        val assembler = src("BrailleBackServiceAssembler.kt")
        assertTrue("装配时必须把点显器通道接到公告上",
            assembler.contains("displayAnnouncer = { text -> displayManager?.showMessage(text) == true }"))
    }
}
