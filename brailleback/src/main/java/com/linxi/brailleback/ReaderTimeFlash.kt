/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import android.util.Log
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 阅读页提示闪现：盲文显示约 3 秒，然后自动恢复原来那一屏。 */
private const val READER_FLASH_MS = 3000L

internal fun BrailleReaderActivity.cancelTimeFlash() {
    timeFlashActive = false
    timeFlashJob?.cancel()
    timeFlashJob = null
}

/** 报时：K2+第 39 格。 */
internal fun BrailleReaderActivity.showTimeOnDisplay() {
    showReaderFlash(BrailleTime.nowText(), announceFallback = true)
}

/** 报手机电量：K1+第 2 个主定位键。只在点显器上显示，不朗读。 */
internal fun BrailleReaderActivity.showBatteryOnDisplay() {
    showReaderFlash(BrailleBattery.nowText(this), announceFallback = false)
}

private fun BrailleReaderActivity.showReaderFlash(
    text: String,
    announceFallback: Boolean,
) {
    val display = mDisplay ?: return
    if (!mConnected) return
    val translated = mTranslatorManager.getTranslator()?.translate(text, text.length)?.cells
    if (translated == null || translated.isEmpty()) {
        // 极端情况下翻译器没就绪：报时退回语音，电量保持静默（用户要求只显盲文）。
        if (announceFallback) announce(text)
        return
    }
    holdDisplay()
    cancelTimeFlash()
    val width = mDisplayCells.coerceIn(1, BrailleReaderActivity.MAX_DISPLAY_CELLS)
    val patterns = ByteArray(width)
    val count = minOf(translated.size, width)
    System.arraycopy(translated, 0, patterns, 0, count)
    // 屏上现在是提示而不是正文：清掉去重指纹，3 秒后才能强制把正文写回来。
    lastSentOffset = -1
    lastSentCells = null
    lastSentCursor = -1
    timeFlashActive = true
    display.displayDots(patterns, "", null)
    Log.d(BrailleReaderActivity.LOG_TAG, "reader flash: $text cells=$count")
    timeFlashJob = lifecycleScope.launch {
        delay(READER_FLASH_MS)
        if (timeFlashActive && mConnected && mDisplay != null) {
            timeFlashActive = false
            timeFlashJob = null
            sendToDisplay()
        }
    }
}
