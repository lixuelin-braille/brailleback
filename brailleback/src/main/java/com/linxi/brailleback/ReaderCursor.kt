/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器定位光标：定位键按在第几方，就把 7、8 点闪在第几方。
 * 只叠加点位掩码，不改阅读流、不改屏上文字，也不影响阅读器以外的界面。
 */

package com.linxi.brailleback

import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** 点位 7、8 同时点亮：摸上去是一个满方，和正文的点区分得开。 */
internal const val CURSOR_DOTS_MASK = 0xC0

/** 闪烁半周期：500 毫秒亮、500 毫秒灭。 */
internal const val CURSOR_BLINK_MILLIS = 500L

/** 定位键连发去抖：同一格在这么短时间内重复报，只当一次。 */
internal const val CURSOR_DEBOUNCE_MILLIS = 120L

/** 当前屏实际有几方（按词边界取，和 sendToDisplay 同一口径）。 */
internal fun BrailleReaderActivity.currentScreenCells(): Int {
    if (mStream.isEmpty()) return 0
    val end = BrailleFileDecoder.nextOffset(mStream, mOffset, mDisplayCells)
    return (end - mOffset).coerceAtLeast(0)
}

/**
 * 定位键落在第 [cell] 方（0 基）：只挪光标，不动 mOffset、不滚屏。
 * 立刻重画一次并重新计时，手指按下去就能在这一方摸到 7、8 点。
 */
internal fun BrailleReaderActivity.routeCursorTo(cell: Int) {
    if (!mCursorEnabled || !mConnected) return
    val count = currentScreenCells()
    if (count <= 0) return
    val target = cell.coerceIn(0, count - 1)
    val now = SystemClock.uptimeMillis()
    // 手指滑过一排定位键时事件会连发：同一格短时间重复报，直接吞掉。
    if (target == mCursorCell && now - mCursorLastRouteAt < CURSOR_DEBOUNCE_MILLIS) return
    mCursorLastRouteAt = now
    mCursorCell = target
    mCursorBlinkOn = true
    sendToDisplay()
    restartCursorBlink()
}

/** 新一页从第一方开始，别把上一页的方号带过来。 */
internal fun BrailleReaderActivity.resetCursor() {
    mCursorCell = 0
    mCursorBlinkOn = true
    mCursorPinned = false
}

/**
 * 查找跳转专用：把命中那一方（屏首）点亮 7、8 点并钉住。
 * 不受「显示光标点」开关影响——刚跳过去总得让人知道命中在哪儿。
 */
internal fun BrailleReaderActivity.pinCursorToHit() {
    mCursorPinned = true
    mCursorCell = 0
    mCursorBlinkOn = true
    sendToDisplay()
    restartCursorBlink()
}

/**
 * 重新起一轮 7、8 点闪烁：先把上一轮停掉，避免越跑越多条。
 *
 * 用 lifecycleScope 而不是裸 Handler：Activity 进后台/销毁时自动取消，
 * 不会在别的界面上继续往点显器推屏。
 */
internal fun BrailleReaderActivity.restartCursorBlink() {
    cursorBlinkJob?.cancel()
    if (!mCursorEnabled && !mCursorPinned) return
    cursorBlinkJob = lifecycleScope.launch {
        while (isActive) {
            delay(CURSOR_BLINK_MILLIS)
            if (!mConnected) continue
            mCursorBlinkOn = !mCursorBlinkOn
            sendToDisplay()
        }
    }
}

internal fun BrailleReaderActivity.startCursorBlink() {
    restartCursorBlink()
}

internal fun BrailleReaderActivity.stopCursorBlink() {
    cursorBlinkJob?.cancel()
    cursorBlinkJob = null
}
