/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器定位光标：定位键按在第几方，就把 7、8 点闪在第几方。
 * 只叠加点位掩码，不改阅读流、不改屏上文字，也不影响阅读器以外的界面。
 */

package com.linxi.brailleback

import android.os.SystemClock
import androidx.lifecycle.lifecycleScope
import com.googlecode.eyesfree.utils.SettingsStore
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
    if (mSourceKind == ReaderSourceKind.TEXT && !mIsTranslated) {
        return rawScreenRender(mOffset)?.translation?.cells?.size ?: 0
    }
    val end = BrailleFileDecoder.nextOffset(mStream, mOffset, mDisplayCells)
    return (end - mOffset).coerceAtLeast(0)
}

/**
 * 定位键落在第 [cell] 方（0 基）：只挪光标，不动 mOffset、不滚屏。
 * 立刻重画一次并重新计时，手指按下去就能在这一方摸到 7、8 点。
 */
internal fun BrailleReaderActivity.routeCursorTo(cell: Int) {
    if (!mCursorEnabled || !mConnected) return
    val rawText = mSourceKind == ReaderSourceKind.TEXT && !mIsTranslated
    val rawRender = if (rawText) rawScreenRender(mOffset) else null
    val count = if (rawText) {
        rawRender?.translation?.cells?.size ?: 0
    } else {
        currentScreenCells()
    }
    if (count <= 0) return
    val target = cell.coerceIn(0, count - 1)
    val now = SystemClock.uptimeMillis()
    // 手指滑过一排定位键时事件会连发：同一格短时间重复报，直接吞掉。
    if (target == mCursorCell && now - mCursorLastRouteAt < CURSOR_DEBOUNCE_MILLIS) return
    mCursorLastRouteAt = now
    mCursorCell = target
    mCursorBlinkOn = true
    // 定位光标就是用户指定的阅读起点：记下它对应的流偏移并保存进度。
    // 未翻译汉字原文按本地译文的「格→原文」映射反查，不再退回整屏起点。
    if (rawText) {
        if (rawRender != null) {
            mRoutedCursorOffset = rawSourceOffsetForCell(rawRender, target)
            saveProgress()
        }
    } else {
        mRoutedCursorOffset = (mOffset + target).coerceIn(0, maxOffset())
        saveProgress()
    }
    sendToDisplay()
    restartCursorBlink()
}

/** 新一页从第一方开始，别把上一页的方号带过来。 */
internal fun BrailleReaderActivity.resetCursor() {
    mCursorCell = 0
    mRoutedCursorOffset = -1
    mCursorBlinkOn = true
    mCursorPinned = false
}

/**
 * 跳到行尾后，把 7、8 点光标放在本屏最后一方（也就是段落最后那个符号上），
 * 而不放屏首。整屏铺满时用户也能一眼知道「已经到末尾了」。
 */
internal fun BrailleReaderActivity.putCursorAtScreenEnd() {
    if (!mCursorEnabled || !mConnected) return
    val count = currentScreenCells()
    if (count <= 0) return
    mCursorCell = count - 1
    mCursorBlinkOn = true
    sendToDisplay()
    restartCursorBlink()
}

/**
 * 原文模式跳到页尾时，把光标放到这一页最后一个正文字符的最后一方。
 * 页边界可能切在段中间，屏上末尾也许还带出下一页的几个字；光标按源偏移反查，
 * 只认这一页内的最后那个符号，不会跑到下一页去。
 */
internal fun BrailleReaderActivity.putRawCursorAtSourceOffset(sourceOffset: Int) {
    if (!mCursorEnabled || !mConnected) return
    val render = rawScreenRender(mOffset) ?: return
    val count = render.translation.cells.size
    if (count <= 0) return
    var lastAtOrBefore = -1
    var lastExact = -1
    for (cell in 0 until count) {
        val off = rawSourceOffsetForCell(render, cell)
        if (off <= sourceOffset) lastAtOrBefore = cell
        if (off == sourceOffset) lastExact = cell
    }
    val target = when {
        lastExact >= 0 -> lastExact
        lastAtOrBefore >= 0 -> lastAtOrBefore
        else -> count - 1
    }.coerceIn(0, count - 1)
    mCursorCell = target
    mCursorBlinkOn = true
    sendToDisplay()
    restartCursorBlink()
}

