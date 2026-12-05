package com.linxi.brailleback.ocr

import kotlin.math.max
import kotlin.math.min

/** 检测出来的一块文字区域，坐标已换算回原图，并做过裁边。 */
internal data class OcrBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val score: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

/** 一块连通域在概率图上的统计结果，出框前先攒着。 */
private class Scan(val minX: Int, val minY: Int, val maxX: Int, val maxY: Int, val count: Int, val sum: Double) {
    val score: Float get() = (sum / count).toFloat()
    val isText: Boolean get() = count >= OcrModels.MIN_AREA && score >= OcrModels.BOX_THRESHOLD
}

/**
 * DB 检测的后处理：概率图 → 若干文字框。
 *
 * 官方实现用 OpenCV 的轮廓 + 最小外接矩形 + 多边形外扩；这里不引 OpenCV，
 * 改成四邻域连通域 + 轴对齐外接矩形 + 等比外扩。差别只在倾斜拍照时框不贴边，
 * 而识别会把框内整块压扁成一行，轴对齐反而更稳（实测多行样张逐行全对）。
 *
 * 输出概率已经是 0..1（模型自带 sigmoid），不要再套一次，套了整张图都会过阈值。
 */
internal object DbPostprocess {

    fun boxes(
        map: FloatArray,
        mapWidth: Int,
        mapHeight: Int,
        scaleX: Float,
        scaleY: Float,
        clipWidth: Int,
        clipHeight: Int,
    ): List<OcrBox> {
        val flood = Flood(map, mapWidth, mapHeight)
        val result = ArrayList<OcrBox>()
        for (start in 0 until mapWidth * mapHeight) {
            if (!flood.claim(start)) continue
            val scan = flood.fill(start)
            if (scan.isText) {
                result += grow(scan, scaleX, scaleY, clipWidth, clipHeight)
            }
        }
        return result
    }

    /**
     * 外扩：DB 训练时文字区域是向内收缩过的，不补回来会把首尾笔画切掉。
     * 矩形版外扩量 = 面积 * 比例 / 周长，与多边形版同源。
     */
    private fun grow(scan: Scan, scaleX: Float, scaleY: Float, clipWidth: Int, clipHeight: Int): OcrBox {
        val w = (scan.maxX - scan.minX + 1).toFloat()
        val h = (scan.maxY - scan.minY + 1).toFloat()
        val pad = w * h * OcrModels.UNCLIP_RATIO / (2f * (w + h))
        val left = max(0f, (scan.minX - pad) * scaleX)
        val top = max(0f, (scan.minY - pad) * scaleY)
        val right = min(clipWidth.toFloat(), (scan.maxX + 1 + pad) * scaleX)
        val bottom = min(clipHeight.toFloat(), (scan.maxY + 1 + pad) * scaleY)
        return OcrBox(left, top, right, bottom, scan.score)
    }

    /** 概率图上的四邻域漫水：栈复用同一块内存，避免每个连通域都新建数组。 */
    private class Flood(private val map: FloatArray, private val width: Int, private val height: Int) {

        private val visited = ByteArray(map.size)
        private val stack = IntArray(map.size)
        private var size = 0

        /** 这个点还该不该被当成新连通域的起点；顺带标记已访问，防止重复扫描。 */
        fun claim(index: Int): Boolean {
            if (visited[index] != ZERO || map[index] <= OcrModels.DET_THRESHOLD) return false
            visited[index] = 1
            return true
        }

        fun fill(start: Int): Scan {
            size = 0
            stack[size++] = start
            var minX = start % width
            var maxX = minX
            var minY = start / width
            var maxY = minY
            var count = 0
            var sum = 0.0
            while (size > 0) {
                val index = stack[--size]
                val x = index % width
                val y = index / width
                count++
                sum += map[index]
                minX = min(minX, x)
                maxX = max(maxX, x)
                minY = min(minY, y)
                maxY = max(maxY, y)
                if (x > 0) offer(index - 1)
                if (x < width - 1) offer(index + 1)
                if (y > 0) offer(index - width)
                if (y < height - 1) offer(index + width)
            }
            return Scan(minX, minY, maxX, maxY, count, sum)
        }

        /** 未访问且过阈值的邻点入栈；起点由 fill 自己放，不经过这里。 */
        private fun offer(index: Int) {
            if (visited[index] != ZERO || map[index] <= OcrModels.DET_THRESHOLD) return
            visited[index] = 1
            stack[size++] = index
        }
    }

    private const val ZERO: Byte = 0
}
