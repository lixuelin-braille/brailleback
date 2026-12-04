/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 阅读器目录 / 书签 / 跳页 / 跳行 / 字号弹窗，以及书签按文件 URI 的持久化。
 * 同包扩展函数，状态字段仍留在 BrailleReaderActivity；不引入 DI 框架。
 */

package com.linxi.brailleback

import android.content.Context
import android.util.Log
import android.widget.Toast
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.compose.ReaderDialog
import com.linxi.brailleback.reader.ReaderChapterNumbers
import com.linxi.brailleback.reader.ReaderChapters
import kotlin.math.min

    /**
     * 目录：优先按书自己的章节标题（「第X章」「序言」「尾声」…）列，识别不到才按页分组。
     *
     * 早先一律按 10 页一组：一本 300 万字的书页数上万，目录变成上万条「第 1-10 页」，
     * 听下来全是页码，没有任何能用来找内容的线索。章节标题是书自己给的结构，
     * 出发点是「第几章 什么题目」，比页码有用得多。
     */
internal fun BrailleReaderActivity.showToc() {
        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        val table = mCellSpans as? CellPositionSource
        if (mSourceKind == ReaderSourceKind.TEXT && table != null) {
            val chapters = ReaderChapters.detect(mSourceText)
            if (chapters.size >= 2) {
                val targets = mapChaptersToStream(chapters, table)
                if (targets.size == chapters.size) {
                    val groups = ReaderChapters.group(chapters)
                    // 目标偏移就是章节在阅读流里的起点，当前章直接按偏移比较，
                    // 不再依赖逐格源下标；可读文本流本来就没有盲文码位。
                    val currentChapter = currentChapterForOffset(targets, mOffset)
                    mTocChapters = chapters
                    mTocTargets = targets
                    mTocGroups = if (groups.size > 1) groups else emptyList()
                    mTocBlocks = emptyList()
                    mTocBackDialog = null
                    mTocJumpBackDialog = null
                    if (mTocGroups.size > 1) {
                        showVolumeList(currentChapter)
                        Log.d(BrailleReaderActivity.LOG_TAG,
                            "toc: volumes=${mTocGroups.size} chapters=${chapters.size} " +
                                "focus=${groupIndexForChapter(mTocGroups, currentChapter)}")
                        return
                    }
                    if (chapters.size > ReaderChapters.DEFAULT_BLOCK_SIZE) {
                        mTocBlocks = ReaderChapters.blocks(chapters)
                        showTopLevelBlocks(currentChapter)
                        Log.d(BrailleReaderActivity.LOG_TAG,
                            "toc: blocks=${mTocBlocks.size} chapters=${chapters.size} " +
                                "focus=${blockIndexForChapter(mTocBlocks, currentChapter)}")
                        return
                    }
                    readerDialog = ReaderDialog.Toc(
                        getString(R.string.braille_reader_toc_title),
                        chapters.mapIndexed { index, chapter ->
                            chapter.title + currentSuffixIf(index == currentChapter)
                        },
                        targets,
                        focusIndex = currentChapter)
                    Log.d(BrailleReaderActivity.LOG_TAG,
                        "toc: flat chapters=${chapters.size} focus=$currentChapter")
                    return
                }
            }
        }
        showPageGroupedToc(table)
    }

    /** 卷列表：几百卷的出版合集也只铺这一级，不把章节全塞进来。 */
private fun BrailleReaderActivity.showVolumeList(currentChapter: Int) {
        mTocBackDialog = null
        val currentVolume = groupIndexForChapter(mTocGroups, currentChapter)
        readerDialog = ReaderDialog.TocVolumes(
            getString(R.string.braille_reader_toc_title),
            volumeLabels(),
            mTocGroups.indices.toList(),
            focusIndex = currentVolume)
    }

    /** 没有卷、但章数超过一块：先铺「第1-200章」这种块目录。 */
