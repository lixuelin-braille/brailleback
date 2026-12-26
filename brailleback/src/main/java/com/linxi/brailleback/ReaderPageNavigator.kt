/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器导航与翻页状态：阅读单元/页表、逐行整屏翻页、段落窗口、几何重算、
 * 出页装配与界面状态汇总。同包扩展函数，状态字段仍留在 BrailleReaderActivity。
 */

package com.linxi.brailleback

import android.util.Log
import com.googlecode.eyesfree.braille.display.BrailleInputEvent
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.reader.ReaderDisplayAction
import com.linxi.brailleback.reader.ReaderDisplayKey
import com.linxi.brailleback.reader.ReaderParagraphIndex
import com.linxi.brailleback.reader.ReaderTextCursor

    /**
     * 阅读单元：一「页」是多少方 —— **只按手机屏幕自己一屏算**，
     * 与点显器一屏无关。
     *
     * 屏幕上的正文就该像普通电子书那样按版面排（实测出来的「一行几方 × 几行」），
     * 点显器那一路是后台翻译完的盲文流，按它自己的方数独立推进。两边共享的只有
     * 当前位置 [mOffset]，不必也不能凑成同一个单位：一页约有三十多个点显器屏，
     * 硬凑成同一格反而会出现「页码走了一页、手上还在读同一页」的怪账。
     */
internal fun BrailleReaderActivity.readingUnit(): Int =
        (mCellsPerLine * mLinesPerPage).coerceAtLeast(1)

internal fun BrailleReaderActivity.totalUnits(): Int = mPageOffsets.size.coerceAtLeast(1)

    /** 当前屏序号：页表中不超过 [mOffset] 的最后一个页起点。 */
internal fun BrailleReaderActivity.currentUnit(): Int = unitForOffset(mOffset)

    /** 页表中不超过 [offset] 的最后一个页起点序号（屏号）。 */
