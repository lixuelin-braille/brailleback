package com.linxi.brailleback.ocr

/**
 * 把一堆检测框还原成「行」：同一水平带的框算一行，行内从左到右。
 *
 * 单栏页面沿用原来的水平分带；检测到双栏/多栏时，先按纵向留白切栏，
 * 每栏从上到下读，再按整页宽的元素（标题/页脚/跨栏表格）把栏切成上下段：
 * 标题 → 左栏全部 → 右栏全部 → 页脚，而不是左右同一行来回串。
 *
 * 只做行内拼接，不猜段落和标题层级——拍照识字的产物是给盲文阅读器送文本，
 * 段落靠空行表示就够，贸然加缩进/编号反而会把原文改错。
 */
internal object OcrTextLayout {

    /** 上下重叠超过较矮那个框的一半，就认为还在同一行。 */
    private const val SAME_ROW_OVERLAP = 0.5f

    /** 宽过整页内容宽度这个比例的框当作跨栏元素（标题、通栏表头等）。 */
    private const val FULL_WIDTH_RATIO = 0.6f

    /** 纵向留白投影切成 100 份，连续空出这么宽才当成栏间缝。 */
    private const val COLUMN_AXIS_BINS = 100
    private const val MIN_GUTTER_BINS = 3

    /** 每栏至少要有两个框、至少两行，避免把单行里的词间隙误判成双栏。 */
    private const val MIN_BOXES_PER_COLUMN = 2
    private const val MIN_ROWS_PER_COLUMN = 2
    private const val MAX_COLUMNS = 4

    fun rows(boxes: List<OcrBox>): List<List<OcrBox>> {
        if (boxes.isEmpty()) return emptyList()
        val cuts = detectColumnGutters(boxes) ?: return singleColumnRows(boxes)
        return multiColumnRows(boxes, cuts)
    }

    private fun singleColumnRows(boxes: List<OcrBox>): List<List<OcrBox>> {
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

    /** 找栏间留白（返回各栏分界线的 x 坐标）；找不到返回 null。 */
    private fun detectColumnGutters(boxes: List<OcrBox>): List<Float>? {
        val minLeft = boxes.minOf { it.left }
        val maxRight = boxes.maxOf { it.right }
        val range = maxRight - minLeft
        if (range <= 0f) return null
        val wideThreshold = range * FULL_WIDTH_RATIO
        val body = boxes.filter { it.width > 0f && it.width < wideThreshold }
        if (body.size < MIN_BOXES_PER_COLUMN * 2) return null
        val occupied = BooleanArray(COLUMN_AXIS_BINS)
        for (box in body) {
            val start = (((box.left - minLeft) / range) * COLUMN_AXIS_BINS)
                .toInt().coerceIn(0, COLUMN_AXIS_BINS - 1)
            val end = (((box.right - minLeft) / range) * COLUMN_AXIS_BINS)
                .coerceAtLeast(start + 1f).toInt().coerceIn(start + 1, COLUMN_AXIS_BINS)
            for (bin in start until end) occupied[bin] = true
        }
        val cuts = ArrayList<Float>()
        var bin = 1
        while (bin < COLUMN_AXIS_BINS - 1) {
            if (occupied[bin]) {
                bin++
                continue
            }
            val start = bin
            while (bin < COLUMN_AXIS_BINS - 1 && !occupied[bin]) bin++
            val len = bin - start
            if (len >= MIN_GUTTER_BINS) {
                val centerBin = start + len / 2f
                cuts += minLeft + centerBin / COLUMN_AXIS_BINS * range
            }
        }
        if (cuts.isEmpty() || cuts.size + 1 > MAX_COLUMNS) return null
        val columns = assignColumns(body, cuts)
        if (columns.any { it.size < MIN_BOXES_PER_COLUMN }) return null
        if (columns.any { singleColumnRows(it).size < MIN_ROWS_PER_COLUMN }) return null
        return cuts
    }

    private fun assignColumns(boxes: List<OcrBox>, cuts: List<Float>): List<List<OcrBox>> {
        val columns = List(cuts.size + 1) { ArrayList<OcrBox>() }
        for (box in boxes) {
            val center = (box.left + box.right) / 2f
            val index = cuts.indexOfFirst { center < it }.let { if (it < 0) cuts.size else it }
            columns[index] += box
        }
        return columns
    }

    private fun multiColumnRows(boxes: List<OcrBox>, cuts: List<Float>): List<List<OcrBox>> {
        val minLeft = boxes.minOf { it.left }
        val maxRight = boxes.maxOf { it.right }
        val wideThreshold = (maxRight - minLeft) * FULL_WIDTH_RATIO
        val fullWidth = ArrayList<OcrBox>()
        val body = ArrayList<OcrBox>()
        for (box in boxes) {
            val crossesGutter = cuts.any { box.left < it && box.right > it }
            if (box.width >= wideThreshold || crossesGutter) fullWidth += box else body += box
        }
        val columns = assignColumns(body, cuts)
        val separators = singleColumnRows(fullWidth)
            .sortedBy { row -> row.minOf { it.top } }
        val separatorCenters = separators.map { row ->
            row.map { box -> (box.top + box.bottom) / 2f }.average().toFloat()
        }
        val grouped = List(separators.size + 1) { Array(columns.size) { ArrayList<OcrBox>() } }
        for (col in columns.indices) {
            for (box in columns[col]) {
                val centerY = (box.top + box.bottom) / 2f
                val segment = separatorCenters.count { it < centerY }
                grouped[segment][col] += box
            }
        }
        val out = ArrayList<List<OcrBox>>()
        for (segment in grouped.indices) {
            for (col in 0 until grouped[segment].size) {
                out += singleColumnRows(grouped[segment][col])
            }
            if (segment < separators.size) out += separators[segment]
        }
        return out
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