private fun BrailleReaderActivity.showTopLevelBlocks(currentChapter: Int) {
        mTocBackDialog = null
        val currentBlock = blockIndexForChapter(mTocBlocks, currentChapter)
        readerDialog = ReaderDialog.TocBlocks(
            getString(R.string.braille_reader_toc_title),
            mTocBlocks.mapIndexed { index, block ->
                blockLabel(block) + currentSuffixIf(index == currentBlock)
            },
            mTocBlocks.indices.toList(),
            focusIndex = currentBlock,
            volumeIndex = -1)
    }

    private fun BrailleReaderActivity.blockIndexForChapter(
        blocks: List<ReaderChapters.TocGroup>,
        chapterIndex: Int,
    ): Int = groupIndexForChapter(blocks, chapterIndex)

    private fun BrailleReaderActivity.blockLabel(group: ReaderChapters.TocGroup): String =
        getString(R.string.braille_reader_toc_group_item, group.title, group.count)


    /** 当前阅读位置之前已经走过多少盲文格，再换算成原文下标。 */
internal fun BrailleReaderActivity.sourceCharAtOffset(
        offset: Int,
        table: CellPositionSource?,
    ): Int? {
        if (table == null || mSourceKind != ReaderSourceKind.TEXT) return null
        var cells = 0
        val end = offset.coerceIn(0, mStream.length)
        for (i in 0 until end) {
            if (mStream[i].code in 0x2800..0x28FF) cells++
        }
        // 位置正落在一格盲文上时用这一格，而不是它前面那一格；否则用前一格。
        val cell = if (end < mStream.length && mStream[end].code in 0x2800..0x28FF) {
            cells
        } else {
            cells - 1
        }
        if (cell < 0) {
            return if (table.size > 0) table.charPosAt(0) else mSourceText.length
        }
        if (cell >= table.size) return mSourceText.length
        return table.charPosAt(cell)
    }

    internal fun BrailleReaderActivity.currentChapterIndex(
        chapters: List<ReaderChapters.Chapter>,
        table: CellPositionSource?,
    ): Int {
        // 目录目标已经是阅读流偏移，直接按偏移找当前章；
        // 可读文本流没有盲文码位，逐格映射会全部落空。
        if (mTocTargets.size != chapters.size) return -1
        return currentChapterForOffset(mTocTargets, mOffset)
    }

    /** 当前偏移落在哪一章；在第一章标题之前也算第一章，避免开书时目录没有“当前”。 */
internal fun currentChapterForOffset(targets: List<Int>, offset: Int): Int {
        if (targets.isEmpty()) return -1
        val index = targets.indexOfLast { it <= offset }
        return if (index >= 0) index else 0
    }

    internal fun BrailleReaderActivity.groupIndexForChapter(
        groups: List<ReaderChapters.TocGroup>,
        chapterIndex: Int,
    ): Int {
        if (chapterIndex < 0) return -1
        return groups.indexOfFirst {
            chapterIndex >= it.startIndex && chapterIndex < it.startIndex + it.count
        }
    }

    internal fun BrailleReaderActivity.currentSuffixIf(current: Boolean): String =
        if (current) getString(R.string.braille_reader_toc_current_suffix) else ""

    /** 卷目录一条的朗读文本：「第 2 卷 落难江湖，共 8 章」；卷前的那些章念「开头，共 N 章」。 */
internal fun BrailleReaderActivity.volumeLabel(group: ReaderChapters.TocGroup): String =
        getString(R.string.braille_reader_toc_group_item, volumeTitle(group), group.count)

internal fun BrailleReaderActivity.volumeTitle(group: ReaderChapters.TocGroup): String =
        if (group.isHead) getString(R.string.braille_reader_toc_head) else group.title

    /**
     * 选中某个卷：
     * - 卷里章数不多：直接进章列表；
     * - 卷里几千章：先进「第1-200章」这种块列表，再进具体章节。
     *
     * 每一级都把上一级弹窗原样存进 [mTocBackDialog]，返回时焦点落回原处。
     */
