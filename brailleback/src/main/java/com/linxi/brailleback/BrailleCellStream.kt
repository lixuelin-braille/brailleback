/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 紧凑阅读流：一格一字节，代替 String 的一格两字节。
 *
 * 为什么要有这个类：String 存的是 UTF-16，盲文点位 U+2800–U+28FF 每格占 2 字节。
 * 一本 2000 万字的合集翻成盲文约 5200 万格，光流就 105MB，加上逐格源下标 210MB，
 * 512MB 堆直接爆。这里只存点位低 8 位（0–255，正好覆盖八点位），段间换行另外记
 * 一张升序的下标表，于是同样的书流只占 52MB。
 *
 * 对外仍是 CharSequence：偏移、页表、翻页、取屏一行都不用改。
 * 随机访问靠一个整块窗口缓存（[WINDOW]），顺序读命中缓存后就是普通数组访问，
 * 不必每格都做一次「下标 → 格号」的换算。
 */

package com.linxi.brailleback

import kotlin.math.min

/**
 * 一格一字节的盲文阅读流。
 *
 * 编码：点位字符 `U+2800 + d` 存成单字节 `d`；换行 `'\n'` 不进点位区，
 * 只把它的**流内下标**追加到 [breaks]（一本 2000 万字的书约 20 万段，800KB）。
 * 非点位字符一字节存不下：遇到就置 [hasForeignChars]，由调用方放弃紧凑结构，
 * 退回 String。正常书（翻译后的点位流、brf）不会出现这种字符。
 */
/**
 * @param capacity 预估总长（含换行），用于整本一次性切换时预分配，
 *   免得一边追加一边 1.5 倍扩容——5200 万格时扩容峰值要多占一半内存。
 */
class BrailleCellStream(capacity: Int = 0) : CharSequence, Appendable {

    /** 点位低 8 位，[cellCount] 个有效。 */
    private var cells = ByteArray(maxOf(INITIAL_CELLS, capacity))
    private var cellCount = 0

    /** 段间换行在流内的下标，严格升序。 */
    private var breaks =
        IntArray(maxOf(INITIAL_BREAKS, if (capacity > 0) capacity / 32 else 0))
    private var breakCount = 0

    /** 流总长 = 格子数 + 换行数。 */
    private var totalLength = 0

    /** 混进了非点位、非换行的字符（明眼汉字等）：这本流不该用紧凑结构。 */
    var hasForeignChars: Boolean = false
        private set

    /** 窗口缓存：从 [windowStart] 起的一段已解码内容。 */
    private var window = CharArray(0)
    private var windowStart = 0
    private var windowLength = 0

    override val length: Int get() = totalLength

    /** 盲文格数（不含段间换行），供「流与格表对不对得上」这类判断直接读。 */
    val brailleCells: Int get() = cellCount

    /** 段数（换行个数），目录与进度估算可用。 */
    val paragraphBreaks: Int get() = breakCount

    /**
     * 流下标 [index] 之前有多少个盲文格（不算段间换行）。
     *
     * 逐格源下标表按格号索引，取屏时要先把「流偏移」换成「第几格」；
     * 以前是从 0 数到偏移（大书每翻一页就要扫几千万字符），现在二分换行表即得。
     */
    fun cellsBefore(index: Int): Int {
        val i = index.coerceIn(0, totalLength)
        return i - lowerBound(i)
    }

    fun isEmpty(): Boolean = totalLength == 0

    /**
     * 追加一段点位文本：`U+2800..U+28FF` 进点位区，`'\n'` 进换行表。
     *
     * 只收点位与换行。别的字符（明眼汉字、ASCII）存不进一字节，遇到就置
     * [hasForeignChars] 并占一个空方，调用方据这个标记**放弃**紧凑结构——
     * 千万别拿它装没有翻译的原文流。
     */
    fun appendCells(text: CharSequence): BrailleCellStream {
        if (text.isEmpty()) return this
        ensureCells(cellCount + text.length)
        for (i in 0 until text.length) {
            val c = text[i]
            if (c == '\n') {
                ensureBreaks(breakCount + 1)
                breaks[breakCount++] = totalLength
                totalLength++
            } else {
                val code = c.code
                if (code in BRAILLE_BASE until BRAILLE_BASE + 256) {
                    cells[cellCount++] = (code - BRAILLE_BASE).toByte()
                } else {
                    hasForeignChars = true
                    cells[cellCount++] = 0
                }
                totalLength++
            }
        }
        // 追加后窗口可能已经失效：只保留「窗口仍在旧长度之内」的那一段。
        if (windowStart + windowLength > totalLength) windowLength = 0
        return this
    }

