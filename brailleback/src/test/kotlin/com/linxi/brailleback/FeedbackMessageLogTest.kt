/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「最近的提示」环形缓冲。
 *
 * 这个功能存在的理由很具体：点显器的反馈大多是**耳标**，连接掉了、命令失败、
 * 切了六点/八点，都只响一声。用户当时在摸读，没抓住那声提示，事后没有任何
 * 复查手段。这里锁的是「事后能听懂刚才发生了什么」这件事。
 *
 * 三条口径值得单独钉死：相邻重复要合并（连按三下边界不能读三句一模一样的话）、
 * 非相邻不能合并（中间发生过别的事就不是同一件）、满了丢最旧（这是回看窗口不是日志）。
 */
class FeedbackMessageLogTest {

    private fun log(capacity: Int = FeedbackMessageLog.DEFAULT_CAPACITY) =
        FeedbackMessageLog(capacity)

    private fun FeedbackMessageLog.texts(): List<String> = recent().map { it.text }

    // ------------------------------------------------------------ 合并规则

    @Test
    fun adjacentRepeatsCollapseIntoOneEntry() {
        val log = log()
        repeat(3) { log.record("命令失败") }
        assertEquals(1, log.size)
        assertEquals(1, log.recent().size)
        assertEquals(3, log.recent().single().repeat)
    }

    @Test
    fun nonAdjacentRepeatsStaySeparate() {
        val log = log()
        log.record("命令失败")
        log.record("点显器已连接")
        log.record("命令失败")
        assertEquals(listOf("命令失败", "点显器已连接", "命令失败"), log.texts())
        assertEquals(1, log.recent().last().repeat)
    }

    @Test
    fun repeatCountSurvivesBeingRead() {
        // recent() 是快照，不能把内部状态改掉（读一次就把次数清掉会丢信息）。
        val log = log()
        repeat(2) { log.record("未知命令") }
        log.recent()
        log.recent()
        log.record("未知命令")
        assertEquals(3, log.recent().single().repeat)
    }

    // ------------------------------------------------------------ 容量与顺序

    @Test
    fun orderIsOldestToNewest() {
        val log = log()
        listOf("一", "二", "三").forEach { log.record(it) }
        assertEquals(listOf("一", "二", "三"), log.texts())
    }

    @Test
    fun overflowDropsOldest() {
        val log = log(capacity = 3)
        listOf("一", "二", "三", "四").forEach { log.record(it) }
        assertEquals(listOf("二", "三", "四"), log.texts())
        assertEquals(3, log.size)
    }

    @Test
    fun recentTakesTheLatestNotTheFirst() {
        // 「最近 N 条」若取成最早的 N 条，用户回看到的永远是刚开机那几条。
        val log = log()
        listOf("一", "二", "三", "四", "五").forEach { log.record(it) }
        assertEquals(listOf("三", "四", "五"), log.recent(3).map { it.text })
    }

    @Test
    fun blankTextIsIgnored() {
        // 资源缺失时 getString 会拿到空串，空条目会读成「1，；2，命令失败」。
        val log = log()
        log.record("")
        log.record("   ")
        assertEquals(0, log.size)
    }

    // ------------------------------------------------------------ 朗读文案

    @Test
    fun emptyHistoryReadsAsWholeSentence() {
        val log = log()
        assertEquals("暂无消息", log.format(8, "最近 %1\$d 条消息：", "暂无消息"))
    }

    @Test
    fun formatCountsEntriesAndMarksRepeats() {
        val log = log()
        log.record("点显器已连接")
        repeat(3) { log.record("命令失败") }
        assertEquals(
            "最近 2 条消息：点显器已连接；命令失败（3 次）",
            log.format(8, "最近 %1\$d 条消息：", "暂无消息")
        )
    }

    @Test
    fun formatRespectsLimit() {
        val log = log()
        listOf("一", "二", "三").forEach { log.record(it) }
        assertEquals("最近 2 条消息：二；三", log.format(2, "最近 %1\$d 条消息：", "暂无消息"))
    }

    @Test
    fun nonPositiveLimitYieldsEmpty() {
        val log = log()
        log.record("一")
        assertTrue(log.recent(0).isEmpty())
        assertTrue(log.recent(-1).isEmpty())
    }

    // ------------------------------------------------------------ 接线契约

    private fun projectFile(path: String): File {
        val candidates = listOf(File(path), File("..", path), File("../..", path))
        return candidates.firstOrNull { it.isFile }
            ?: error("找不到 $path（cwd=${System.getProperty("user.dir")}）")
    }

    @Test
    fun commandHasConsumerAndRegisteredName() {
        // 命令码存在但没人收，是这件事最初的样子：按键被当未知命令吞掉。
        val dispatcher = projectFile(
            "brailleback/src/main/java/com/linxi/brailleback/BrailleBackServiceDispatcher.kt"
        ).readText()
        assertTrue(
            "CMD_SHOW_POPUP_MESSAGE_HISTORY 仍然没有消费者",
            dispatcher.contains("CMD_SHOW_POPUP_MESSAGE_HISTORY"))

        // 不登记名字就解析不出来，自定义键位里选了它也是空转。
        val client = projectFile(
            "client/src/main/java/com/googlecode/eyesfree/braille/display/BrailleInputEvent.kt"
        ).readText()
        assertTrue(
            "CMD_NAMES 未登记 CMD_SHOW_POPUP_MESSAGE_HISTORY",
            client.contains(
                "CMD_NAMES.append(CMD_SHOW_POPUP_MESSAGE_HISTORY, " +
                    "\"CMD_SHOW_POPUP_MESSAGE_HISTORY\")"))
    }

    @Test
    fun everyFeedbackTypeWithMessageHasResource() {
        // 类型号与文案数组必须同大小、按下标赋值；错位会让「已连接」念成「命令失败」。
        val source = projectFile(
            "brailleback/src/main/java/com/linxi/brailleback/FeedbackManager.kt"
        ).readText()
        assertTrue(
            "TYPE_TO_MESSAGE_RES 必须按 TYPE_TO_EVENT.size 建数组",
            source.contains("IntArray(TYPE_TO_EVENT.size)"))
        for (type in listOf(
            "TYPE_DISPLAY_CONNECTED",
            "TYPE_DISPLAY_DISCONNECTED",
            "TYPE_COMMAND_FAILED",
            "TYPE_UNKNOWN_COMMAND",
            "TYPE_GRADE_6_DOT",
            "TYPE_GRADE_8_DOT"
        )) {
            assertTrue(
                "$type 没有对应文案，历史里会是一条空白",
                source.contains("this[$type] = R.string.feedback_msg_"))
        }
    }
}
