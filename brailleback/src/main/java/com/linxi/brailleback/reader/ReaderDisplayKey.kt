/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.reader

import com.googlecode.eyesfree.braille.display.BrailleInputEvent

/**
 * 阅读器正文页对点显器按键的映射。
 *
 * 正文在屏时服务侧的文字输出被冻结（86 号），屏上只有本页点位；翻页、逐行、段落、
 * 原文行首行尾、当前页首尾都交给点显器自己的键，用户不用离开点位去摸手机。映射写成纯查表，便于单测覆盖。
 *
 * 键位与 81 号视口一致：平移键左右、上下行键；另外把顶/底键接到当前页首/页尾，
 * 回车做「报一下现在在哪」——冻结期间屏上不再有服务文字，用户需要一个确认手段。
 */
enum class ReaderDisplayAction {
    NONE,

    /** 上一行 / 下一行（一行 = 点显器一屏）。 */
    PREV_LINE,
    NEXT_LINE,

    /** 上一屏 / 下一屏（一整屏 = 屏幕上的一页）。 */
    PREV_PAGE,
    NEXT_PAGE,

    /** 当前这一页的开头 / 结尾（不跳到整本书的首尾）。 */
    PAGE_START,
    PAGE_END,

    /** 播报当前页码与首行。 */
    ANNOUNCE_PAGE,

    /** 上一段 / 下一段（K1+K2、K2+K3）。 */
    PREV_PARAGRAPH,
    NEXT_PARAGRAPH,

    /** 原书行首 / 行尾（左右状态格）。 */
    LINE_START,
    LINE_END,

    /** 用盲文闪现当前时间（K2+第 39 格）。 */
    SHOW_TIME,

    /** 用盲文闪现手机电量（K1+第 2 个主定位键）。 */
    SHOW_BATTERY,

    /** 开关自己阅读器里的 7、8 点光标闪烁（K1+第 1 个主定位键）。 */
    TOGGLE_CURSOR_DOTS,
}

object ReaderDisplayKey {

    /**
     * @param command 点显器上报的命令码
     * @return 该命令在正文页要执行的动作，未映射的返回 [ReaderDisplayAction.NONE]
     */
    fun resolve(command: Int): ReaderDisplayAction {
        return when (command) {
            BrailleInputEvent.CMD_NAV_PAN_LEFT -> ReaderDisplayAction.PREV_LINE
            BrailleInputEvent.CMD_NAV_PAN_RIGHT -> ReaderDisplayAction.NEXT_LINE
            BrailleInputEvent.CMD_NAV_LINE_PREVIOUS -> ReaderDisplayAction.PREV_PAGE
            BrailleInputEvent.CMD_NAV_LINE_NEXT -> ReaderDisplayAction.NEXT_PAGE
            BrailleInputEvent.CMD_NAV_TOP -> ReaderDisplayAction.PAGE_START
            BrailleInputEvent.CMD_NAV_BOTTOM -> ReaderDisplayAction.PAGE_END
            BrailleInputEvent.CMD_KEY_ENTER -> ReaderDisplayAction.ANNOUNCE_PAGE
            BrailleInputEvent.CMD_NAV_PARAGRAPH_PREVIOUS ->
                ReaderDisplayAction.PREV_PARAGRAPH
            BrailleInputEvent.CMD_NAV_PARAGRAPH_NEXT ->
                ReaderDisplayAction.NEXT_PARAGRAPH
            BrailleInputEvent.CMD_NAV_LINE_START -> ReaderDisplayAction.LINE_START
            BrailleInputEvent.CMD_NAV_LINE_END -> ReaderDisplayAction.LINE_END
            BrailleInputEvent.CMD_SHOW_TIME -> ReaderDisplayAction.SHOW_TIME
            BrailleInputEvent.CMD_SHOW_BATTERY -> ReaderDisplayAction.SHOW_BATTERY
            BrailleInputEvent.CMD_TOGGLE_CURSOR_DOTS ->
                ReaderDisplayAction.TOGGLE_CURSOR_DOTS
            // K2+第 40 格：本来就在本软件里，静默忽略。
            BrailleInputEvent.CMD_OPEN_BRAILLE_APP -> ReaderDisplayAction.NONE
            else -> ReaderDisplayAction.NONE
        }
    }
}
