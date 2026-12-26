/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import android.os.SystemClock
import com.googlecode.eyesfree.braille.display.BrailleInputEvent

/** 微信向上翻页落定后，等待新内容落地并铺到页尾的最长时间。 */
private const val WECHAT_PREV_END_WAIT_MS = 1500L

/**
 * 默认导航模式在微信读书向上翻页落定后调用：下一帧内容落地时铺到页尾，
 * 并在最后一屏末尾放一个临时定位光标。截止时间避免翻页取消后误伤下一次刷新。
 */
internal fun DisplayManager.armWeChatPrevPageEnd() {
    pendingWeChatPrevEndUntil = SystemClock.uptimeMillis() + WECHAT_PREV_END_WAIT_MS
}

/** 读取并清零一次「上一页页尾」标记；过期或内容不是微信读书时不生效。 */
internal fun DisplayManager.consumeWeChatPrevPageEndFor(content: Content): Boolean {
    val deadline = pendingWeChatPrevEndUntil
    if (deadline == 0L) {
        return false
    }
    pendingWeChatPrevEndUntil = 0L
    if (SystemClock.uptimeMillis() > deadline) {
        return false
    }
    return content.contentPackageName() == WECHAT_READING_PACKAGE && !content.isEditable()
}

/** 临时屏尾定位光标只陪当前这一屏；下一次按键或新内容来时就撤掉。 */
internal fun DisplayManager.clearEphemeralEndCursorIfNeeded(command: Int) {
    if (ephemeralEndCursorCell < 0) {
        return
    }
    ephemeralEndCursorCell = -1
    val localPanCommand = when (command) {
        BrailleInputEvent.CMD_NAV_PAN_LEFT,
        BrailleInputEvent.CMD_NAV_PAN_RIGHT,
        BrailleInputEvent.CMD_NAV_LINE_PREVIOUS,
        BrailleInputEvent.CMD_NAV_LINE_NEXT,
        BrailleInputEvent.CMD_NAV_TOP,
        BrailleInputEvent.CMD_NAV_BOTTOM,
        BrailleInputEvent.CMD_NAV_PARAGRAPH_PREVIOUS,
        BrailleInputEvent.CMD_NAV_PARAGRAPH_NEXT,
        BrailleInputEvent.CMD_NAV_LINE_START,
        BrailleInputEvent.CMD_NAV_LINE_END -> true
        else -> false
    }
    if (!localPanCommand) {
        updateDisplayedContent()
    }
}