internal fun BrailleReaderActivity.openVolumeChapters(groupIndex: Int) {
        val group = mTocGroups.getOrNull(groupIndex) ?: return
        val end = (group.startIndex + group.count).coerceAtMost(
            min(mTocChapters.size, mTocTargets.size))
        if (group.startIndex !in 0 until end) return
        val table = mCellSpans as? CellPositionSource
        val currentChapter = if (table != null) {
            currentChapterIndex(mTocChapters, table)
        } else {
            -1
        }
        val back = ReaderDialog.TocVolumes(
            getString(R.string.braille_reader_toc_title),
            volumeLabels(),
            mTocGroups.indices.toList(),
            focusIndex = groupIndex)
        if (group.count > ReaderChapters.DEFAULT_BLOCK_SIZE) {
            mTocBlocks = ReaderChapters.blocks(
                mTocChapters, group.startIndex, end, ReaderChapters.DEFAULT_BLOCK_SIZE)
            mTocBackDialog = back
            val currentBlock = blockIndexForChapter(mTocBlocks, currentChapter)
            val labels = ArrayList<String>(mTocBlocks.size + 1)
            val indexes = ArrayList<Int>(mTocBlocks.size + 1)
            labels.add(getString(R.string.braille_reader_toc_back_to_volumes))
            indexes.add(ReaderDialog.TOC_BACK)
            var focus = 0
            mTocBlocks.forEachIndexed { index, block ->
                val isCurrent = index == currentBlock
                labels.add(blockLabel(block) + currentSuffixIf(isCurrent))
                indexes.add(index)
                if (isCurrent) focus = labels.size - 1
            }
            readerDialog = ReaderDialog.TocBlocks(
                volumeTitle(group), labels, indexes, focusIndex = focus,
                volumeIndex = groupIndex)
            return
        }
        showChapterList(
            group.startIndex, end, volumeTitle(group), currentChapter,
            back, getString(R.string.braille_reader_toc_back_to_volumes))
    }

    /** 选中一个分块：只铺这一块的 200 章，焦点落到当前章。 */
internal fun BrailleReaderActivity.openBlockChapters(blockIndex: Int) {
        val block = mTocBlocks.getOrNull(blockIndex) ?: return
        val end = (block.startIndex + block.count).coerceAtMost(
            min(mTocChapters.size, mTocTargets.size))
        if (block.startIndex !in 0 until end) return
        val blocksDialog = readerDialog as? ReaderDialog.TocBlocks ?: return
        val back = blocksDialog.copy(
            focusIndex = blockIndex + if (blocksDialog.volumeIndex >= 0) 1 else 0)
        mTocBackDialog = back
        val table = mCellSpans as? CellPositionSource
        val currentChapter = if (table != null) {
            currentChapterIndex(mTocChapters, table)
        } else {
            -1
        }
        showChapterList(
            block.startIndex, end, block.title, currentChapter,
            back, getString(R.string.braille_reader_toc_back_to_blocks))
    }

    private fun BrailleReaderActivity.showChapterList(
        startIndex: Int,
        endIndex: Int,
        title: String,
        currentChapter: Int,
        back: ReaderDialog,
        backLabel: String,
    ) {
        val labels = ArrayList<String>(endIndex - startIndex + 1)
        val targets = ArrayList<Int>(endIndex - startIndex + 1)
        labels.add(backLabel)
        targets.add(ReaderDialog.TOC_BACK)
        var focus = -1
        for (i in startIndex until endIndex) {
            val isCurrent = i == currentChapter
            labels.add(mTocChapters[i].title + currentSuffixIf(isCurrent))
            targets.add(mTocTargets[i])
            if (isCurrent) focus = labels.size - 1
        }
        mTocBackDialog = back
        readerDialog = ReaderDialog.TocChapters(
            title, labels, targets,
            volumeIndex = (back as? ReaderDialog.TocVolumes)?.focusIndex
                ?: (back as? ReaderDialog.TocBlocks)?.volumeIndex ?: -1,
            focusIndex = focus)
    }

    /** 从章列表 / 块列表回到上一级，原样恢复之前的焦点。 */