/**
 * 原文模式 K1 翻回上一屏后，把定位光标放到这一屏最后一个字后面。
 *
 * 本屏没排满 42 方时落在文字后面追加的空方；正好排满时停在最后一个字的末方上。
 * 只挪 7、8 点光标，不改阅读位置，也不把续读进度记到屏尾。
 */
internal fun BrailleReaderActivity.putRawCursorAtScreenEnd() {
    if (!mCursorEnabled || !mConnected) return
    val render = rawScreenRender(mOffset) ?: return
    val target = rawEndCursorCell(render, mDisplayCells.coerceAtLeast(1))
    if (target < 0) return
    mCursorCell = target
    mCursorBlinkOn = true
    sendToDisplay()
    restartCursorBlink()
}

/**
 * 查找跳转专用：把命中那一方（屏首）点亮 7、8 点并钉住。
 * 跟随全局「显示光标点」开关：开关关着时一律不显示，开着时跳过去才钉一下。
 */
internal fun BrailleReaderActivity.pinCursorToHit() {
    if (!mCursorEnabled) {
        mCursorPinned = false
        return
    }
    mCursorPinned = true
    mCursorCell = 0
    mCursorBlinkOn = true
    sendToDisplay()
    restartCursorBlink()
}

/**
 * 闪烁循环这一拍是否该翻点并重画。
 *
 * 报时/报电量闪现期间屏上是提示文字，不是正文；这时 7、8 点循环再去
 * sendToDisplay() 会把报时取消并立刻画回正文，用户几乎摸不到提示。
 * 所以闪现期间只跳过翻点，等提示自然结束后再继续闪。
 */
internal fun shouldAdvanceCursorBlink(connected: Boolean, flashActive: Boolean): Boolean =
    connected && !flashActive

/**
 * 重新起一轮 7、8 点闪烁：先把上一轮停掉，避免越跑越多条。
 *
 * 用 lifecycleScope 而不是裸 Handler：Activity 进后台/销毁时自动取消，
 * 不会在别的界面上继续往点显器推屏。
 */
internal fun BrailleReaderActivity.restartCursorBlink() {
    cursorBlinkJob?.cancel()
    if (!mCursorEnabled) {
        mCursorPinned = false
        return
    }
    cursorBlinkJob = lifecycleScope.launch {
        while (isActive) {
            delay(CURSOR_BLINK_MILLIS)
            if (!shouldAdvanceCursorBlink(mConnected, timeFlashActive)) continue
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

/**
 * K1+第 1 个主定位键：直接开关全局设置里的「显示光标点」。
 *
 * 关掉后不管在阅读器还是别的页面都不再显示第 7、8 点；打开后保留原来的
 * 全部行为。写的是同一个偏好项，所以设置页、阅读器、其他软件始终一致。
 */
internal fun BrailleReaderActivity.toggleReaderCursorDots() {
    val prefs = SettingsStore.get(this)
    val key = getString(R.string.pref_cursor_dots_key)
    val enabled = !prefs.getBoolean(key, false)
    prefs.edit().putBoolean(key, enabled).apply()
    applyReaderCursorDots(enabled)
}

/** 把全局「显示光标点」的新状态立即应用到阅读器当前画面。 */
internal fun BrailleReaderActivity.applyReaderCursorDots(enabled: Boolean) {
    mCursorEnabled = enabled
    mCursorPinned = false
    mCursorBlinkOn = true
    if (enabled) {
        restartCursorBlink()
    } else {
        stopCursorBlink()
    }
    if (mConnected && mStream.isNotEmpty()) sendToDisplay()
}
