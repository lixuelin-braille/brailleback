/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架进度形态：阅读流偏移 + 总长 → 要念成什么。
 *
 * 纯 JVM 值对象，口径与 ReaderProgressStore.readPercent 对齐：没总长/还在开头
 * 不念，到末尾才念「读完」，未读完百分比向下取整、封顶 99。
 */

package com.linxi.brailleback.bookshelf

/** 书架要念的进度形态。 */
internal sealed interface ProgressView {

    /** 未读：没有总长、或还在第一方（0 偏移），不念百分比。 */
    data object Unread : ProgressView

    /** 已读完：偏移真的到流末尾。 */
    data object Finished : ProgressView

    /** 短书：方数没信息量，念百分比。 */
    data class Percent(val percent: Int) : ProgressView

    /** 长书：念「已读 340/1200 方」，方数比百分比更直观。 */
    data class Cells(val read: Int, val total: Int) : ProgressView
}

internal object BookProgress {

    /**
     * 长/短书分界（方）。
     *
     * 为什么是 200：短于 200 方的书，1 方就是 0.5 个百分点以上，百分比的精度
     * 没有意义——念「已读 12%」不如念「已读 5/40 方」清楚；200 方往上，单一方
     * 对百分比的影响小于 0.5%，百分比才站得住。阈值取整 200 是常用短书（几页短文、
     * 单页乐谱）与长书的经验分界，由下面的测试钉住，不随意调。
     */
    const val CELLS_THRESHOLD: Int = 200

    /**
     * 阅读流偏移 + 总长 → 书架要念的进度。
     *
     * 总长 [totalCells] <= 0 或偏移 [readCells] <= 0 → [ProgressView.Unread]；
     * 偏移 >= 总长 → [ProgressView.Finished]；总长 >= [CELLS_THRESHOLD] →
     * [ProgressView.Cells]（报方数）；否则 [ProgressView.Percent]（向下取整，
     * 未读完封顶 99）。偏移超过总长按读完处理，不越界。
     */
    fun view(readCells: Int, totalCells: Int): ProgressView {
        if (totalCells <= 0 || readCells <= 0) return ProgressView.Unread
        if (readCells >= totalCells) return ProgressView.Finished
        if (totalCells >= CELLS_THRESHOLD) {
            return ProgressView.Cells(readCells, totalCells)
        }
        val percent = (readCells.toLong() * 100L / totalCells).toInt().coerceAtMost(99)
        return ProgressView.Percent(percent)
    }
}