internal fun BrailleReaderActivity.restoreTocBack() {
        val back = mTocBackDialog
        mTocBackDialog = null
        readerDialog = back
    }

    /** 从章列表回到卷列表，并把焦点落在刚才那一卷上。 */
internal fun BrailleReaderActivity.backToVolumeList(volumeIndex: Int) {
        if (mTocGroups.isEmpty()) {
            readerDialog = null
            return
        }
        readerDialog = ReaderDialog.TocVolumes(
            getString(R.string.braille_reader_toc_title),
            volumeLabels(),
            mTocGroups.indices.toList(),
            focusIndex = volumeIndex.coerceIn(0, mTocGroups.size - 1))
    }

    /** 卷列表每条朗读文本；当前阅读所在卷带「，当前」。 */
internal fun BrailleReaderActivity.volumeLabels(): List<String> {
        val table = mCellSpans as? CellPositionSource
        val chapter = if (table != null) currentChapterIndex(mTocChapters, table) else -1
        val current = groupIndexForChapter(mTocGroups, chapter)
        return mTocGroups.mapIndexed { index, group ->
            volumeLabel(group) + currentSuffixIf(index == current)
        }
    }

    /**
     * 逐章起点映射到盲文流偏移：走一遍流，格序号对应的源字符下标一越过章节起点
     * 就记下当前流位置。整本只扫一次，不按章重复扫。
     */
internal fun BrailleReaderActivity.mapChaptersToStream(
        chapters: List<ReaderChapters.Chapter>,
        table: CellPositionSource,
    ): List<Int> {
        // 可读文本的阅读流是汉字/字母，不是盲文码位。老逻辑只数 0x2800 段，
        // 一本中文书会一格都数不到，所有章节都落到文末。先按标题在流里找。
        if (!hasBrailleCells()) return mapChaptersByText(chapters)

        val targets = ArrayList<Int>(chapters.size)
        var chapter = 0
        var cells = 0
        for (i in mStream.indices) {
            val c = mStream[i]
            if (c.code !in 0x2800..0x28FF) continue
            val charPos = if (cells < table.size) table.charPosAt(cells) else Int.MAX_VALUE
            while (chapter < chapters.size && charPos >= chapters[chapter].startChar) {
                targets.add(i)
                chapter++
            }
            cells++
            if (chapter >= chapters.size) break
        }
        // 剩下没找到的（章节在流的末尾之外，例如还没翻到）落在文末。
        while (targets.size < chapters.size) targets.add(maxOffset())
        return targets
    }

    /** 阅读流开头有没有盲文码位；有就按逐格源下标，没就按标题找。 */
    private fun BrailleReaderActivity.hasBrailleCells(): Boolean {
        val end = min(mStream.length, 512)
        for (i in 0 until end) {
            if (mStream[i].code in 0x2800..0x28FF) return true
        }
        return false
    }

    /**
     * 可读文本流按标题定位。先从章节在源文里的起点附近找，
     * 避开目录页里同名的旧条目；找不到再退回上一个目标之后找。
     */
    private fun BrailleReaderActivity.mapChaptersByText(
        chapters: List<ReaderChapters.Chapter>,
    ): List<Int> {
        val text = mStream as? String ?: mStream.toString()
        return chapterTextOffsets(text, chapters, maxOffset())
    }

    /**
     * 可读文本流按标题定位。先从章节在源文里的起点附近找，
     * 避开目录页里同名的旧条目；找不到再退回上一个目标之后找。
     * 拆成纯函数，便于单测目录页重复、章节密集等情况。
     */
