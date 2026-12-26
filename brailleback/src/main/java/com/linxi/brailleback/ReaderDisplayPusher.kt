/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器点显推送：取词边界内点位铺屏、清屏、独占/交还服务侧文字输出。
 * 同包扩展函数，状态字段仍留在 BrailleReaderActivity；不引入 DI 框架。
 */

package com.linxi.brailleback

import android.util.Log
import com.googlecode.eyesfree.braille.display.DisplayClient
import com.googlecode.eyesfree.utils.LogUtils

    /**
     * 发送当前屏到点显器：取从 [mOffset] 开始的 [mDisplayCells] 个方。
     * 旧实现发送「当前屏幕页的前 N 方」，一页可达数百方，
     * 20 方点显器只能读到开头一小段，其余内容永远读不到。
     */
@Suppress("CyclomaticComplexMethod", "ReturnCount") // 原文/译文/查找预览/光标叠加与防重发都在一个送屏入口，拆开会重复状态判断
internal fun BrailleReaderActivity.sendToDisplay() {
        cancelTimeFlash()
        val display = mDisplay ?: return
        if (mStream.isEmpty()) {
            releaseDisplay()
            return
        }
        if (mSourceKind == ReaderSourceKind.TEXT && !mIsTranslated) {
            sendRawContentToDisplay(display)
            return
        }
        BrailleBackService.setReaderRawMode(false)
        // 查找结果列表浏览时，点显器临时铺在命中的那一处（正文位置不动）。
        val from = if (mFindPreviewAt >= 0) mFindPreviewAt else mOffset
        // 只发到词边界为止：多出来的那半方会把字劈在屏尾，摸到的就是半个字。
        val end = BrailleFileDecoder.nextOffset(mStream, from, mDisplayCells)
        val cells = BrailleFileDecoder.cellsAt(mStream, from, end - from)
        if (cells.isEmpty()) {
            releaseDisplay()
            return
        }
        val len = cells.length
        // 光标这一拍亮不亮，决定这次推的内容和上一次是不是同一张屏。
        val cursorCell = if (mCursorEnabled && mCursorBlinkOn &&
            mCursorCell in 0 until len) {
            mCursorCell
        } else {
            -1
        }
        // 同一屏、同一光标状态就不重发。滑动/滚动会反复触发同一页的 showPage，
        // 每触发一次就整屏重画，点显器上看着就是同一段内容不停闪跳。
        if (from == lastSentOffset && cells == lastSentCells && cursorCell == lastSentCursor) {
            return
        }
        lastSentOffset = from
        lastSentCells = cells
        lastSentCursor = cursorCell
        // 先冻服务再画点位：反过来的话，服务那次文字刷新有可能落在点位之后把它盖掉。
        holdDisplay()
        Log.d(BrailleReaderActivity.LOG_TAG, "send: from=$from to=$end len=$len display=$mDisplayCells")
        // 现场取证：阅读时每一帧写屏都留一条带时间的事件，闪屏时按时刻对账。
        LogUtils.event(BrailleReaderActivity.LOG_TAG,
            "reader-send from=%d len=%d preview=%s cursor=%d",
            from, len, mFindPreviewAt >= 0, cursorCell)
        val patterns = ByteArray(len)
        val map = IntArray(len)
        for (i in 0 until len) {
            patterns[i] = (BrailleFileDecoder.toDots(cells[i]) and 0xFF).toByte()
            map[i] = i
        }
        // 定位光标只在本页内叠加 7、8 点，不改 cells/map，正文点位一个字都不动。
        if (cursorCell >= 0) {
            patterns[cursorCell] = (patterns[cursorCell].toInt() or CURSOR_DOTS_MASK).toByte()
        }
        display.displayDots(patterns, cells, map)
    }

    /** 明眼原文（翻译尚未就绪时的兜底流）不是点位，直接发过去只会是乱码。 */
    private fun BrailleReaderActivity.sendRawContentToDisplay(display: DisplayClient) {
        // 此时屏上内容由服务按阅读器焦点节点铺显；只有之前确实独占着才交还，
        // 避免每次刷新都触发一次「交还 → 延迟重画」。
        BrailleBackService.setReaderRawMode(true)
        val rawOffset = if (mFindPreviewAt >= 0) mFindPreviewAt else mOffset
        val includeIndent = mFindPreviewAt < 0
        val render = rawScreenRender(rawOffset, includeIndent)
        if (render == null) {
            // 翻译器还没就绪的兜底：仍交给服务翻译送显（此时没有本地光标叠加）。
            if (holdingDisplay) {
                releaseDisplay()
            }
            if (mFindPreviewAt >= 0) {
                displayRawPreview(mFindPreviewAt)
            } else {
                displayRawAt(mOffset)
            }
            return
        }
        val len = render.translation.cells.size
        val brailleText = BrailleFileDecoder.cellsToUnicodeText(render.translation.cells)
        // K1 回来时若要把光标停在最后一个字后面的空方，这一格不在译文里：
        // 送显时在文字末尾补一个空方专门承载 7、8 点，其余内容一格不动。
        val displayWidth = mDisplayCells.coerceAtLeast(len)
        val span = if (mFindPreviewAt < 0 && mCursorCell == len && len < displayWidth) {
            len + 1
        } else {
            len
        }
        val cursorCell = if (mFindPreviewAt < 0 && mCursorEnabled &&
            mCursorBlinkOn && mCursorCell in 0 until span
        ) {
            mCursorCell
        } else {
            -1
        }
        if (rawOffset == lastSentOffset && brailleText == lastSentCells &&
            cursorCell == lastSentCursor
        ) {
            return
        }
        lastSentOffset = rawOffset
        lastSentCells = brailleText
        lastSentCursor = cursorCell
        holdDisplay()
        Log.d(BrailleReaderActivity.LOG_TAG,
            "send raw: from=$rawOffset len=$len display=$mDisplayCells cursor=$cursorCell")
        LogUtils.event(BrailleReaderActivity.LOG_TAG,
            "reader-send-raw from=%d len=%d preview=%s cursor=%d",
            rawOffset, len, mFindPreviewAt >= 0, cursorCell)
        val patterns = render.translation.cells.copyOf(span)
        if (cursorCell >= 0) {
            patterns[cursorCell] =
                (patterns[cursorCell].toInt() or CURSOR_DOTS_MASK).toByte()
        }
        val map = IntArray(span) { it }
        display.displayDots(patterns, brailleText, map)
    }

    /**
     * 未翻译原文的查找命中预览：从命中偏移开始取一屏原文交给服务翻译送显。
 * 屏幕宽就是点显器一屏的方数，不换行。
 */
