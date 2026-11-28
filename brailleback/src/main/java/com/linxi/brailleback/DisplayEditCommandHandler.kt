/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import com.googlecode.eyesfree.braille.display.BrailleInputEvent

/**
 * 点显器编辑类命令的分派：选择、剪贴板、按字符/字词移动光标、切换到下一个键盘。
 *
 * 位置在 [BrailleBackService] 的分派链末段——所有导航模式、输入法都没接之后、
 * 「未知命令」之前。以前这些命令正是在这里被吞掉的。
 *
 * 三条规矩：
 * 1. 先落定组合态：组合键是一次事件整包到的，空格条不会先替用户把攒着的点结清；
 *    不先交出去，「全选」会把用户刚打的那半格吞掉。
 * 2. 只操作聚焦的可编辑文本框（[com.linxi.brailleback.ime.BrailleImeHostBridge.performFocusedEditAction]）。
 * 3. 成功如实播报、失败如实报失败；成功文案记进「最近的提示」。
 *
 * @return true 表示这条命令归这里管（无论成败），分派链到此为止。
 */
internal fun BrailleBackService.handleDisplayEditCommand(event: BrailleInputEvent): Boolean {
    val feedback = feedbackManager
    if (event.command == BrailleInputEvent.CMD_NEXT_INPUT_METHOD) {
        // 切换键盘不走宿主动作表：直接交给输入法。切不动时它会弹出系统键盘选择器，
        // 两条路都有可见结果，所以不另播报。
        val ime = BrailleIME.getActiveInstance()
        if (ime == null) {
            feedback?.emitFeedback(FeedbackManager.TYPE_COMMAND_FAILED)
        } else {
            ime.switchAwayFromThisIme()
        }
        return true
    }
    val spec = DisplayEditCommandPolicy.actionFor(event.command) ?: return false

    BrailleIME.getActiveInstance()?.settleCompositionForExternalAction()
    val bridge = brailleImeHostBridge
    val ok = bridge != null && bridge.performFocusedEditAction(spec.action)
    if (ok) {
        if (spec.doneMessageRes != 0) {
            feedback?.announceResult(getString(spec.doneMessageRes))
        }
    } else {
        feedback?.emitFeedback(FeedbackManager.TYPE_COMMAND_FAILED)
        feedback?.announce(getString(R.string.edit_failed_need_text_field))
    }
    return true
}
