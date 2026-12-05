package com.linxi.brailleback.ocr

/**
 * 把一堆检测框还原成「行」：同一水平带的框算一行，行内从左到右。
 *
 * 只做行内拼接，不猜段落和标题层级——拍照识字的产物是给盲文阅读器送文本，
 * 段落靠空行表示就够，贸然加缩进/编号反而会把原文改错。
 */
internal object OcrTextLayout {

    /** 上下重叠超过较矮那个框的一半，就认为还在同一行。 */
    private const val SAME_ROW_OVERLAP = 0.5f

    fun rows(boxes: List<OcrBox>): List<List<OcrBox>> {
        if (boxes.isEmpty()) return emptyList()
        val sorted = boxes.sortedWith(compareBy({ it.top }, { it.left }))
        val rows = ArrayList<ArrayList<OcrBox>>()
        for (box in sorted) {
            val row = rows.lastOrNull()
            if (row != null && overlaps(row, box)) {
                row += box
            } else {
                rows += arrayListOf(box)
            }
        }
        for (row in rows) {
            row.sortBy { it.left }
        }
        return rows
    }

    private fun overlaps(row: List<OcrBox>, box: OcrBox): Boolean {
        val top = row.minOf { it.top }
        val bottom = row.maxOf { it.bottom }
        val shortHeight = minOf(bottom - top, box.height)
        val share = minOf(bottom, box.bottom) - maxOf(top, box.top)
        return shortHeight > 0f && share / shortHeight > SAME_ROW_OVERLAP
    }

    /**
     * 行内各段拼起来。中文之间不加空格，两个 ASCII 字母/数字之间补一个，
     * 否则「test 123」会被粘成「test123」，盲文的英文分词跟着错。
     */
    fun join(parts: List<String>): String {
        val builder = StringBuilder()
        for (part in parts) {
            if (part.isEmpty()) continue
            if (builder.isNotEmpty() && needsSpace(builder.last(), part.first())) {
                builder.append(' ')
            }
            builder.append(part)
        }
        return builder.toString()
    }

    private fun needsSpace(left: Char, right: Char): Boolean =
        (left.isAsciiWord() && right.isAsciiWord())

    private fun Char.isAsciiWord(): Boolean =
        this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
}