internal fun BrailleReaderActivity.unitForOffset(offset: Int): Int {
        val a = mPageOffsets
        if (a.isEmpty()) return 0
        var lo = 0
        var hi = a.size - 1
        var ans = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (a[mid] <= offset) {
                ans = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return ans
    }

internal fun BrailleReaderActivity.maxOffset(): Int = (mStream.length - 1).coerceAtLeast(0)

    /**
     * 按当前阅读单元重建页表。
     *
     * 采用边界对齐步进后步进长度不再固定，页码无法再用除法换算，
     * 必须预先算出每一屏的起点；阅读单元变化（屏幕尺寸、点显器方数）
     * 时也要重建。
     *
     * @param keepPosition 为 true 时保留当前 [mOffset] 不吸附到新页起点，
     *   用于点显器连接/断开导致的页表重建——阅读位置不能跳。
     *   为 false（默认）时把偏移吸附到最近的页起点，用于打开文件。
     */
    /**
     * Compose 正文区实测结果：一行能排几个等宽字符、能排几行。
     *
     * 页单位从此跟随真实排版（屏幕宽度、字号、横竖屏、分屏都算），不再写死
     * 40 方 × 20 行；换字号或转屏时重测、重建页表，但**当前阅读位置不动**。
     * 明眼原文（TEXT 源）屏显是汉字，一个汉字平均占 [BrailleReaderActivity.CELLS_PER_SOURCE_CHAR] 方，
     * 所以一行可排的格数要按这个比例放大，屏幕才刚好铺满一页正文。
     */
internal fun BrailleReaderActivity.onScreenTextMetrics(charsPerLine: Int, linesPerPage: Int) {
        mMeasuredCharsPerLine = charsPerLine
        mMeasuredLinesPerPage = linesPerPage
        val changed = applyMeasuredScreenMetrics()
        if (!changed) return
        Log.d(BrailleReaderActivity.LOG_TAG, "screen metrics: chars=$charsPerLine lines=$linesPerPage " +
            "-> cells=$mCellsPerLine lines=$mLinesPerPage unit=${mCellsPerLine * mLinesPerPage}")
        if (mStream.isEmpty()) {
            updateUiState()
            return
        }
        // 页单位变了：重建页表，但阅读位置与点显器推送位置都不动。
        mRawScreenHistory.clear()
        rebuildPageOffsets(keepPosition = true)
        showPage()
    }

    /**
     * 把屏幕实测的「一行几个汉字」换算成阅读流一格几方：
     * - 未翻译的汉字原文：一个汉字就是一个流字符，1:1；
     * - 已翻译的原文 / 盲文文件：流里是盲文方，一个汉字约 2.5 方。
     * 返回 true 表示每行/每页格数确实变了，需要重建页表。
     */
internal fun BrailleReaderActivity.applyMeasuredScreenMetrics(): Boolean {
        if (mMeasuredCharsPerLine <= 0 || mMeasuredLinesPerPage <= 0) return false
        val brailleUnits = mSourceKind != ReaderSourceKind.TEXT || mIsTranslated || mCellSpans != null
        val factor = if (brailleUnits) BrailleReaderActivity.CELLS_PER_SOURCE_CHAR else 1.0
        val cells = (mMeasuredCharsPerLine * factor).toInt()
            .coerceIn(BrailleReaderActivity.MIN_CELLS_PER_LINE, BrailleReaderActivity.MAX_CELLS_PER_LINE)
        val lines = mMeasuredLinesPerPage
            .coerceIn(BrailleReaderActivity.MIN_LINES_PER_PAGE, BrailleReaderActivity.MAX_LINES_PER_PAGE)
        if (cells == mCellsPerLine && lines == mLinesPerPage) return false
        mCellsPerLine = cells
        mLinesPerPage = lines
        return true
    }

    /** 取当前流的真实段落表；换流/流长变化时自动重建。 */
internal fun BrailleReaderActivity.paragraphIndex(): ReaderParagraphIndex {
        val singleLine = mSourceKind == ReaderSourceKind.TEXT
        val cached = mParagraphIndex
        if (cached != null && cached.streamLength == mStream.length &&
            cached.singleLineParagraphs == singleLine) {
            return cached
        }
        val built = ReaderParagraphIndex.build(mStream, singleLine)
        mParagraphIndex = built
        return built
    }

internal fun BrailleReaderActivity.rebuildPageOffsets(keepPosition: Boolean = false) {
        val keep = keepPosition && mStream.isNotEmpty()
            && mOffset >= 0 && mOffset <= maxOffset()
        val unit = readingUnit()
        mPageOffsets = if (mStream.isEmpty()) {
            intArrayOf()
        } else {
            BrailleFileDecoder.pageOffsets(mStream, unit)
        }
        mPageUnit = unit
        Log.d(BrailleReaderActivity.LOG_TAG, "page table: unit=$unit pages=${mPageOffsets.size} " +
            "connected=$mConnected displayCells=$mDisplayCells keep=$keep")
        if (mPageOffsets.isNotEmpty() && !keep) {
            mRawScreenHistory.clear()
            mOffset = mPageOffsets[currentUnit()]
        }
    }

    /**
     * 翻译流追加专用的页表更新：优先在旧表尾部增量续算，不再从第 0 字符走完整本书。
     *
     * 仅当建表时的 unit（[mPageUnit]）与当前 unit 一致时增量；unit 不一致
     * （转屏、换字号、点显器方数变化）或流被截短时，解码器回落整表重建。
     * 日志格式与 [rebuildPageOffsets] 保持一致，既有取证脚本按 tag/文案解析不受影响。
     */
internal fun BrailleReaderActivity.rebuildPageOffsetsIncremental(keepPosition: Boolean = true) {
        val unit = readingUnit()
        val keep = keepPosition && mStream.isNotEmpty()
            && mOffset >= 0 && mOffset <= maxOffset()
        mPageOffsets = when {
            mStream.isEmpty() -> intArrayOf()
            mPageUnit != unit -> BrailleFileDecoder.pageOffsets(mStream, unit)
            else -> BrailleFileDecoder.appendPageOffsets(mStream, unit, mPageOffsets)
        }
        mPageUnit = unit
        Log.d(BrailleReaderActivity.LOG_TAG, "page table: unit=$unit pages=${mPageOffsets.size} " +
            "connected=$mConnected displayCells=$mDisplayCells keep=$keep")
        if (mPageOffsets.isNotEmpty() && !keep) {
            mRawScreenHistory.clear()
            mOffset = mPageOffsets[currentUnit()]
        }
    }

    /** 前进/后退 [delta] 屏。 */
internal fun BrailleReaderActivity.advance(delta: Int) {
        if (mPageOffsets.isEmpty()) return
        gotoUnit(currentUnit() + delta)
    }

    /** 跳到第 [unit] 屏（0 基）。起点取自页表，故不会把字切成两半。 */
internal fun BrailleReaderActivity.gotoUnit(unit: Int) {
        if (mPageOffsets.isEmpty()) return
        mRawScreenHistory.clear()
        mOffset = mPageOffsets[unit.coerceIn(0, mPageOffsets.size - 1)]
        // 用户明确换页：正文列表回顶，从这一页第一段开始。
        showPage(resetScroll = true)
    }

    /**
     * 上一行/下一行（长按翻页键触发）。
     *
     * 翻页是一整屏（多行），逐行是微调：一次前进一行。行步进——
     * 连接点显器时按**点显器一屏**（单行点显器的「一行」就是它的整屏），
     * 未连接时按**屏幕一行**。两种操作经 [showPage] 都会自动同步点显器。
     */
internal fun BrailleReaderActivity.moveLine(delta: Int) {
        if (mStream.isEmpty()) return
        val beforeOffset = mOffset
        val step = rawScreenCells()
        val rawText = mSourceKind == ReaderSourceKind.TEXT && !mIsTranslated
        // 步进必须落在词首：固定挪 [step] 方会把一个字（甚至一个词）劈在下一屏开头，
        // 上一屏只剩半个字。往前用 nextOffset（回退到本屏最后一个完整词），
        // 往后用 prevOffset（把目标位置对齐到词首）。
        // 未翻译原文模式特殊：流里是汉字，一屏按译后的盲文格数算（约 17 字而非 42 字），
        // 不能直接用 42 个原文汉字当步长，否则会跳过大段内容。
        if (!rawText) mRawScreenHistory.clear()
        mOffset = if (rawText) {
            // 记下真正走过的屏起点，K1 原路退回时不会因重新凑 42 方而差几个字。
            mRawScreenHistory.move(mOffset, delta, ::rawNextStart, ::rawPreviousStart)
        } else if (delta >= 0) {
            BrailleFileDecoder.nextOffset(mStream, mOffset, step)
        } else {
            BrailleFileDecoder.prevOffset(mStream, mOffset, step)
        }.coerceIn(0, maxOffset())
        Log.d(BrailleReaderActivity.LOG_TAG, "move: ${if (delta >= 0) "+" else "-"}$step " +
            "raw=$rawText offset=$beforeOffset -> $mOffset")
        // 逐行是「整屏上移一行」：窗口从新的视口首行重铺，列表跟着回顶。
        showPage(resetScroll = true, announcePagePosition = false)
        if (rawText && delta < 0) {
            // K1 翻回上一屏后，把定位光标停在这一屏最后一个字后面（排满则停末字）。
            putRawCursorAtScreenEnd()
        }
    }

    /**
     * 点显器按键的逐行移动：到文首 / 文末时 [moveLine] 会原地钳住，不播报的话用户会以为
     * 按键失灵（两键设备尤其明显，因为它只有这一个前进方向）。
     */
internal fun BrailleReaderActivity.moveLineFromKey(delta: Int) {
        if (mStream.isEmpty()) return
        val before = mOffset
        moveLine(delta)
        if (mOffset == before) {
            announce(getString(
                if (delta > 0) R.string.braille_reader_at_end
                else R.string.braille_reader_at_start))
        }
        // 逐屏翻页（K3/K1）只更新点显器和屏幕位置，不朗读下一屏正文：
        // 读屏每按一下都把整段念一遍会很吵，盲文用户自己摸就行。
    }

    /** 上一段 / 下一段：直接查真实段落表（第一段也记录在内，不跳过）。 */
internal fun BrailleReaderActivity.moveParagraphFromKey(delta: Int) {
        if (mStream.isEmpty()) return
        val before = mOffset
        val index = paragraphIndex()
        val target = if (delta > 0) {
            index.nextParagraphStart(mOffset)
        } else {
            index.paragraphStartForPrevious(mOffset)
        }
        if (target == null) {
            announce(getString(
                if (delta > 0) R.string.braille_reader_at_end
                else R.string.braille_reader_at_start))
            return
        }
        mRawScreenHistory.clear()
        mOffset = target.coerceIn(0, maxOffset())
        if (mOffset != before) {
            showPage(resetScroll = true)
            announceCurrentSegment()
        } else {
            announce(getString(
                if (delta > 0) R.string.braille_reader_at_end
                else R.string.braille_reader_at_start))
        }
    }

    /**
     * 让读屏把刚跳到的第一段读出来，和点显器上此刻显示的内容对齐。
     * 只取段首一小截，整段几百字全念一遍会太吵。
     */
internal fun BrailleReaderActivity.announceCurrentSegment(maxChars: Int = 60) {
        val text = mWindowSegments.firstOrNull()?.text?.trim().orEmpty()
        if (text.isEmpty()) return
        val preview = if (text.length > maxChars) text.take(maxChars) + "…" else text
        announce(preview)
    }

    /** 跳到当前这一页的开头 / 结尾（页表里的当前页，不是整本书首尾）。 */
internal fun BrailleReaderActivity.jumpCurrentPage(toEnd: Boolean) {
        if (mStream.isEmpty()) return
        val unit = currentUnit()
        val pageStart = mPageOffsets.getOrElse(unit) { 0 }
        val rawText = mSourceKind == ReaderSourceKind.TEXT && !mIsTranslated
        val pageEnd = mPageOffsets.getOrElse(unit + 1) { mStream.length }
        val rawTarget = if (toEnd && rawText) {
            ReaderRawText.pageEndTarget(
                mStream, pageStart, pageEnd, rawScreenCells(),
                ::rawIndentPrefixAt, ::rawCellCount,
            )
        } else {
            null
        }
        val target = when {
            !toEnd -> pageStart
            rawTarget != null -> rawTarget.viewStart
            else -> {
                val window = if (mConnected && mDisplayCells > 0) mDisplayCells else mCellsPerLine
                ReaderTextCursor.pageEndViewStart(mStream, pageStart, pageEnd, window)
            }
        }
        mRawScreenHistory.clear()
        mOffset = target.coerceIn(0, maxOffset())
        showPage(resetScroll = true)
        if (toEnd) {
            if (rawTarget != null) {
                if (rawTarget.lastSourceOffset >= 0) {
                    putRawCursorAtSourceOffset(rawTarget.lastSourceOffset)
                }
            } else {
                putCursorAtScreenEnd()
            }
        }
        announceCurrentSegment()
    }

    /** 左右状态格：跳到原书本行开头 / 本行末尾（末尾显示这一行最后一屏）。 */
internal fun BrailleReaderActivity.jumpLineBoundary(toStart: Boolean) {
        if (mStream.isEmpty()) return
        val rawText = mSourceKind == ReaderSourceKind.TEXT && !mIsTranslated
        val cells = if (rawText) {
            rawScreenCells()
        } else if (mConnected && mDisplayCells > 0) {
            mDisplayCells
        } else {
            mCellsPerLine
        }
        val target = if (toStart) {
            ReaderTextCursor.lineStart(mStream, mOffset)
        } else if (rawText) {
            // 原文汉字的格数和字符数不是 1:1，必须按译文实际占格反推行尾最后这一屏。
            ReaderRawText.lineEndViewStart(
                mStream, mOffset, cells, ::rawIndentPrefixAt, ::rawCellCount,
            )
        } else {
            ReaderTextCursor.lineEndViewStart(mStream, mOffset, cells)
        }
        mRawScreenHistory.clear()
        mOffset = target.coerceIn(0, maxOffset())
        showPage(resetScroll = true)
        if (!toStart) {
            // 跳到行尾后光标停在段落最后一个符号那一方，而不是屏首。
            putCursorAtScreenEnd()
        }
        announceCurrentSegment()
    }

    /**
     * 点显器按键落在正文页时的处理（映射见 [ReaderDisplayKey]）。
     *
     * 平移键逐行、上下行键整屏翻、顶/底键跳当前页首尾、回车播报当前页位置。
     */
internal fun BrailleReaderActivity.onDisplayKey(command: Int, argument: Int = 0) {
    // 每个按键先确认：点显器还在阅读器手里。服务那边也接 K1/K3（就地翻屏），
    // 独占一旦丢了，两边会同时处理同一个键，正文就不动、屏还在抖。
    if (mConnected) {
        holdDisplay()
    }
    if (handleDisplayShortcutKeys(command, argument)) return
    // 一旦用正文按键走开，查找钉住的那个标记就不再代表当前内容。
    mCursorPinned = false
    val action = ReaderDisplayKey.resolve(command)
    if (action == ReaderDisplayAction.NONE) return
    if (mStream.isEmpty()) return
    when (action) {
        ReaderDisplayAction.PREV_LINE -> moveLineFromKey(-1)
        ReaderDisplayAction.NEXT_LINE -> moveLineFromKey(1)
        // 上下行键在单行点显器上没有行可分，按「它自己一屏」步进：
        // 一次挪动 mDisplayCells 方，正好换掉点显器上的一屏。
        ReaderDisplayAction.PREV_PAGE -> moveLineFromKey(-1)
        ReaderDisplayAction.NEXT_PAGE -> moveLineFromKey(1)
        ReaderDisplayAction.PAGE_START -> jumpCurrentPage(toEnd = false)
        ReaderDisplayAction.PAGE_END -> jumpCurrentPage(toEnd = true)
        ReaderDisplayAction.ANNOUNCE_PAGE -> {
            val pos = pagePositionSpeech()
            if (pos.isNotEmpty()) announce(pos)
        }
        ReaderDisplayAction.PREV_PARAGRAPH -> moveParagraphFromKey(-1)
        ReaderDisplayAction.NEXT_PARAGRAPH -> moveParagraphFromKey(1)
        ReaderDisplayAction.LINE_START -> jumpLineBoundary(toStart = true)
        ReaderDisplayAction.LINE_END -> jumpLineBoundary(toStart = false)
        ReaderDisplayAction.SHOW_TIME -> showTimeOnDisplay()
        ReaderDisplayAction.SHOW_BATTERY -> showBatteryOnDisplay()
        ReaderDisplayAction.TOGGLE_CURSOR_DOTS -> toggleReaderCursorDots()
        ReaderDisplayAction.NONE -> return
    }
}

/** 查找框、报时报电量、光标开关、弹窗和定位键等不翻正文的按键；返回 true 表示已消费。 */
private fun BrailleReaderActivity.handleDisplayShortcutKeys(
    command: Int,
    argument: Int,
): Boolean {
    // 查找框打开时，点显器自带键盘的按键先给输入框用（点位/退格/回车）。
    if (handleFindDisplayKey(command, argument)) return true
    var handled = true
    when (command) {
        // 报时键在阅读页随时可用（连弹窗开着也认），盲文显示几秒自动恢复。
        BrailleInputEvent.CMD_SHOW_TIME -> showTimeOnDisplay()
        // K1+第 2 个主定位键：看手机电量，同样随时可用，盲文显示几秒自动恢复。
        BrailleInputEvent.CMD_SHOW_BATTERY -> showBatteryOnDisplay()
        // K1+第 1 个主定位键：只开关阅读器里的 7、8 点光标闪烁，弹窗开着也能关。
        BrailleInputEvent.CMD_TOGGLE_CURSOR_DOTS -> toggleReaderCursorDots()
        else -> handled = false
    }
    if (handled) return true
    // 弹窗开着时，除「查找结果里按确定」外，正文按键一律不碰正文。
    // 以前按暂停/恢复或翻页键会顺手把弹窗后面的正文挪走，看着像自己跳了。
    val dialog = readerDialog
    if (dialog != null) {
        if (dialog is ReaderDialog.FindHits && command == BrailleInputEvent.CMD_KEY_ENTER) {
            onFindGoPicked()
        }
        return true
    }
    // 定位键：光标就地跳到按下的那一方，不动阅读位置、不翻页。
    if (command == BrailleInputEvent.CMD_ROUTE) {
        routeCursorTo(argument)
        return true
    }
    return false
}

    /**
     * 正文列表的段落窗口：从 [fromUnit] 起连续 [pages] 页的可聚焦段落，每段带页号。
     *
     * 只做纯文本重建，不动 mOffset 与页表；页号由「首可见段落在哪一页」反查，
     * 所以这里给的 pageIndex 就是分页的依据。
     */
internal fun BrailleReaderActivity.buildWindowSegment(fromUnit: Int, pages: Int): List<ReaderSegment> {
        if (mStream.isEmpty()) return emptyList()
        val unit = readingUnit()
        val out = ArrayList<ReaderSegment>()
        val endUnit = (fromUnit + pages - 1).coerceAtMost(totalUnits() - 1)
        for (u in fromUnit..endUnit) {
            out.addAll(buildUnitSegments(u, unit))
        }
        return out
    }

    /**
     * 原文流的一整段窗口：从 [startOffset] 一直铺到 [endOffset]，
     * 不按页切成两截。段首在窗口中间时只从 [startOffset] 起显示后半截，
     * 段尾一律补到行尾，下一窗从下一段开头接，前后不会重叠。
     */
internal fun BrailleReaderActivity.buildTextWindowSegments(
    startOffset: Int,
    endOffset: Int,
): List<ReaderSegment> {
        if (mStream.isEmpty()) return emptyList()
        val from = startOffset.coerceIn(0, mStream.length)
        val to = endOffset.coerceIn(from, mStream.length)
        if (from >= to) return emptyList()
        val view = ReaderSourceModel.build(
            kind = ReaderSourceKind.TEXT,
            sourceText = mSourceText,
            brailleScreenText = "",
            spans = mCellSpans,
            offset = from,
            count = to - from,
            currentUnit = unitForOffset(from),
            totalUnits = totalUnits(),
            stream = mStream,
        )
        return view.focusSegments.mapIndexed { i, text ->
            val offset = view.focusOffsets.getOrElse(i) { from }
            ReaderSegment(
                text = text,
                pageIndex = unitForOffset(offset),
                offset = offset,
                isParagraphStart = view.focusParagraphStarts.getOrElse(i) { true },
            )
        }
    }

    /** 窗口末尾补到下一个换行之后：最后一段保持完整，不把一句话切成两截。 */
internal fun extendWindowEnd(stream: CharSequence, offset: Int): Int {
        var end = offset.coerceIn(0, stream.length)
        while (end < stream.length && stream[end] != '\n') end++
        if (end < stream.length) end++
        return end
    }

    /** 单独一页的段落（页首铺满一整页），供窗口续装用。 */
internal fun BrailleReaderActivity.buildUnitSegments(u: Int, unit: Int): List<ReaderSegment> {
        val start = mPageOffsets.getOrElse(u) { mOffset }
        val pageEnd = BrailleFileDecoder.nextOffset(mStream, start, unit)
        val brailleText = BrailleFileDecoder.screenAt(
            mStream, start, mCellsPerLine, mLinesPerPage, preserveLayout = mPreserveLayout)
        val count = (pageEnd - start).coerceIn(1, unit)
        val view = ReaderSourceModel.build(
            kind = mSourceKind,
            sourceText = mSourceText,
            brailleScreenText = brailleText,
            spans = mCellSpans,
            offset = start,
            count = count,
            currentUnit = u,
            totalUnits = totalUnits(),
            // 原文流没有跨度表，也把流传进去：屏幕直接从流切片，并给每段标出真实偏移。
            stream = if (mSourceKind == ReaderSourceKind.TEXT) mStream else null,
        )
        return view.focusSegments.mapIndexed { i, text ->
            ReaderSegment(
                text = text,
                pageIndex = u,
                offset = view.focusOffsets.getOrElse(i) { start },
                isParagraphStart = view.focusParagraphStarts.getOrElse(i) { true },
            )
        }
    }

    /**
     * 正文滚到第 [index] 段成为首可见项：页号跟着它所属的页走。
     *
     * 只改 mOffset 与本页行表，**不重建段落**——重建会把滚动位置顶回去，
     * 跟手指抢。滚屏时「一页」只是分页刻度，行号从页首重新算。
     */
internal fun BrailleReaderActivity.onTopSegment(index: Int) {
        val seg = mWindowSegments.getOrNull(index) ?: return
        val unit = seg.pageIndex
        val target = seg.offset.coerceIn(0, maxOf(0, maxOffset()))
        if (unit == currentUnit() && target == mOffset) return
        // 只有往回退到倒数第二页之前才解除到头播报；往前滑贴在末尾的几页之间不复位。
        if (shouldReenableEndAnnounce(unit, currentUnit(), totalUnits())) mAnnouncedEnd = false
        mRawScreenHistory.clear()
        mOffset = target
        // 滚屏换了阅读位置：之前定位光标记的续读点不再代表当前内容。
        mRoutedCursorOffset = -1
        Log.i(BrailleReaderActivity.LOG_TAG, "scroll page: unit=$unit offset=$mOffset")
        refreshPageGeometry()
        updateUiState()
        if (mConnected) {
            sendToDisplay()
        }
        saveProgress()
    }

    /**
     * 读屏焦点真正落到第 [index] 段（无障碍焦点事件，不是普通列表滚动）：
     * 把 mOffset 同步到这一段的真实起点，同页内也更新，点显器跟着读屏走。
     */
internal fun BrailleReaderActivity.onAccessibilitySegment(index: Int) {
        val seg = mWindowSegments.getOrNull(index) ?: return
        val target = seg.offset.coerceIn(0, maxOf(0, maxOffset()))
        if (seg.pageIndex == currentUnit() && target == mOffset) return
        if (shouldReenableEndAnnounce(seg.pageIndex, currentUnit(), totalUnits())) mAnnouncedEnd = false
        mRawScreenHistory.clear()
        mOffset = target
        // 读屏焦点已把阅读位置挪到新段，旧的定位光标续读点作废。
        mRoutedCursorOffset = -1
        Log.i(BrailleReaderActivity.LOG_TAG,
            "focus segment: index=$index unit=${seg.pageIndex} offset=$mOffset")
        refreshPageGeometry()
        updateUiState()
        if (mConnected) {
            sendToDisplay()
        }
        saveProgress()
    }

/**
 * 是否允许播报「到文末」。
 *
 * 翻译仍在追加（[translating] = true）时，`totalUnits()` 只是当前已翻出的页数，
 * 后面还会陆续长出页面：此时贴到前沿不是书末，不报；同一文末也不重复刷。
 */
internal fun canAnnounceBookEnd(translating: Boolean, alreadyAnnounced: Boolean): Boolean =
    !translating && !alreadyAnnounced

/**
 * 是否复位「已报到文末」标记。只有**往回退**到倒数第二页之前才解除：
 * 往前滑贴着末尾的几页之间不复位，避免同一文末被反复播报。
 *
 * @param newUnit 新的首可见页；@param oldUnit 滑动前所在页；@param totalUnits 总页数
 */
internal fun shouldReenableEndAnnounce(newUnit: Int, oldUnit: Int, totalUnits: Int): Boolean =
    newUnit < oldUnit && newUnit < totalUnits - 2

internal fun BrailleReaderActivity.onNeedMoreSegments() {
        if (mStream.isEmpty()) return
        if (mSourceKind == ReaderSourceKind.TEXT) {
            appendTextWindow()
            return
        }
        val next = mWindowEndUnit + 1
        if (next >= totalUnits()) {
            handleWindowEnd()
            return
        }
        mWindowSegments = mWindowSegments + buildUnitSegments(next, readingUnit())
        mWindowEndUnit = next
        uiState = uiState.copy(focusSegments = mWindowSegments)
        Log.i(BrailleReaderActivity.LOG_TAG, "scroll window: +unit=$next size=${mWindowSegments.size}")
    }

    /** 原文流窗口已经铺到文末时：先去续认扫描件，再判断要不要报「已到文末」。 */
internal fun BrailleReaderActivity.handleWindowEnd() {
        // 扫描件还有没认的页：这次「到头」的滑动改成去认下一批，别报文末。
        if (continuePdfFeed()) return
        // 已到文末：贴着末尾再往前滑给一次到头播报；翻译未结束不报，同一文末不重复刷。
        if (canAnnounceBookEnd(mTranslating, mAnnouncedEnd)) {
            mAnnouncedEnd = true
            Log.i(BrailleReaderActivity.LOG_TAG, "page overflow: 到文末 unit=${currentUnit()} total=${totalUnits()}")
            announce(getString(R.string.braille_reader_at_end))
        }
    }

    /**
     * 原文流从已铺的位置继续往下接，直到铺满下一屏幕页。
     * 从 [mWindowEndOffset] 接而不是从下一页页首重来，避免窗口重叠重复。
     */
internal fun BrailleReaderActivity.appendTextWindow() {
        val start = mWindowEndOffset.coerceIn(0, mStream.length)
        if (start >= mStream.length) {
            handleWindowEnd()
            return
        }
        val fromUnit = unitForOffset(start)
        val nextEndUnit = (fromUnit + 1).coerceAtMost(totalUnits() - 1)
        val rawEnd = mPageOffsets.getOrElse(nextEndUnit + 1) { mStream.length }
        val end = extendWindowEnd(mStream, rawEnd)
        val more = buildTextWindowSegments(start, end)
        if (more.isEmpty()) {
            handleWindowEnd()
            return
        }
        mWindowSegments = mWindowSegments + more
        mWindowEndOffset = end
        mWindowEndUnit = unitForOffset((end - 1).coerceAtLeast(0))
        uiState = uiState.copy(focusSegments = mWindowSegments)
        Log.i(BrailleReaderActivity.LOG_TAG,
            "scroll window: +text $start..$end size=${mWindowSegments.size} unit=$mWindowEndUnit")
    }

    /** 只重算当前页的行表与行号（页号变了但不重铺正文时用）。 */
internal fun BrailleReaderActivity.refreshPageGeometry() {
        val unit = readingUnit()
        val pageStart = if (mStream.isEmpty()) mOffset
        else mPageOffsets.getOrElse(currentUnit()) { mOffset }
        val pageEnd = if (mStream.isEmpty()) pageStart
        else BrailleFileDecoder.nextOffset(mStream, pageStart, unit)
        mPageLineStarts = if (mStream.isEmpty()) intArrayOf(0)
        else BrailleFileDecoder.lineStarts(
            mStream, pageStart, mCellsPerLine, mLinesPerPage, pageEnd,
            preserveLayout = mPreserveLayout)
        Log.i(BrailleReaderActivity.LOG_TAG, "page geometry: unit=${currentUnit()} lines=${mPageLineStarts.size}")
        scrollState = scrollState.copy(
            lineIndex = mPageLineStarts.indexOfLast { it <= mOffset }.coerceAtLeast(0),
            lineCount = mPageLineStarts.size.coerceAtLeast(1),
        )
    }

/**
 * 出页装配：重算页内行表并铺屏、推点显器。
 *
 * @param viewportAtOffset 为 true 时屏幕从 [mOffset]（命中格）开始铺，而不是从所在的
 *   行首铺。只给书内查找用：点显器本就从 mOffset 起推，两边首字才能对上。
 *   默认 false，目录/书签/翻页/行滑块的观感与行号口径一个字都不变。
 */
internal fun BrailleReaderActivity.showPage(
    resetScroll: Boolean = true,
    viewportAtOffset: Boolean = false,
    announcePagePosition: Boolean = true,
) {
        // 换页就把光标收回第一方，别把上一页的方号带到新页。
        resetCursor()
        val unit = readingUnit()
        // 屏幕正文从**视口首行**开始铺满一整屏。
        // 视口首行取光标所在的那一行：光标停在页首时视口就是整页（与翻页观感完全一致），
        // 光标落在页内第 i 行时，视口从该行起铺，屏底自然接上下一页开头的正文，
        // 于是「下移一行」看起来就是整屏向上滚一行——滚屏，而页号仍由 mOffset 反查，
        // 章节、进度、点显器推送口径都不受影响。
        val pageStart = if (mStream.isEmpty()) mOffset
        else mPageOffsets.getOrElse(currentUnit()) { mOffset }
        // 本页末（截到词边界），用来界定「本页有哪些行」。
        val pageEnd = if (mStream.isEmpty()) pageStart
        else BrailleFileDecoder.nextOffset(mStream, pageStart, unit)
        // 本页每一行的起点（与屏幕折行同规则），供行进度条与「跳到第 N 行」。
        mPageLineStarts = if (mStream.isEmpty()) intArrayOf(0)
        else BrailleFileDecoder.lineStarts(
            mStream, pageStart, mCellsPerLine, mLinesPerPage, pageEnd,
            preserveLayout = mPreserveLayout)
        val lineIndex = mPageLineStarts.indexOfLast { it <= mOffset }.coerceAtLeast(0)
        // 默认从行首铺；书内查找打开 viewportAtOffset 时从命中格铺，与点显器同一起点。
        val viewStart = if (viewportAtOffset) {
            mOffset.coerceIn(pageStart, maxOf(pageStart, pageEnd - 1))
        } else {
            mPageLineStarts.getOrElse(lineIndex) { pageStart }
        }
        val brailleText = if (mStream.isEmpty()) {
            getString(R.string.braille_reader_hint)
        } else {
            // 不截页末：铺满一屏，允许越过页边界，跨页连续才叫滚屏。
            BrailleFileDecoder.screenAt(
                mStream, viewStart, mCellsPerLine, mLinesPerPage,
                preserveLayout = mPreserveLayout)
        }
        // 视口可见格数截到词边界：末行不会露出半个字（屏显还原同口径）。
        val end = if (mStream.isEmpty()) viewStart
        else BrailleFileDecoder.nextOffset(mStream, viewStart, unit)
        val count = (end - viewStart).coerceIn(1, unit)
        val view = ReaderSourceModel.build(
            kind = mSourceKind,
            sourceText = mSourceText,
            brailleScreenText = brailleText,
            spans = mCellSpans,
            offset = viewStart,
            count = count,
            currentUnit = currentUnit(),
            totalUnits = totalUnits(),
            stream = if (mSourceKind == ReaderSourceKind.TEXT) mStream else null,
        )
        mLastView = view
        // 正文列表的窗口：**本屏（视口首行起）的段**，再接后面几页的段。
        // 读屏焦点滑到页末最后一段时，后面必须有下一段可去，它才肯继续往下；
        // 窗口里已有后续页的段，焦点于是能一路滑过去，滚过页边界时页号自己前进，
        // 不需要「下一页」节点、也不需要双击。
        //
        // 第一页从 viewStart（视口首行）起而不是页首：硬件键逐行 / 长按翻页仍然
        // 是「整屏上移一行」，窗口跟着 viewStart 走，观感不变。
        if (mSourceKind == ReaderSourceKind.TEXT) {
            val rawEnd = mPageOffsets.getOrElse(
                currentUnit() + BrailleReaderActivity.WINDOW_PAGES) { mStream.length }
            val windowEnd = extendWindowEnd(mStream, rawEnd)
            mWindowSegments = buildTextWindowSegments(viewStart, windowEnd)
            mWindowEndOffset = windowEnd
            mWindowEndUnit = windowEnd.let { if (it > 0) unitForOffset(it - 1) else currentUnit() }
        } else {
            mWindowSegments = view.focusSegments.mapIndexed { i, text ->
                ReaderSegment(
                    text = text,
                    pageIndex = currentUnit(),
                    offset = view.focusOffsets.getOrElse(i) { viewStart },
                    isParagraphStart = view.focusParagraphStarts.getOrElse(i) { true },
                )
            } +
                buildWindowSegment(currentUnit() + 1, BrailleReaderActivity.WINDOW_PAGES - 1)
            mWindowEndUnit = (currentUnit() + BrailleReaderActivity.WINDOW_PAGES - 1)
                .coerceAtMost(totalUnits() - 1)
            mWindowEndOffset = mPageOffsets.getOrElse(mWindowEndUnit + 1) { mStream.length }
        }
        uiState = uiState.copy(
            readerText = view.displayText,
            focusSegments = mWindowSegments,
        )
        scrollState = scrollState.copy(
            lineIndex = lineIndex,
            lineCount = mPageLineStarts.size.coerceAtLeast(1),
            // 只有用户自己换页/跳行才回顶；翻译推进导致页表重建、滚屏引起页号变化都不回顶。
            scrollToken = if (resetScroll) scrollState.scrollToken + 1 else scrollState.scrollToken,
        )
        // 翻页后自动同步点显器，省去盲文用户每次手动点「发送点显」。
        // 显式换页/跳行直推；翻译推进、页表重建这类同页重铺按页节流，不重复推屏。
        if (mConnected) {
            if (resetScroll) sendToDisplay() else pushDisplayThrottled()
        }
        updateUiState()
        val unitIndex = currentUnit()
        if (unitIndex != mAnnouncedUnit) {
            mAnnouncedUnit = unitIndex
            if (announcePagePosition) {
                // 翻页只报位置，不报点位：首段那行是盲文点位，念出来只是一串「一二三」，
                // 对盲文用户没有信息量，正文本来就在点显器上。
                val pos = pagePositionSpeech()
                if (pos.isNotEmpty()) announce(pos)
            }
        }
        // 翻页、逐行、跳章都记一次进度（去抖 900ms）：只靠退到后台时 flush，
        // 进程被系统回收那一次就白读了。位置精确到方，恢复时点显器从那方起推。
        saveProgress()
    }

/**
 * 说话用的页位置：只给「第 N 页」，不带方数、不带点位。
 *
 * 连点显器时报页码（`第 3 / 120 页`），未连时报段号（与滑块同口径）。
 */
internal fun BrailleReaderActivity.pagePositionSpeech(): String {
        if (mStream.isEmpty()) return ""
        return if (mConnected) {
            if (usesPdfPageNumbers()) {
                getString(R.string.braille_reader_page_only, currentPdfPageNumber(), pdfTotalPages())
            } else {
                getString(R.string.braille_reader_page_only, currentUnit() + 1, totalUnits())
            }
        } else {
            scrollState.pageInfo
        }
    }

internal fun BrailleReaderActivity.updateUiState() {
        val hasContent = mStream.isNotEmpty()
        val unit = readingUnit()
        val view = mLastView
        val pdfPager = hasContent && usesPdfPageNumbers()
        val pageInfo = if (!hasContent) {
            ""
        } else if (mConnected) {
            // 连上点显器时把驱动上报的方数一并显示，
            // 万一某设备上报不准，一眼就能看出是驱动问题而非阅读器问题。
            getString(R.string.braille_reader_page_cells,
                currentUnit() + 1, totalUnits(), mDisplayCells)
        } else {
            // 页码已交给滑块（照桌面读法「第 N 页 共 M 页」），这里只留段号，
            // 百分比随页码一起去掉——它是页内行的比例，滑块管页之后没有意义。
            val sourcePos = if (mSourceKind == ReaderSourceKind.TEXT &&
                view != null && view.paragraphCount > 0
            ) {
                getString(R.string.braille_reader_source_position,
                    view.paragraphIndex + 1, view.paragraphCount)
            } else ""
            sourcePos
        }
        val rawFont = SettingsStore.get(this)
            .getInt(BrailleReaderActivity.KEY_READER_FONT_SP, BrailleReaderActivity.DEFAULT_READER_FONT_SP)
        val fontSp = BrailleReaderActivity.FONT_SIZES.firstOrNull { it == rawFont } ?: BrailleReaderActivity.DEFAULT_READER_FONT_SP
        scrollState = scrollState.copy(
            pageInfo = pageInfo,
            pageIndex = if (pdfPager) currentPdfPageNumber() - 1 else currentUnit(),
            pageCount = if (pdfPager) pdfTotalPages() else totalUnits(),
        )
        uiState = uiState.copy(
            fontSizeSp = fontSp,
            indentParagraphs = mSourceKind == ReaderSourceKind.TEXT,
            hasContent = hasContent,
            prevEnabled = hasContent && mOffset > 0,
            nextEnabled = hasContent && mOffset + unit <= maxOffset(),
            tocEnabled = hasContent,
            bookmarkEnabled = hasContent,
            gotoEnabled = hasContent,
            exportEnabled = hasContent,
            // 盲文文件本来就不翻译，翻译菜单只在明眼文字书上有意义。
            translateEnabled = hasContent && mSourceKind == ReaderSourceKind.TEXT,
            moreEnabled = hasContent,
        )
    }
