/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器「原样保留原书排版」开关：默认关闭（按现有逻辑自动折行/折叠空行）。
 * 开启后保留原书行首空方、换行与空行，不重排正文版式；切换后重载当前书。
 */

package com.linxi.brailleback

import android.content.Context
import android.widget.Toast

/** 阅读器偏好键：原样保留原书排版；默认 false=自动重排。 */
internal const val KEY_PRESERVE_ORIGINAL_LAYOUT = "preserve_original_layout"

internal fun BrailleReaderActivity.isPreserveLayoutEnabled(): Boolean =
    getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
        .getBoolean(KEY_PRESERVE_ORIGINAL_LAYOUT, false)

internal fun BrailleReaderActivity.setPreserveLayoutEnabled(enabled: Boolean) {
    getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
        .edit()
        .putBoolean(KEY_PRESERVE_ORIGINAL_LAYOUT, enabled)
        .apply()
}

/**
 * 切换「原样保留原书排版」并重排当前书：
 * - 先持久化偏好并播报开关状态；
 * - 当前书有文件 uri 时按新排版模式重新加载（resetPosition=false 按比例保留阅读位置），
 *   没有 uri 的虚拟书/空页只刷新当前页。
 */
internal fun BrailleReaderActivity.togglePreserveLayout() {
    val next = !isPreserveLayoutEnabled()
    setPreserveLayoutEnabled(next)
    val message = getString(
        if (next) R.string.braille_reader_layout_preserve_on
        else R.string.braille_reader_layout_reflow_on
    )
    announce(message)
    Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    val uri = mFileUri
    if (uri != null) {
        loadBytes(uri, resetPosition = false)
    } else {
        mPreserveLayout = next
        mRawScreenHistory.clear()
        rebuildPageOffsets()
        showPage()
    }
}