internal fun BrailleReaderActivity.displayRawPreview(offset: Int) {
    if (mStream.isEmpty()) return
    val text = rawDisplayTextAt(offset, includeIndent = false).replace('\n', ' ')
    if (text.isNotEmpty()) BrailleBackService.showReaderRawText(text)
}

/**
 * 未翻译汉字原文：从 [offset] 起按点显器真实格数切一屏原文交给服务翻译送显。
 * 不是按 42 个汉字切：一个汉字约译成 2~3 方，必须按译后的格数算。
 * 段首两空方与屏幕列表的缩进前缀规则一致（原文已有缩进不叠加）。
 */
internal fun BrailleReaderActivity.displayRawAt(offset: Int) {
    val text = rawDisplayTextAt(offset)
    if (text.isNotEmpty()) BrailleBackService.showReaderRawText(text)
}

/** 兼容旧调用点：按段起点铺一屏（新逻辑从段的流偏移切）。 */
internal fun BrailleReaderActivity.displayRawSegment(seg: ReaderSegment?) {
    if (seg == null) return
    displayRawAt(seg.offset)
}

    /**
     * 按页节流推送：页号（unit）没变就不重复推屏。
     *
     * 用于翻译推进/页表重建这类同页内的重复重铺；显式翻页、跳行、连点显器仍走
     * [sendToDisplay] 直推，保证手上摸到的位置即时跟上操作。
     */
internal fun BrailleReaderActivity.pushDisplayThrottled() {
        if (!mConnected) return
        // 报时/报电量闪现期间自动排版推进不能盖掉提示；提示结束后
        // sendToDisplay 会按当前位置重画，下一页的自动推进不会丢。
        if (timeFlashActive) return
        val unit = currentUnit()
        if (unit == lastPushedUnit) return
        lastPushedUnit = unit
        sendToDisplay()
    }

    /**
     * 把点显器整屏清成空方（不释放独占，随后照常由 [sendToDisplay] 铺本页）。
     *
     * 与 `DisplayManager` 清屏同一做法：全 0 点位 + 空文本。
     * 先冻服务再清，避免服务那边的文字输出紧接着又盖回来。
     */
internal fun BrailleReaderActivity.clearDisplay() {
        cancelTimeFlash()
        val display = mDisplay ?: return
        val cells = mDisplayCells.coerceIn(1, BrailleReaderActivity.MAX_DISPLAY_CELLS)
        holdDisplay()
        display.displayDots(ByteArray(cells), "", null)
        // 屏已经擦空，下一次无论内容是否相同都得重新写。
        lastSentCells = null
        lastSentOffset = -1
        lastSentCursor = -1
        Log.d(BrailleReaderActivity.LOG_TAG, "display cleared: cells=$cells")
        LogUtils.event(BrailleReaderActivity.LOG_TAG, "reader-clear cells=%d", cells)
    }

    /**
     * 正文在屏期间独占点显器：冻结服务侧文字输出，屏上只剩这一页点位。
     * 服务没起来时返回 false，行为回落到普通模式，不报错。
     */
internal fun BrailleReaderActivity.holdDisplay() {
        // 不做「本地以为拿着就不再要」的短路：服务可能因为一次误判（输入法、系统浮层）
        // 已经把独占交还，本地标志却还是 true。hold 本身幂等，每次推屏重报一次，
        // 最迟半秒内就能把屏抢回来，服务那边的文字也就盖不上来了。
        val ok = BrailleBackService.holdDisplayForApp()
        if (ok != holdingDisplay) {
            LogUtils.event(BrailleReaderActivity.LOG_TAG, "reader-hold ok=%s", ok)
        }
        holdingDisplay = ok
    }

    /**
     * 交还点显器；重复调用无副作用。
     *
     * 不按 holdingDisplay 提前返回：那个标志是本地的，可能因为一次
     * onResume 初始化或连接抖动被清掉，而服务侧的独占还开着。漏掉这一次
     * release，服务就永久压输出+吞按键。服务侧 release 本身幂等，多调无害。
     */
internal fun BrailleReaderActivity.releaseDisplay() {
        holdingDisplay = false
        BrailleBackService.releaseDisplayForApp()
        LogUtils.event(BrailleReaderActivity.LOG_TAG, "reader-release")
    }
