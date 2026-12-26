/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 逐格源区间映射：翻译结果的 brailleToTextPositions 把每个盲文格映射回
 * 原文位置；这里落成纯 JVM 的格级跨度记录，供阅读器目录、翻译对齐与屏幕取字
 * 共用。段落级映射作为兜底：位置无效时整格回挂到所在段落区间。
 */

package com.linxi.brailleback

/** 源区间 [start, end)，含对应源文字。 */
data class SourceSpan(
    val start: Int,
    val end: Int,
    val text: String,
)

/** 单个盲文格对应的源信息；无映射时为 null（兜底由调用方按段落补）。 */
data class CellSource(
    val span: SourceSpan?,
    val sourceText: String?,
) {
    companion object {
        val NONE = CellSource(null, null)
    }
}

/**
 * 紧凑的逐格源区间表：只保存每格对应的**源字符下标**（-1 表示无映射），
 * 需要 [CellSource] 时才现拼。
 *
 * 为什么不用 List<CellSource> 直接攒：一本 300 万字级的 txt 能翻出近 200 万格，
 * 逐格一个 CellSource + 一个 SourceSpan + 一个单字 String，加起来要 190MB 左右，
 * 远超 256MB 堆上限，翻译到一半就 java.lang.OutOfMemoryError（真机已复现）。
 * 这里 200 万格只占 8MB，且对外仍是 List<CellSource>，调用方不用改。
 */
/**
 * 逐格源下标表的最小接口：[CellSourceTable]（一格 4 字节，小书用）与
 * [CompactCellSourceTable]（一格 2 位，大书用）都实现它，取屏回显只认这一个口径。
 */
interface CellPositionSource {
    val size: Int
    val sourceText: String
    /** 第 [cell] 格对应的源字符下标；-1 或越界表示无映射。 */
    fun charPosAt(cell: Int): Int
}

class CellSourceTable(
    override var sourceText: String,
    charPositions: IntArray,
) : AbstractList<CellSource>(), CellPositionSource {

    private var positions: IntArray = charPositions
    /** 有效格数；[positions] 的容量可以大于它，追加按几何增长而不是每块整表复制。 */
    private var count: Int = charPositions.size

    override val size: Int get() = count

    /** 第 [cell] 格对应的源字符下标；-1 或越界都表示无映射。 */
    override fun charPosAt(cell: Int): Int = positions[cell]

    /**
     * 后台翻译续块时往表尾追加一段位置（只在 UI 线程调用，与阅读流追加同序）。
     * 与 [append] 不同，这里保持同一个表对象：`ReaderSourceModel` 拿着的引用不用换。
     * 大书每 2 秒交一块，逐块 `IntArray(old+new)` 是 O(n²) 复制；改为预留容量后
     * 均摊 O(1)，只在容量不够时按 1.5 倍增长。
     */
    fun appendAll(more: IntArray) {
        if (more.isEmpty()) return
        val need = count + more.size
        if (need > positions.size) {
            var cap = maxOf(positions.size + (positions.size shr 1) + 16, need)
            positions = positions.copyOf(cap)
        }
        more.copyInto(positions, count)
        count = need
    }

    /**
     * 把有效位置中的一段拷进 [dest]（[CompactCellSourceTable] 整本切换时用）。
     * 直接走数组拷贝，避免逐格 [charPosAt] 的虚调用开销。
     */
    internal fun copyPositions(from: Int, count: Int, dest: IntArray) {
        positions.copyInto(dest, 0, from, from + count)
    }

    /**
     * 原文也往后长：扫描件续读时正文是边认边追加的，位置表记的下标要能落到
     * 新尾巴上，所以原文与位置必须同步追加，两边同一个增量。
     */
    fun appendSource(delta: String) {
        if (delta.isEmpty()) return
        sourceText += delta
    }

    override fun get(index: Int): CellSource {
        val pos = positions[index]
        if (pos !in sourceText.indices) return CellSource.NONE
        val ch = sourceText[pos].toString()
        return CellSource(SourceSpan(pos, pos + 1, ch), ch)
    }

    companion object {
        val EMPTY = CellSourceTable("", IntArray(0))
    }
}

/** 增长型 int 缓冲：逐格记源下标，避免 ArrayList<Integer> 的装箱与倍增拷贝。 */
class IntPositionBuffer(initialCapacity: Int = 1024) {

    private var data = IntArray(if (initialCapacity > 0) initialCapacity else 16)

    var size: Int = 0
        private set

    fun add(value: Int) {
        if (size == data.size) {
            data = data.copyOf(if (size >= 1 shl 20) size + (size shr 1) else maxOf(16, size * 2))
        }
        data[size++] = value
    }

    fun toIntArray(): IntArray = data.copyOf(size)

    /** 取 [from, size) 这一段，用于按块交出去的增量。 */
    fun copyFrom(from: Int): IntArray {
        if (from >= size) return IntArray(0)
        return data.copyOfRange(from, size)
    }
}

object SourceSpanMapper {

    /**
     * 按一段原文与翻译结果的格→文位置数组，逐格生成源跨度。
     *
     * @param paragraph 本段原文
     * @param brailleToTextPositions 每个盲文格对应的原文下标；越界/负值视为无效
     * @return 与盲文格一一对应的格级跨度列表
     */
    fun buildParagraphSpans(
        paragraph: String,
        brailleToTextPositions: IntArray,
    ): List<CellSource> {
        if (paragraph.isEmpty()) {
            return brailleToTextPositions.map { CellSource.NONE }
        }
        val paragraphSpan = SourceSpan(0, paragraph.length, paragraph)
        return brailleToTextPositions.map { pos ->
            if (pos in paragraph.indices) {
                val ch = paragraph[pos].toString()
                CellSource(SourceSpan(pos, pos + 1, ch), ch)
            } else {
                CellSource(paragraphSpan, paragraph)
            }
        }
    }

    /**
     * 多段拼接：把各段格级跨度按顺序接成整书列表；空段占位补齐。
     * 段与段之间不跨段引用，兜底跨度的 start/end 始终落在本段区间内。
     */
    fun concatenate(paragraphSpans: List<List<CellSource>>): List<CellSource> =
        paragraphSpans.flatten()
}
