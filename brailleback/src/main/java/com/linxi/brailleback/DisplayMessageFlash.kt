/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 提示闪现：把一句提示文案翻译成盲文，整屏短暂顶替正文，然后自动回来。
 *
 * 解决的问题：「已复制」「已全选」「当前没有可编辑的文本框」这类结果，以前只走读屏
 * 公告和耳标。不用读屏、只靠点显器的人，按完 `space+1,5,6` 之后屏上什么都没变——
 * 做没做成完全靠猜。现在 [FeedbackManager.announce] 的每一句话都会在点显器上停
 * [FLASH_MILLIS]。
 *
 * 与点位回显（[DisplayPressEcho]）的区别在「期间谁说了算」：
 * - 点位回显是画完就不管，正文一刷新就被盖掉——对「正在按的点位」这正合适。
 * - 提示闪现期间，正文刷新一律重画提示（[overlay]），因为触发提示的动作本身往往
 *   会连带改一次屏（全选之后光标和选区都变了），不压住的话提示一帧都留不下。
 * - 任何按键都让提示立刻让位。其中**带屏上位置的命令**（路由键）这一下被吞掉：
 * 屏上此刻不是正文，照屏上位置去点会点到用户看不见的东西。其余命令照常执行。
 *
 * 只显示屏宽以内，超出的部分截掉；提示都很短，正常不会触发截断。
 * 所有状态都在传入的 [scope]（生产环境是 display 线程）上读写：[show] 只负责把
 * 工作排进去，[dismissIfActive] 与 [overlay] 必须在这条线程上调用。
 */
internal class DisplayMessageFlash(
    private val scope: CoroutineScope,
    /** 当前屏宽（方）；读到 0 表示没连上或宽度未知。 */
    private val width: () -> Int,
    /** 文案 → 点位；翻不出来时返回 null（没有翻译器、表加载失败）。 */
    private val translate: (String) -> ByteArray?,
    private val paint: (ByteArray) -> Unit,
    private val restore: () -> Unit,
) {

    private val restoreTimer = Debouncer(scope)

    /** 正在屏上的提示；null 表示没有提示挡着正文。 */
    private var active: ByteArray? = null

    val isActive: Boolean
        get() = active != null

    /**
     * 安排一次闪现。空白文案直接拒绝。调用线程不限，真正的翻译与绘制在 [scope] 上做。
     *
     * @return true 表示已受理（不等于一定画得出来：翻译失败会静默放弃）
     */
    fun show(text: CharSequence, durationMillis: Long = FLASH_MILLIS): Boolean {
        val trimmed = text.toString().trim()
        if (trimmed.isEmpty()) {
            return false
        }
        scope.launch {
            val hadFlash = active != null
            val cells = fitToWidth(translate(trimmed), width())
            if (cells == null) {
                // 顶替了旧提示、自己却翻不出来：把正文画回来。本来就没有提示就什么都不动。
                if (hadFlash) {
                    active = null
                    restore()
                }
                return@launch
            }
            active = cells
            paint(cells)
            restoreTimer.schedule(durationMillis) { end() }
        }
        return true
    }

    /**
     * 收起正在闪的提示，立刻把正文画回来。
     *
     * @return true 表示刚才确实有提示、这次调用把它收起了
     */
    fun dismissIfActive(): Boolean {
        if (active == null) {
            return false
        }
        end()
        return true
    }

    /** 提示期间应代替正文下发的点位；没有提示时为 null。 */
    fun overlay(): ByteArray? = active

    private fun end() {
        restoreTimer.cancel()
        if (active == null) {
            return
        }
        active = null
        restore()
    }

    companion object {
        /** 提示停留时长：够摸完一行短提示；任何按键都能提前收起。 */
        const val FLASH_MILLIS: Long = 2000

        /** 把点位裁到屏宽；没有点位或屏宽无效时返回 null。 */
        fun fitToWidth(cells: ByteArray?, width: Int): ByteArray? {
            if (cells == null || cells.isEmpty() || width <= 0) {
                return null
            }
            return if (cells.size <= width) cells.copyOf() else cells.copyOf(width)
        }
    }
}
