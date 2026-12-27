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
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject

/** 目录章节检测后台任务：重复打开目录取消上一次，过期结果不再落地。 */
private var tocDetectJob: Job? = null

/** 目录检测请求序号：后台结果回来时与当前序号比对，防止旧请求覆盖新目录。 */
private var tocDetectToken: Int = 0

/** 可折叠目录的占位：groupIndex >= 0 是篇标题，否则是 chapterIndex 指向的小标题。 */
internal data class TocTreeSlot(val groupIndex: Int, val chapterIndex: Int)

/** 目录里实际显示的一行：篇标题带折叠状态与双击动作文案，小标题直接跳正文。 */
internal data class TocTreeRow(
    val label: String,
    val state: String,
    val clickLabel: String,
    val groupIndex: Int,
    val target: Int,
)

/**
 * 默认只铺每个篇标题；展开的篇在原位置插入它下面的小标题。
 * 保持原始顺序，其他篇仍折叠，展开一篇不会把整本目录铺开。
 */
internal fun tocTreeSlots(
    groups: List<ReaderChapters.TocGroup>,
    expandedGroups: Set<Int>,
): List<TocTreeSlot> {
    val out = ArrayList<TocTreeSlot>()
    groups.forEachIndexed { groupIndex, group ->
        out += TocTreeSlot(groupIndex, -1)
        if (groupIndex !in expandedGroups) return@forEachIndexed
        val end = group.startIndex + group.count
        for (chapter in group.startIndex until end) {
            out += TocTreeSlot(-1, chapter)
        }
    }
    return out
}

    /**
     * 目录：优先按书自己的章节标题（「第X章」「序言」「尾声」…）列，识别不到才按页分组。
     *
     * 早先一律按 10 页一组：一本 300 万字的书页数上万，目录变成上万条「第 1-10 页」，
     * 听下来全是页码，没有任何能用来找内容的线索。章节标题是书自己给的结构，
     * 出发点是「第几章 什么题目」，比页码有用得多。
     *
     * 章节检测（全文 split + 逐行正则）挪到后台协程，主线程只收结果上弹窗；
     * 大合集打开目录不再卡读屏与点显器。
     */
internal fun BrailleReaderActivity.showToc() {
    if (mStream.isEmpty()) {
        toastNoContent()
        return
    }
    val table = mCellSpans as? CellPositionSource
    if (mSourceKind == ReaderSourceKind.TEXT) {
        // 原文模式没有逐格源表，但原文流本身就是可读文本，章节目标可按标题定位；
        // 纯盲文/ASCII 文件没有明眼原文，仍走下面的按页分组兜底。
        // 章节检测在后台跑，大书要等几秒：先弹只读占位并播报「正在识别」，
        // 免得盲人以为点了没反应。关闭弹窗会取消检测。
        readerDialog = ReaderDialog.Loading(
            getString(R.string.braille_reader_toc_title),
            getString(R.string.braille_reader_toc_loading))
        announce(getString(R.string.braille_reader_toc_loading))
        scheduleTocDetect(table)
        return
    }
    showPageGroupedToc(table)
}

/**
 * 后台跑章节检测：进入前拍快照（原文、题号开关），后台算完回主线程落地。
 * 重复打开目录取消上一次任务；页面销毁、换书或结果过期后，旧回调直接丢弃。
 */
private fun BrailleReaderActivity.scheduleTocDetect(table: CellPositionSource?) {
    val sourceText = mSourceText
    val itemNumbering = mMathBook
    val layout = mDocumentLayout
    tocDetectJob?.cancel()
    tocDetectToken++
    val token = tocDetectToken
    tocDetectJob = lifecycleScope.launch {
        val outcome = withContext(Dispatchers.Default) {
            runCatching { ReaderChapters.detect(sourceText, itemNumbering = itemNumbering, layout = layout) }
        }
        withContext(Dispatchers.Main) {
            if (!tocResultStillValid(token, sourceText)) return@withContext
            val chapters = outcome.getOrElse {
                Log.w(BrailleReaderActivity.LOG_TAG, "toc detect failed: ${it.message}")
                emptyList()
            }
            applyTocChapters(chapters, table)
        }
    }
}

/** 后台目录结果落地前的防过期校验：任务未被取代、页面未销毁、原文未换书。 */
private fun BrailleReaderActivity.tocResultStillValid(token: Int, sourceText: String): Boolean {
    if (token != tocDetectToken || isFinishing || isDestroyed) return false
    return mSourceText === sourceText
}

/** 关闭弹窗 / 退出时取消尚未落地的目录检测：旧结果不再覆盖新界面。 */
internal fun BrailleReaderActivity.cancelTocDetect() {
    tocDetectJob?.cancel()
    tocDetectToken++
}

