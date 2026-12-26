/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架进度形态：阅读流偏移 + 总长 → 要念成什么。
 *
 * 纯 JVM 值对象，口径与 ReaderProgressStore.readPercent 对齐：没总长/还在开头
 * 不念，到末尾才念「读完」，未读完百分比向下取整、封顶 99。
 * 书架统一只报百分比，不再报「已读多少方/总共多少方」。
 */

package com.linxi.brailleback.bookshelf

/** 书架要念的进度形态。 */
internal sealed interface ProgressView {

    /** 未读：没有总长、或还在第一方（0 偏移），不念百分比。 */
    data object Unread : ProgressView

    /** 已读完：偏移真的到流末尾。 */
    data object Finished : ProgressView

    /** 未读完：统一报百分比，避免长书出现六位数方数。 */
    data class Percent(val percent: Int) : ProgressView

    /** 兼容旧调用方与旧测试的方数形态；书架展示统一用 [percentOf] 折算成百分比。 */
    data class Cells(val read: Int, val total: Int) : ProgressView
}

internal object BookProgress {

    /**
     * 阅读流偏移 + 总长 → 书架要念的进度。
     *
     * 总长 [totalCells] <= 0 或偏移 [readCells] <= 0 → [ProgressView.Unread]；
     * 偏移 >= 总长 → [ProgressView.Finished]；其余一律 [ProgressView.Percent]
     * （向下取整，未读完封顶 99）。偏移超过总长按读完处理，不越界。
     */
    /**
     * 统一百分比口径：未读 0%、已读完 100%、其余向下取整封顶 99。
     *
     * 长书以前念方数，现在书架条目统一念百分比，方数口径仍保留在 [ProgressView.Cells]
     * 里供旧数据兼容；这里负责把它折成百分比。
     */
    fun percentOf(view: ProgressView): Int = when (view) {
        ProgressView.Unread -> 0
        ProgressView.Finished -> 100
        is ProgressView.Percent -> view.percent.coerceIn(1, 99)
        is ProgressView.Cells ->
            if (view.total <= 0) 0
            else (view.read.toLong() * 100L / view.total).toInt().coerceIn(1, 99)
    }

    fun view(readCells: Int, totalCells: Int): ProgressView {
        if (totalCells <= 0 || readCells <= 0) return ProgressView.Unread
        if (readCells >= totalCells) return ProgressView.Finished
        val percent = (readCells.toLong() * 100L / totalCells).toInt()
        // 已经开读但不足 1% 时念 1%，不和「未读 0%」混在一起。
        return ProgressView.Percent(percent.coerceIn(1, 99))
    }
}
