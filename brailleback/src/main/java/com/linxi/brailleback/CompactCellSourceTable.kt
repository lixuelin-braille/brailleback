/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 逐格源下标的紧凑表：一格 2 位，代替 IntArray 的一格 4 字节。
 *
 * 翻译器给出的「每格对应原文字第几个字」在一段之内几乎总是 0/1/2 的小步进
 * （一个汉字占 2–5 格，相邻格多半落在同一个字上）。把这个数存成 delta，
 * 0/1/2 直接塞两位，其余（段落跳转、无映射 -1）走旁路数组。
 * 5200 万格从 210MB 降到约 13MB。
 *
 * 随机访问：每 [BLOCK] 格记一条基准（该块第一格之前的绝对位置 + 旁路游标），
 * 跳进任何一格最多扫一段，日常顺序读则靠 [memoIndex] 接着走，均摊 O(1)。
 * 对外接口与 [CellSourceTable] 一致，`get()` 仍给 [CellSource]。
 */

package com.linxi.brailleback

/**
 * @param sourceText 中文/明眼原文：`get()` 要靠它把源下标还原成字；可为空。
 */
class CompactCellSourceTable(
    override var sourceText: String,
) : AbstractList<CellSource>(), CellPositionSource {

    /** 2 位一码，四格一字节。码值 3 表示「真值在 [overflow] 里」。 */
    private var codes = ByteArray(INITIAL_BYTES)
    private var overflow = IntArray(INITIAL_OVERFLOW)
    private var overflowSize = 0

    /** 每块基准：块首格之前的绝对位置、块首时的旁路游标。 */
    private var blockBase = IntArray(INITIAL_BLOCKS)
    private var blockOverflow = IntArray(INITIAL_BLOCKS)
    private var blockCount = 0

    /** 已收进来的格数（即列表长度）。 */
    private var cells = 0

    /** 追加时的绝对位置游标。 */
    private var lastPos = 0

    /** 最近一次访问的格子与其绝对位置：顺序读走这条捷径。 */
    private var memoIndex = -1
    private var memoPos = 0
    private var memoOverflow = 0

    override val size: Int get() = cells

    /** 第 [cell] 格的源字符下标；无映射为 -1。 */
    override fun charPosAt(cell: Int): Int {
        if (cell < 0 || cell >= cells) return -1
        if (cell == memoIndex) return memoPos
        // 顺序前进：从 memo 一路走过来，均摊一格一码。
        if (memoIndex in 0 until cell && cell - memoIndex <= BLOCK) {
            var pos = memoPos
            var ov = memoOverflow
            var j = memoIndex + 1
            while (j <= cell) {
                val code = codeAt(j)
                when (code) {
                    3 -> pos += overflow[ov++]
                    else -> pos += code
                }
                j++
            }
            memoIndex = cell
            memoPos = pos
            memoOverflow = ov
            return pos
        }
        // 跳转：先落到块首，再扫到目标格。
        val block = cell / BLOCK
        var pos = blockBase[block]
        var ov = blockOverflow[block]
        var j = block * BLOCK
        while (j <= cell) {
            val code = codeAt(j)
            when (code) {
                3 -> pos += overflow[ov++]
                else -> pos += code
            }
            j++
        }
        memoIndex = cell
        memoPos = pos
        memoOverflow = ov
        return pos
    }

    /** 按格数预分配码位区（整本切换时用，避免边加边扩容）。 */
    fun reserve(cellCount: Int) {
        if (cellCount > 0) ensureCodes(cellCount)
    }

    /** 追加一段绝对源下标（-1 表示该格无映射），与翻译交块同序调用。 */
    fun appendAll(more: IntArray) = appendAll(more, more.size)

    /** 追加 [more] 的前 [length] 个元素（整本切换时复用同一块缓冲，避免逐块分配）。 */
    internal fun appendAll(more: IntArray, length: Int) {
        if (length <= 0) return
        ensureCodes(cells + length)
        for (k in 0 until length) {
            if (cells % BLOCK == 0) {
                ensureBlocks(blockCount + 1)
                blockBase[blockCount] = lastPos
                blockOverflow[blockCount] = overflowSize
                blockCount++
            }
            val p = more[k]
            val delta = p - lastPos
            if (delta in 0..2) {
                putCode(cells, delta)
            } else {
                putCode(cells, 3)
                pushOverflow(delta)
            }
            lastPos = p
            cells++
        }
        // 追加不改动已有格的取值，memo 保持有效。
    }

    /** 原文同步往后长，与 [appendAll] 用同一个增量（扫描件续读）。 */
    fun appendSource(delta: String) {
        if (delta.isEmpty()) return
        sourceText += delta
    }

    override fun get(index: Int): CellSource {
        val pos = charPosAt(index)
        if (pos !in sourceText.indices) return CellSource.NONE
        val ch = sourceText[pos].toString()
        return CellSource(SourceSpan(pos, pos + 1, ch), ch)
    }

    /** 按格号一段一段取源下标（导出、书签预览用）。 */
    fun charPositions(from: Int, count: Int): IntArray {
        val start = from.coerceIn(0, cells)
        val end = (from + count).coerceIn(start, cells)
        val out = IntArray(end - start)
        for (i in out.indices) out[i] = charPosAt(start + i)
        return out
    }

    // ------------------------------------------------------------------
    // 码位读写
    // ------------------------------------------------------------------

    private fun codeAt(index: Int): Int {
        val b = codes[index shr 2].toInt() and 0xFF
        return (b shr ((index and 3) shl 1)) and 0x3
    }

    private fun putCode(index: Int, value: Int) {
        val byteIndex = index shr 2
        val shift = (index and 3) shl 1
        val old = codes[byteIndex].toInt() and 0xFF
        val fresh = (old and (0x3 shl shift).inv()) or ((value and 0x3) shl shift)
        codes[byteIndex] = fresh.toByte()
    }

    private fun pushOverflow(delta: Int) {
        if (overflowSize == overflow.size) {
            overflow = overflow.copyOf(overflow.size + (overflow.size shr 1) + 16)
        }
        overflow[overflowSize++] = delta
    }

    private fun ensureCodes(needCells: Int) {
        val needBytes = (needCells + 3) shr 2
        if (needBytes <= codes.size) return
        var cap = codes.size
        while (cap < needBytes) cap = cap + (cap shr 1) + 16
        codes = codes.copyOf(cap)
    }

    private fun ensureBlocks(need: Int) {
        if (need <= blockBase.size) return
        var cap = blockBase.size
        while (cap < need) cap = cap + (cap shr 1) + 16
        blockBase = blockBase.copyOf(cap)
        blockOverflow = blockOverflow.copyOf(cap)
    }

    /** 当前占用的字节数（码位 + 旁路 + 块表），日志与测试用。 */
    fun footprintBytes(): Long =
        codes.size.toLong() + overflow.size.toLong() * 4 + blockBase.size.toLong() * 8

    companion object {
        /** 块大小：跳转最多扫这么多格；块表 8 字节一块，5200 万格约 0.6MB。 */
        private const val BLOCK = 1024
        private const val INITIAL_BYTES = 1024
        private const val INITIAL_OVERFLOW = 128
        private const val INITIAL_BLOCKS = 16
    }
}