internal fun chapterTextOffsets(
        text: String,
        chapters: List<ReaderChapters.Chapter>,
        maxOffset: Int,
    ): List<Int> {
        var cursor = 0
        return chapters.map { chapter ->
            val title = chapter.title.trim()
            val hint = chapter.startChar.coerceIn(0, text.length)
            var from = maxOf(cursor, hint)
            var at = if (title.isEmpty()) -1 else text.indexOf(title, from)
            if (at < 0 && hint > 0 && title.isNotEmpty()) {
                at = text.indexOf(title, maxOf(0, hint - 300))
            }
            val target = when {
                at >= 0 -> at
                hint >= text.length -> maxOffset
                else -> hint
            }
            cursor = maxOf(cursor, target + title.length)
            target
        }
    }

    /** 兜底目录：按页分组，条目数控制在 [BrailleReaderActivity.TOC_MAX_ENTRIES] 以内，尽量带上首行预览。 */
internal fun BrailleReaderActivity.showPageGroupedToc(table: CellPositionSource?) {
        mTocChapters = emptyList()
        mTocGroups = emptyList()
        mTocTargets = emptyList()
        mTocBlocks = emptyList()
        mTocBackDialog = null
        mTocJumpBackDialog = null
        val total = totalUnits()
        val step = maxOf(BrailleReaderActivity.TOC_PAGE_STEP, (total + BrailleReaderActivity.TOC_MAX_ENTRIES - 1) / BrailleReaderActivity.TOC_MAX_ENTRIES)
        val labels = ArrayList<String>()
        val targets = ArrayList<Int>()
        var currentGroup = -1
        var u = 0
        while (u < total) {
            val last = min(u + step, total) - 1
            val preview = pagePreview(u, table)
            val base = if (preview.isEmpty()) {
                getString(R.string.braille_reader_toc_item, u + 1, last + 1)
            } else {
                getString(R.string.braille_reader_toc_item_preview,
                    u + 1, last + 1, preview)
            }
            if (currentUnit() in u..last) {
                currentGroup = labels.size
                labels.add(base + getString(R.string.braille_reader_toc_current_suffix))
            } else {
                labels.add(base)
            }
            targets.add(mPageOffsets.getOrElse(u) { 0 })
            u = last + 1
        }
        readerDialog = ReaderDialog.Toc(
            getString(R.string.braille_reader_toc_title), labels, targets,
            focusIndex = currentGroup)
    }

    /**
     * 某组页的首行预览（原文）。只有翻译流（有逐格源表）才给得出汉字；
     * 纯盲文文件没有原文，预览留空，让标签只显示页范围，免得念一串点位。
     */
internal fun BrailleReaderActivity.pagePreview(unit: Int, table: CellPositionSource?): String {
        if (table == null || mSourceKind != ReaderSourceKind.TEXT) return ""
        val startOffset = mPageOffsets.getOrElse(unit) { 0 }
        val charPos = sourceCharAtOffset(startOffset, table) ?: return ""
        if (charPos !in mSourceText.indices) return ""
        val sb = StringBuilder()
        var i = charPos
        // 取到换行或够长为止，跳过缩进空格
        while (i < mSourceText.length && sb.length < BrailleReaderActivity.PREVIEW_CHARS) {
            val c = mSourceText[i]
            if (c == '\n' || c == '\r') break
            if (c != '\u3000' && c != ' ') sb.append(c)
            i++
        }
        return sb.toString()
    }

internal fun BrailleReaderActivity.onTocPicked(which: Int) {
        when (val dialog = readerDialog) {
            is ReaderDialog.Toc -> {
                readerDialog = null
                val target = dialog.targets.getOrNull(which) ?: return
                if (target >= 0) jumpToOffset(target)
            }
            is ReaderDialog.TocVolumes -> {
                val groupIndex = dialog.groupIndexes.getOrNull(which) ?: return
                openVolumeChapters(groupIndex)
            }
            is ReaderDialog.TocBlocks -> {
                val blockIndex = dialog.groupIndexes.getOrNull(which) ?: return
                if (blockIndex == ReaderDialog.TOC_BACK) {
                    restoreTocBack()
                } else {
                    openBlockChapters(blockIndex)
                }
            }
            is ReaderDialog.TocChapters -> {
                val target = dialog.targets.getOrNull(which) ?: return
                if (target == ReaderDialog.TOC_BACK) {
                    restoreTocBack()
                    return
                }
                readerDialog = null
                if (target >= 0) jumpToOffset(target)
            }
            else -> return
        }
    }

    /** 打开「跳到第几章」输入框，记住原来的目录，取消时恢复。 */
