/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

/**
 * 「最近的提示」环形缓冲。
 *
 * 为什么需要它：点显器上的反馈大多是**耳标**（earcon），响一声就过去了。连接掉了、
 * 命令失败、切了六点/八点，用户当场只听到一个提示音，事后完全无法复查——这正是
 * TalkBack 那条 `space+1,3,4,5,7,8`「显示近期消息」解决的问题。本项目的
 * `CMD_SHOW_POPUP_MESSAGE_HISTORY` 早就存在命令码，但**零消费者**，键从硬件一路
 * 走到 Java 层后被当未知命令吞掉。
 *
 * 设计取舍：
 * - **相邻重复合并**。用户在边界上连按三下，会连着响三次「命令失败」；历史上写三行
 *   一模一样的话，听感上等于只说了三遍废话。合并成一条并记次数，信息量更大。
 *   只合并**相邻**的：中间夹了别的消息就不能算同一件事。
 * - **只存文案，不存时间**。时间戳会让朗读变成「0 分 3 秒前…」，而这层没有可靠的
 *   时钟（单测里也不好钉）。「最近 N 条」本身已经表达了时间范围。
 * - **容量固定、满了丢最旧**。这是一个提示回看窗口，不是日志系统；真正的日志有
 *   `RollingFileLog`。
 *
 * 纯逻辑、零 Android 依赖，文案由调用方传入（本地化留在资源层）。
 */
internal class FeedbackMessageLog(
    private val capacity: Int = DEFAULT_CAPACITY,
) {

    /** 一条历史：[repeat] 表示这条文案连续出现过几次（1 表示没有重复）。 */
    data class Entry(val text: String, val repeat: Int = 1)

    private val entries = ArrayDeque<Entry>()

    /** 记录一条提示文案。空白文案（资源缺失取到空串）直接丢弃。 */
    fun record(text: String) {
        if (text.isBlank()) {
            return
        }
        val last = entries.lastOrNull()
        if (last != null && last.text == text) {
            entries.removeLast()
            entries.addLast(Entry(text, last.repeat + 1))
            return
        }
        entries.addLast(Entry(text))
        while (entries.size > capacity) {
            entries.removeFirst()
        }
    }

    /** 最近 [limit] 条（已合并相邻重复），从旧到新。 */
    fun recent(limit: Int = DEFAULT_LIST_SIZE): List<Entry> {
        if (limit <= 0) {
            return emptyList()
        }
        return entries.toList().takeLast(limit)
    }

    /** 当前保留的条目数（合并后的条数，不是累计次数）。 */
    val size: Int
        get() = entries.size

    fun clear() {
        entries.clear()
    }

    /**
     * 拼成一句可直接朗读的话。
     *
     * @param limit 最多几条
     * @param prefixFormat 带 `%1$d` 的前缀（条数），由资源层提供
     * @param emptyText 无消息时的整句
     */
    fun format(limit: Int, prefixFormat: String, emptyText: String): String {
        val shown = recent(limit)
        if (shown.isEmpty()) {
            return emptyText
        }
        val body = shown.joinToString(SEPARATOR) { entry ->
            if (entry.repeat > 1) "${entry.text}$REPEAT_OPEN${entry.repeat}$REPEAT_CLOSE"
            else entry.text
        }
        return prefixFormat.replace(COUNT_PLACEHOLDER, shown.size.toString()) + body
    }

    companion object {
        /** 保留条数：够回看一次操作失误，又不会把内存当日志用。 */
        const val DEFAULT_CAPACITY = 16

        /** 一次朗读的条数：再多读屏会念成一段听不完的长句。 */
        const val DEFAULT_LIST_SIZE = 8

        /** 条目分隔符：中英都用分号，不引入语言差异。 */
        const val SEPARATOR = "；"

        const val REPEAT_OPEN = "（"
        const val REPEAT_CLOSE = " 次）"

        private const val COUNT_PLACEHOLDER = "%1\$d"
    }
}
