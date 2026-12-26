/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

/**
 * 计算一块盲文内容「这一屏末尾」的定位光标落点（绝对格下标）。
 *
 * 用在微信读书等外部阅读应用里：向上翻一页后把点显器停在上一页最后一屏，
 * 光标放在最后一个有内容的字后面。规则与自家阅读器原文模式一致：
 * - 本屏没排满时，停到最后一个字后面的下一格（若正好在屏末，则是追加空方）；
 * - 本屏排满时，停到最后一个字所在的末方上。
 *
 * 只扫 [displayStart] 到 [displayEnd)；空方（0x00）视为空白或排版缩进，
 * 不算正文。找不到任何有内容的格时返回 -1。
 */
internal fun screenEndCursorCell(
    cells: ByteArray,
    displayStart: Int,
    displayEnd: Int,
    displayWidth: Int,
): Int {
    val start = displayStart.coerceAtLeast(0)
    val end = displayEnd.coerceIn(start, cells.size)
    if (start >= end) {
        return -1
    }
    var lastContent = -1
    for (cell in end - 1 downTo start) {
        if (cells[cell].toInt() != 0) {
            lastContent = cell
            break
        }
    }
    if (lastContent < 0) {
        return -1
    }
    val next = lastContent + 1
    val screenLength = end - start
    val width = displayWidth.coerceAtLeast(1)
    return when {
        next < end -> next
        screenLength < width -> end
        else -> lastContent
    }
}