internal fun BrailleReaderActivity.showTocJumpDialog() {
        val current = readerDialog
        if (current !is ReaderDialog.Toc &&
            current !is ReaderDialog.TocVolumes &&
            current !is ReaderDialog.TocBlocks &&
            current !is ReaderDialog.TocChapters
        ) {
            return
        }
        mTocJumpBackDialog = current
        readerDialog = ReaderDialog.TocJump(
            getString(R.string.braille_reader_toc_jump_title),
            getString(R.string.braille_reader_toc_jump_hint))
    }

internal fun BrailleReaderActivity.onTocJumpCancel() {
        readerDialog = mTocJumpBackDialog
        mTocJumpBackDialog = null
    }

    /**
     * 章节号直达。
     *
     * 先在当前卷里找，避免多卷书里每卷都有的「第123章」跳错卷；
     * 当前卷没有或全书只有一组时再全局找。全局仍有多个同号章节时，
     * 弹一个候选列表让用户选，而不是静默选第一条。
     */
internal fun BrailleReaderActivity.onTocJumpConfirmed(raw: String) {
        val number = ReaderChapterNumbers.parseInput(raw)
        if (number == null) {
            Toast.makeText(this, R.string.braille_reader_toc_jump_invalid,
                Toast.LENGTH_SHORT).show()
            return
        }
        val table = mCellSpans as? CellPositionSource
        val currentChapter = if (table != null) {
            currentChapterIndex(mTocChapters, table)
        } else {
            -1
        }
        val allMatches = mTocChapters.indices.filter {
            ReaderChapterNumbers.parseChapterNumber(mTocChapters[it].title) == number
        }
        if (allMatches.isEmpty()) {
            Toast.makeText(this, getString(
                R.string.braille_reader_toc_jump_not_found, number),
                Toast.LENGTH_SHORT).show()
            return
        }
        val currentVolume = groupIndexForChapter(mTocGroups, currentChapter)
        val inCurrentVolume = if (currentVolume >= 0) {
            val group = mTocGroups[currentVolume]
            allMatches.firstOrNull {
                it >= group.startIndex && it < group.startIndex + group.count
            }
        } else {
            null
        }
        val target = inCurrentVolume ?: allMatches.singleOrNull() ?: run {
            showTocJumpCandidates(number, allMatches)
            return
        }
        mTocJumpBackDialog = null
        mTocBackDialog = null
        readerDialog = null
        jumpToOffset(mTocTargets.getOrElse(target) { maxOffset() })
    }

    private fun BrailleReaderActivity.showTocJumpCandidates(
        number: Int,
        matches: List<Int>,
    ) {
        val table = mCellSpans as? CellPositionSource
        val currentChapter = if (table != null) {
            currentChapterIndex(mTocChapters, table)
        } else {
            -1
        }
        val labels = matches.map { index ->
            val chapter = mTocChapters[index].title
            val volume = groupIndexForChapter(mTocGroups, index)
            if (volume >= 0) {
                "${volumeTitle(mTocGroups[volume])} · $chapter"
            } else {
                chapter
            } + currentSuffixIf(index == currentChapter)
        }
        readerDialog = ReaderDialog.Toc(
            getString(R.string.braille_reader_toc_jump_multiple, number),
            labels,
            matches.map { mTocTargets.getOrElse(it) { maxOffset() } })
    }

    /** 书签：尚无书签时直接把当前页加为书签，否则弹出列表供跳转/删除。 */
internal fun BrailleReaderActivity.showBookmarks() {
        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        val offsets = loadBookmarkOffsets()
        if (offsets.isEmpty()) {
            addBookmark()
            return
        }
        val labels = offsets.map { offsetLabel(it) }
        readerDialog = ReaderDialog.Bookmarks(
            getString(R.string.braille_reader_bookmarks_title), labels, offsets)
    }