/** 后台检测结果回到主线程后落地：映射流偏移、分组 / 分块、弹目录（口径与原同步流程一致）。 */
private fun BrailleReaderActivity.applyTocChapters(
    chapters: List<ReaderChapters.Chapter>,
    table: CellPositionSource?,
) {
    if (chapters.size < 2) {
        showPageGroupedToc(table, fallback = true)
        return
    }
    val targets = mapChaptersToStream(chapters, table)
    if (targets.size != chapters.size) {
        showPageGroupedToc(table, fallback = true)
        return
    }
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
        if (chapters.size <= ReaderChapters.DEFAULT_BLOCK_SIZE) {
            showCollapsibleToc()
            Log.d(BrailleReaderActivity.LOG_TAG,
                "toc: tree groups=${mTocGroups.size} chapters=${chapters.size} " +
                    "focus=${groupIndexForChapter(mTocGroups, currentChapter)}")
        } else {
            showVolumeList(currentChapter)
            Log.d(BrailleReaderActivity.LOG_TAG,
                "toc: volumes=${mTocGroups.size} chapters=${chapters.size} " +
                    "focus=${groupIndexForChapter(mTocGroups, currentChapter)}")
        }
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

    /**
     * 可折叠目录：默认全部折叠，双击篇标题展开 / 折叠，双击小标题跳正文。
     * 展开 / 折叠后焦点仍落在刚操作的那一篇，读屏接着念新的「已展开 / 已折叠」。
     */
    private fun BrailleReaderActivity.showCollapsibleToc(
        expandedGroups: Set<Int> = emptySet(),
        focusGroupIndex: Int = -1,
    ) {
        mTocBackDialog = null
        val currentChapter = currentChapterIndex(mTocChapters)
        val currentVolume = groupIndexForChapter(mTocGroups, currentChapter)
        val rows = tocTreeSlots(mTocGroups, expandedGroups).map { slot ->
            if (slot.groupIndex >= 0) {
                val group = mTocGroups[slot.groupIndex]
                val isExpanded = slot.groupIndex in expandedGroups
                val stateRes = if (isExpanded) {
                    R.string.braille_reader_toc_expanded
                } else {
                    R.string.braille_reader_toc_collapsed
                }
                val clickRes = if (isExpanded) {
                    R.string.braille_reader_toc_collapse
                } else {
                    R.string.braille_reader_toc_expand
                }
                TocTreeRow(
                    label = getString(R.string.braille_reader_toc_group_headings,
                        volumeTitle(group), group.count) +
                        currentSuffixIf(slot.groupIndex == currentVolume),
                    state = getString(stateRes),
                    clickLabel = getString(clickRes),
                    groupIndex = slot.groupIndex,
                    target = -1,
                )
            } else {
                val chapter = slot.chapterIndex
                TocTreeRow(
                    label = mTocChapters[chapter].title +
                        currentSuffixIf(chapter == currentChapter),
                    state = "",
                    clickLabel = "",
                    groupIndex = -1,
                    target = mTocTargets.getOrElse(chapter) { -1 },
                )
            }
        }
        val focus = if (focusGroupIndex >= 0) {
            rows.indexOfFirst { it.groupIndex == focusGroupIndex }
        } else {
            rows.indexOfFirst { it.groupIndex == currentVolume }
        }
        readerDialog = ReaderDialog.TocTree(
            getString(R.string.braille_reader_toc_title),
            rows,
            expandedGroups = expandedGroups,
            focusIndex = focus,
        )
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
        val currentChapter = currentChapterIndex(mTocChapters)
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
        val currentChapter = currentChapterIndex(mTocChapters)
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
        val chapter = currentChapterIndex(mTocChapters)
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
        table: CellPositionSource?,
    ): List<Int> {
        // 可读文本的阅读流是汉字/字母，不是盲文码位。老逻辑只数 0x2800 段，
        // 一本中文书会一格都数不到，所有章节都落到文末。先按标题在流里找。
        // 原文模式没有逐格源表，也直接走标题定位。
        if (table == null || !hasBrailleCells()) return mapChaptersByText(chapters)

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

    /**
     * 兜底目录：按页分组，条目数控制在 [BrailleReaderActivity.TOC_MAX_ENTRIES] 以内，尽量带上首行预览。
     * [fallback] 为 true 表示章节识别没成功/没识别到，标题里要明说，别让用户以为这本书本来就没有目录。
     */
internal fun BrailleReaderActivity.showPageGroupedToc(
        table: CellPositionSource?,
        fallback: Boolean = false,
    ) {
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
            getString(if (fallback) R.string.braille_reader_toc_fallback_title else R.string.braille_reader_toc_title),
            labels, targets,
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
            is ReaderDialog.TocTree -> onTocTreePicked(dialog, which)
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

    /** 可折叠目录：点篇标题就展开 / 折叠，点小标题就跳正文。 */
    private fun BrailleReaderActivity.onTocTreePicked(
        dialog: ReaderDialog.TocTree,
        which: Int,
    ) {
        val row = dialog.rows.getOrNull(which) ?: return
        if (row.groupIndex >= 0) {
            val next = if (row.groupIndex in dialog.expandedGroups) {
                dialog.expandedGroups - row.groupIndex
            } else {
                dialog.expandedGroups + row.groupIndex
            }
            showCollapsibleToc(next, row.groupIndex)
        } else {
            readerDialog = null
            if (row.target >= 0) jumpToOffset(row.target)
        }
    }

    /** 打开「跳到第几章」输入框，记住原来的目录，取消时恢复。 */
internal fun BrailleReaderActivity.showTocJumpDialog() {
        val current = readerDialog
        val isToc = when (current) {
            is ReaderDialog.Toc, is ReaderDialog.TocVolumes, is ReaderDialog.TocTree,
            is ReaderDialog.TocBlocks, is ReaderDialog.TocChapters -> true
            else -> false
        }
        if (!isToc) return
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
            notifyUser(R.string.braille_reader_toc_jump_invalid, Toast.LENGTH_SHORT)
            return
        }
        val currentChapter = currentChapterIndex(mTocChapters)
        val allMatches = mTocChapters.indices.filter {
            ReaderChapterNumbers.parseChapterNumber(mTocChapters[it].title) == number
        }
        if (allMatches.isEmpty()) {
            notifyUser(getString(R.string.braille_reader_toc_jump_not_found, number), Toast.LENGTH_SHORT)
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
        val currentChapter = currentChapterIndex(mTocChapters)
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
