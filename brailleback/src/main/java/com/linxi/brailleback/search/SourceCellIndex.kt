/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 原文下标 → 盲文格下标 的反查索引。
 *
 * 为什么要有它：`CellSourceTable` 只提供 `charPosAt(cell)`（格 → 原文），
 * 而书内查找得到的却是原文里的下标，必须反过来才能换成阅读流偏移去跳转。
 * 若每命中一次就扫一遍全表，一本 300 万字的书点一下「下一处」就要扫两百万格，
 * 连按十几次就会明显卡顿，所以建一次索引、反复用。
 *
 * 懒建 + 失效重建：
 *  - 第一次查询才分配（IntArray，按原文字数一格 4 字节；300 万字约 12MB）；
 *  - 后台翻译续块会往 `CellSourceTable` 尾部 `appendAll`，表对象不变但 size 变大，
 *    因此每次查询都对比格数，发现变长就重建（新格才可能有更早的首次出现位置）；
 *  - 换书/换表时调用 [invalidate] 或直接丢掉重造。
 *
 * 纯 Kotlin，不依赖 Android，可直接单测。
 */

package com.linxi.brailleback.search

import com.linxi.brailleback.CellPositionSource

class SourceCellIndex(private val table: CellPositionSource) {

    /** 建索引时的格数；与表当前格数不一致说明流又长了，需要重建。 */
    private var builtCells = -1

    /** 建索引时的原文长度；换书（表对象被换掉不算，原文可能变长）时重建。 */
    private var builtSourceLength = -1

    private var map: IntArray? = null

    /** 索引是否已建（只给测试与日志看，不参与业务判断）。 */
    val isBuilt: Boolean get() = map != null

    /**
     * 原文下标 [charOffset] 对应的第一个盲文格下标；无映射（-1、越界、该字未被翻译）
     * 或下标越界时返回 -1。
     *
     * 同一个汉字通常占多格（声母、韵母、调号），这里取**首次出现**的那一格，
     * 跳转落到词首附近，不会把字劈开。
     */
    fun cellForSourceChar(charOffset: Int): Int {
        val index = ensureMap()
        if (charOffset !in index.indices) return -1
        return index[charOffset]
    }

    /** 显式失效：换书、重翻等场景调用；下次查询时重建。 */
    fun invalidate() {
        map = null
        builtCells = -1
        builtSourceLength = -1
    }

    private fun ensureMap(): IntArray {
        val cells = table.size
        val sourceLength = table.sourceText.length
        val existing = map
        if (existing != null && builtCells == cells && builtSourceLength == sourceLength) {
            return existing
        }
        // 原文长度没变就复用同一块内存（少一次 12MB 分配），清空后重填。
        val out = if (existing != null && existing.size == sourceLength) {
            java.util.Arrays.fill(existing, -1)
            existing
        } else {
            IntArray(sourceLength) { -1 }
        }
        for (cell in 0 until cells) {
            val pos = table.charPosAt(cell)
            if (pos in 0 until sourceLength && out[pos] < 0) {
                out[pos] = cell
            }
        }
        map = out
        builtCells = cells
        builtSourceLength = sourceLength
        return out
    }
}

/**
 * 让阅读器只持有一个缓存对象：表对象没换就复用同一个 [SourceCellIndex]，
 * 流变长仍由索引自己按格数感知；换了表（重新翻译/换书）才新建。
 */
class FindIndexCache {

    private var table: CellPositionSource? = null
    private var index: SourceCellIndex? = null

    fun of(table: CellPositionSource): SourceCellIndex {
        val current = index
        if (current != null && this.table === table) return current
        return SourceCellIndex(table).also {
            this.table = table
            index = it
        }
    }
}
