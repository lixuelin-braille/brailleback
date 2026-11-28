/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import androidx.annotation.StringRes
import com.google.android.accessibility.braille.interfaces.ScreenReaderActionPerformer.ScreenReaderAction
import com.googlecode.eyesfree.braille.display.BrailleInputEvent

/**
 * 点显器「编辑类」命令到宿主动作的唯一映射表。
 *
 * 这些命令的键位绑定（`android-chords-google.kti`）一直是好的，缺的只是这一层：
 * 以前从硬件一路走到分派器末尾，被当成「未知命令」响一声就没了。
 *
 * 动作全部复用屏幕盲文键盘已有的宿主实现（[com.linxi.brailleback.ime.BrailleImeHostBridge]），
 * 不另写第二套选择/剪贴板逻辑。
 *
 * @property action 复用的宿主动作
 * @property doneMessageRes 成功后的播报文案；0 表示静默成功（光标移动后，读屏自己会念
 *   光标处的内容，再播一句「已移到下一个字」反而抢话）
 */
internal data class DisplayEditAction(
    val action: ScreenReaderAction,
    @get:StringRes val doneMessageRes: Int = 0,
)

internal object DisplayEditCommandPolicy {

    /** 选择：7 条。 */
    private val SELECTION = mapOf(
        BrailleInputEvent.CMD_SELECTION_SELECT_ALL to
            DisplayEditAction(ScreenReaderAction.SELECT_ALL, R.string.edit_done_select_all),
        BrailleInputEvent.CMD_SELECTION_SELECT_CURRENT_TO_START to
            DisplayEditAction(
                ScreenReaderAction.SELECT_CURRENT_TO_START,
                R.string.edit_done_select_to_start,
            ),
        BrailleInputEvent.CMD_SELECTION_SELECT_CURRENT_TO_END to
            DisplayEditAction(
                ScreenReaderAction.SELECT_CURRENT_TO_END,
                R.string.edit_done_select_to_end,
            ),
        BrailleInputEvent.CMD_SELECT_PREVIOUS_CHARACTER to
            DisplayEditAction(
                ScreenReaderAction.SELECT_PREVIOUS_CHARACTER,
                R.string.edit_done_select_previous_character,
            ),
        BrailleInputEvent.CMD_SELECT_NEXT_CHARACTER to
            DisplayEditAction(
                ScreenReaderAction.SELECT_NEXT_CHARACTER,
                R.string.edit_done_select_next_character,
            ),
        BrailleInputEvent.CMD_SELECT_PREVIOUS_WORD to
            DisplayEditAction(
                ScreenReaderAction.SELECT_PREVIOUS_WORD,
                R.string.edit_done_select_previous_word,
            ),
        BrailleInputEvent.CMD_SELECT_NEXT_WORD to
            DisplayEditAction(
                ScreenReaderAction.SELECT_NEXT_WORD,
                R.string.edit_done_select_next_word,
            ),
    )

    /** 剪贴板：3 条。 */
    private val CLIPBOARD = mapOf(
        BrailleInputEvent.CMD_SELECTION_COPY to
            DisplayEditAction(ScreenReaderAction.COPY, R.string.edit_done_copy),
        BrailleInputEvent.CMD_SELECTION_CUT to
            DisplayEditAction(ScreenReaderAction.CUT, R.string.edit_done_cut),
        BrailleInputEvent.CMD_SELECTION_PASTE to
            DisplayEditAction(ScreenReaderAction.PASTE, R.string.edit_done_paste),
    )

    /** 移动光标：4 条，成功时静默。 */
    private val CURSOR = mapOf(
        BrailleInputEvent.CMD_NAV_CHARACTER_PREVIOUS to
            DisplayEditAction(ScreenReaderAction.FOCUS_PREVIOUS_CHARACTER),
        BrailleInputEvent.CMD_NAV_CHARACTER_NEXT to
            DisplayEditAction(ScreenReaderAction.FOCUS_NEXT_CHARACTER),
        BrailleInputEvent.CMD_NAV_WORD_PREVIOUS to
            DisplayEditAction(ScreenReaderAction.FOCUS_PREVIOUS_WORD),
        BrailleInputEvent.CMD_NAV_WORD_NEXT to
            DisplayEditAction(ScreenReaderAction.FOCUS_NEXT_WORD),
    )

    /** 命令码到动作的映射。 */
    val ACTIONS: Map<Int, DisplayEditAction> = SELECTION + CLIPBOARD + CURSOR

    /** 命令是否归这张表管。 */
    operator fun contains(command: Int): Boolean = ACTIONS.containsKey(command)

    fun actionFor(command: Int): DisplayEditAction? = ACTIONS[command]
}