    /**
     * 追加已经整理好的阅读流（[BrailleFileDecoder.toReadingStream] 的输出）。
     * 与 [appendCells] 同义，名字更贴近调用处语义。
     */
    fun appendStream(stream: CharSequence): BrailleCellStream = appendCells(stream)

    override fun append(csq: CharSequence?): Appendable {
        if (csq != null) appendCells(csq)
        return this
    }

    override fun append(csq: CharSequence?, start: Int, end: Int): Appendable {
        if (csq != null) appendCells(csq.subSequence(start, end))
        return this
    }

    override fun append(c: Char): Appendable {
        appendCells(c.toString())
        return this
    }

    override fun get(index: Int): Char {
        if (index < 0 || index >= totalLength) {
            throw IndexOutOfBoundsException("index=$index length=$totalLength")
        }
        if (index >= windowStart && index < windowStart + windowLength) {
            return window[index - windowStart]
        }
        fillWindow(index)
        if (windowLength <= 0) throw IndexOutOfBoundsException("window empty at $index")
        return window[index - windowStart]
    }

    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
        slice(startIndex, endIndex)

    /** 取 [start, end) 这段内容；越界自动夹到合法范围。 */
    fun slice(startIndex: Int, endIndex: Int): String {
        val from = startIndex.coerceIn(0, totalLength)
        val to = endIndex.coerceIn(from, totalLength)
        if (from == to) return ""
        val sb = StringBuilder(to - from)
        var pos = from
        while (pos < to) {
            if (pos < windowStart || pos >= windowStart + windowLength) fillWindow(pos)
            val n = min(to, windowStart + windowLength)
            sb.append(window, pos - windowStart, n - pos)
            pos = n
        }
        return sb.toString()
    }

    override fun toString(): String = slice(0, totalLength)

    /** 丢掉窗口缓存（改过内容或想省内存时调用）。 */
    fun dropWindow() {
        windowLength = 0
    }

    // ------------------------------------------------------------------
    // 窗口解码
    // ------------------------------------------------------------------

    /**
     * 从 [start] 起解出一窗口。
     *
     * 先二分找到 [start] 之前有几个换行，得到对应格号；之后顺序走：
     * 下标正好是换行就出 `'\n'`，否则从点位区取一格。
     */
    private fun fillWindow(start: Int) {
        if (window.size != WINDOW) window = CharArray(WINDOW)
        windowStart = start
        val n = min(WINDOW, totalLength - start)
        windowLength = n
        // breaks[b] >= start 的第一个 b
        var b = lowerBound(start)
        var cell = start - b
        var i = 0
        var pos = start
        while (i < n) {
            if (b < breakCount && breaks[b] == pos) {
                window[i] = '\n'
                b++
            } else {
                // 混进来的非点位字符在 append 时已置 [hasForeignChars]，
                // 这里按空方给出：正常书不会走到，说明调用方没校验。
                window[i] = (BRAILLE_BASE + (cells[cell++].toInt() and 0xFF)).toChar()
            }
            i++
            pos++
        }
    }

    /** 第一个 `breaks[b] >= target` 的 b。 */
    private fun lowerBound(target: Int): Int {
        var lo = 0
        var hi = breakCount
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (breaks[mid] < target) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun ensureCells(need: Int) {
        if (need <= cells.size) return
        var cap = cells.size
        while (cap < need) cap = cap + (cap shr 1) + 16
        cells = cells.copyOf(min(cap, MAX_CELLS))
    }

    private fun ensureBreaks(need: Int) {
        if (need <= breaks.size) return
        var cap = breaks.size
        while (cap < need) cap = cap + (cap shr 1) + 16
        breaks = breaks.copyOf(cap)
    }

    companion object {
        private const val BRAILLE_BASE = 0x2800
        private const val INITIAL_CELLS = 1 shl 16
        private const val INITIAL_BREAKS = 1 shl 10
        /** 窗口 4K 字：一屏（几百方）与一段（几千方）都落在同一窗口内。 */
        private const val WINDOW = 4096
        private const val MAX_CELLS = Int.MAX_VALUE - 16
    }
}