internal fun BrailleReaderActivity.onBookmarkPicked(which: Int) {
        val dialog = readerDialog as? ReaderDialog.Bookmarks ?: return
        readerDialog = null
        if (which in dialog.offsets.indices) jumpToOffset(dialog.offsets[which])
    }

internal fun BrailleReaderActivity.onBookmarkDeleteRequested() {
        val dialog = readerDialog as? ReaderDialog.Bookmarks ?: return
        showDeleteBookmark(dialog.offsets)
    }

internal fun BrailleReaderActivity.onBookmarkClearRequested() {
        clearBookmarks()
        readerDialog = null
    }

    /** 删除单条书签。 */
internal fun BrailleReaderActivity.showDeleteBookmark(offsets: List<Int>) {
        val labels = offsets.map { offsetLabel(it) }
        readerDialog = ReaderDialog.DeleteBookmark(
            getString(R.string.braille_reader_bm_delete), labels, offsets)
    }

internal fun BrailleReaderActivity.onDeletePicked(which: Int) {
        val dialog = readerDialog as? ReaderDialog.DeleteBookmark ?: return
        val remaining = dialog.offsets.toMutableList().also { it.removeAt(which) }
        saveBookmarkOffsets(remaining)
        readerDialog = null
        Toast.makeText(this, R.string.braille_reader_bm_deleted,
            Toast.LENGTH_SHORT).show()
    }

internal fun BrailleReaderActivity.addBookmark() {
        val offsets = loadBookmarkOffsets()
        if (offsets.contains(mOffset)) {
            Toast.makeText(this, getString(R.string.braille_reader_bm_exists,
                currentUnit() + 1), Toast.LENGTH_SHORT).show()
            return
        }
        offsets.add(mOffset)
        offsets.sort()
        saveBookmarkOffsets(offsets)
        Toast.makeText(this, getString(R.string.braille_reader_bm_added,
            currentUnit() + 1), Toast.LENGTH_SHORT).show()
    }

    /** 跳到书签位置：落到该位置所在那一串盲文的词首，不劈字。 */
internal fun BrailleReaderActivity.jumpToOffset(offset: Int) {
        if (mStream.isEmpty()) return
        mOffset = BrailleFileDecoder.wordStartAtOrBefore(
            mStream, offset.coerceIn(0, maxOffset()))
        showPage()
    }

internal fun BrailleReaderActivity.offsetLabel(offset: Int): String =
        getString(R.string.braille_reader_bm_item,
            unitForOffset(offset) + 1, previewAt(offset))

    /** 取某偏移处的一行预览（去掉首尾空白方，按词边界截断，不劈字）。 */
internal fun BrailleReaderActivity.previewAt(offset: Int): String {
        val line = BrailleFileDecoder.screenAt(mStream, offset, mCellsPerLine, 1)
            .trim('\u2800')
        return BrailleFileDecoder.cutAtBoundary(line, BrailleReaderActivity.PREVIEW_CELLS)
    }

internal fun BrailleReaderActivity.clearBookmarks() {
        getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(bookmarkKey()).apply()
        Toast.makeText(this, R.string.braille_reader_bm_cleared, Toast.LENGTH_SHORT).show()
    }

    /** 跳到指定页（阅读单元序号，从 1 开始）。 */
internal fun BrailleReaderActivity.showGotoDialog() {
        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        readerDialog = ReaderDialog.Goto(
            getString(R.string.braille_reader_goto_title),
            getString(R.string.braille_reader_goto_hint, totalUnits()))
    }

internal fun BrailleReaderActivity.onGotoConfirmed(n: Int) {
        readerDialog = null
        if (n in 1..totalUnits()) {
            gotoUnit(n - 1)
        }
    }

    /**
     * 跳到本页第 [index] 行（0 基）。只在本页范围内动，不跨页：
     * 行进度条说的是「这一页有几行」，拖到底就是本页最后一行。
     */
