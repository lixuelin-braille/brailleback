/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import android.util.Log
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 阅读页报时：盲文显示「HH:mm」3 秒，然后自动恢复原来那一屏。 */
private const val READER_TIME_FLASH_MS = 3000L

internal fun BrailleReaderActivity.cancelTimeFlash() {
    timeFlashActive = false
    timeFlashJob?.cancel()
    timeFlashJob = null
}

internal fun BrailleReaderActivity.showTimeOnDisplay() {
    val display = mDisplay ?: return
    if (!mConnected) return
    val text = BrailleTime.nowText()
    val translated = mTranslatorManager.getTranslator()?.translate(text, text.length)?.cells
    if (translated == null || translated.isEmpty()) {
        // 极端情况下翻译器没就绪：退回语音报时，别静默无反应。
        announce(text)
        return
    }
    holdDisplay()
    cancelTimeFlash()
    val width = mDisplayCells.coerceIn(1, BrailleReaderActivity.MAX_DISPLAY_CELLS)
    val patterns = ByteArray(width)
    val count = minOf(translated.size, width)
    System.arraycopy(translated, 0, patterns, 0, count)
    // 屏上现在是时间而不是正文：清掉去重指纹，3 秒后才能强制把正文写回来。
    lastSentOffset = -1
    lastSentCells = null
    lastSentCursor = -1
    timeFlashActive = true
    display.displayDots(patterns, "", null)
    Log.d(BrailleReaderActivity.LOG_TAG, "time flash: $text cells=$count")
    timeFlashJob = lifecycleScope.launch {
        delay(READER_TIME_FLASH_MS)
        if (timeFlashActive && mConnected && mDisplay != null) {
            timeFlashActive = false
            timeFlashJob = null
            sendToDisplay()
        }
    }
}