internal fun BrailleReaderActivity.moveToPageLine(index: Int) {
        if (mStream.isEmpty() || mPageLineStarts.isEmpty()) return
        val i = index.coerceIn(0, mPageLineStarts.size - 1)
        val target = mPageLineStarts[i]
        if (target == mOffset) return
        Log.i(BrailleReaderActivity.LOG_TAG, "page line: -> $i offset=${mOffset} -> $target")
        mOffset = target
        sendToDisplay()
        showPage(resetScroll = true)
        saveProgress()
    }

    /**
     * 行滑块走到头还继续往前（[delta] = +1 下一页 / -1 上一页）：直接翻页，
     * 新页仍从第 1 行起铺。滚屏时拖到本页最后一行再往前，就顺势滚进下一页，
     * 不会像以前那样卡在页末一动不动。
     */
internal fun BrailleReaderActivity.onLineOverflow(delta: Int) {
        if (mStream.isEmpty()) return
        val target = (currentUnit() + delta).coerceIn(0, (totalUnits() - 1).coerceAtLeast(0))
        if (target == currentUnit()) {
            val msg = if (delta > 0) R.string.braille_reader_last_page else R.string.braille_reader_first_page
            Log.i(BrailleReaderActivity.LOG_TAG, "page overflow: 到头了 delta=$delta unit=${currentUnit()}")
            announce(getString(msg))
            return
        }
        Log.i(BrailleReaderActivity.LOG_TAG, "page overflow: delta=$delta unit ${currentUnit()} -> $target")
        gotoUnit(target)
    }

internal fun BrailleReaderActivity.showPageLineDialog() {        if (mStream.isEmpty()) {
            toastNoContent()
            return
        }
        readerDialog = ReaderDialog.PageLine(
            getString(R.string.braille_reader_page_line_title),
            getString(
                R.string.braille_reader_page_line_hint,
                mPageLineStarts.size.coerceAtLeast(1),
            ),
        )
    }

    /** 数字输入确认：用户说的是「第 10 行」，从 1 开始。 */
internal fun BrailleReaderActivity.onPageLineConfirmed(n: Int) {
        readerDialog = null
        if (n in 1..mPageLineStarts.size.coerceAtLeast(1)) {
            moveToPageLine(n - 1)
        }
    }

internal fun BrailleReaderActivity.showFontSizeDialog() {
        val labels = BrailleReaderActivity.FONT_SIZES.map {
            getString(R.string.braille_reader_font_size_item, it)
        }
        readerDialog = ReaderDialog.FontSize(
            getString(R.string.braille_reader_font_size_title), labels)
    }

internal fun BrailleReaderActivity.onFontSizePicked(index: Int) {
        readerDialog = null
        val size = BrailleReaderActivity.FONT_SIZES.getOrElse(index) { BrailleReaderActivity.DEFAULT_READER_FONT_SP }
        SettingsStore.get(this).edit()
            .putInt(BrailleReaderActivity.KEY_READER_FONT_SP, size)
            .apply()
        updateUiState()
    }

internal fun BrailleReaderActivity.toastNoContent() {
        Toast.makeText(this, R.string.braille_reader_no_content, Toast.LENGTH_SHORT).show()
    }

    /**
     * 书签按文件 URI 隔离存储，值为**字符偏移**。
     * 存偏移是为了让屏幕尺寸或点显器方数变化引起重排后仍能定位到原处。
     */
internal fun BrailleReaderActivity.bookmarkKey(): String = BrailleReaderActivity.KEY_BM_PREFIX + (mFileUri?.toString() ?: "")

internal fun BrailleReaderActivity.loadBookmarkOffsets(): MutableList<Int> {
        val raw = getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(bookmarkKey(), null) ?: return ArrayList()
        return raw.mapNotNull { it.toIntOrNull() }.toMutableList().also { it.sort() }
    }

internal fun BrailleReaderActivity.saveBookmarkOffsets(offsets: List<Int>) {
        getSharedPreferences(BrailleReaderActivity.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putStringSet(bookmarkKey(), offsets.map { it.toString() }.toSet())
            .apply()
    }
