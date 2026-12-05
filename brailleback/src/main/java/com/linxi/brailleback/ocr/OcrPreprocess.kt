package com.linxi.brailleback.ocr

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 一张已读出的 ARGB 位图，尺寸一起带着，省得每次调用都传三样。 */
internal class ImageFrame(val pixels: IntArray, val width: Int, val height: Int)

/**
 * 把位图转成模型要的张量：NCHW、RGB、归一化到 ±1（均值 0.5、方差 0.5）。
 *
 * 不引 OpenCV，缩放自己做双线性；这一步的两个坑是实测踩出来的：
 * 1. 归一化只能用 0.5/0.5，用 ImageNet 那套均值方差时识别模型会全输出 blank，
 *    一个字都出不来（检测模型倒是不挑，两种都能出图）；
 * 2. 检测模型输出已经是 0..1 的概率，不要再套一层 sigmoid，套了整张图都会过阈值。
 *
 * 这里只处理 ARGB 像素数组，不碰 android.graphics，方便在 JVM 单测里跑。
 */
internal object OcrPreprocess {

    /** 检测网络的实际输入尺寸：按 min/max 限制缩放后对齐到 32。 */
    fun detSize(width: Int, height: Int): IntArray {
        var ratio = 1f
        val shortSide = min(width, height)
        if (shortSide < OcrModels.DET_MIN_SIDE) {
            ratio = OcrModels.DET_MIN_SIDE.toFloat() / shortSide
        }
        val longSide = max(width, height) * ratio
        if (longSide > OcrModels.DET_MAX_SIDE) {
            ratio = ratio * OcrModels.DET_MAX_SIDE / longSide
        }
        val align = OcrModels.DET_ALIGN
        val w = max(align, (width * ratio / align).roundToInt() * align)
        val h = max(align, (height * ratio / align).roundToInt() * align)
        return intArrayOf(w, h)
    }

    /** 单行识别的宽度：严格按宽高比，超过上限就压扁（再长也塞不进 320）。 */
    fun recWidth(cropWidth: Int, cropHeight: Int): Int {
        if (cropHeight <= 0) return 1
        val w = (OcrModels.REC_HEIGHT.toFloat() * cropWidth / cropHeight).roundToInt()
        return min(OcrModels.REC_MAX_WIDTH, max(1, w))
    }

    /** 取框内那块，双线性缩放到 dstWidth*dstHeight，输出 NCHW 的 FloatArray。 */
    fun tensor(
        frame: ImageFrame,
        cropLeft: Int,
        cropTop: Int,
        cropWidth: Int,
        cropHeight: Int,
        dstWidth: Int,
        dstHeight: Int,
    ): FloatArray {
        val plane = dstWidth * dstHeight
        val out = FloatArray(3 * plane)
        val stepX = cropWidth.toFloat() / dstWidth
        val stepY = cropHeight.toFloat() / dstHeight
        for (dy in 0 until dstHeight) {
            val fy = (cropTop + (dy + 0.5f) * stepY - 0.5f).coerceIn(0f, (frame.height - 1).toFloat())
            val y0 = fy.toInt()
            val y1 = min(y0 + 1, frame.height - 1)
            val wy = fy - y0
            for (dx in 0 until dstWidth) {
                val fx = (cropLeft + (dx + 0.5f) * stepX - 0.5f).coerceIn(0f, (frame.width - 1).toFloat())
                val x0 = fx.toInt()
                val x1 = min(x0 + 1, frame.width - 1)
                val wx = fx - x0
                val row0 = y0 * frame.width
                val row1 = y1 * frame.width
                val p00 = frame.pixels[row0 + x0]
                val p01 = frame.pixels[row0 + x1]
                val p10 = frame.pixels[row1 + x0]
                val p11 = frame.pixels[row1 + x1]
                val index = dy * dstWidth + dx
                out[index] = channel(p00, p01, p10, p11, wx, wy, 16)
                out[plane + index] = channel(p00, p01, p10, p11, wx, wy, 8)
                out[2 * plane + index] = channel(p00, p01, p10, p11, wx, wy, 0)
            }
        }
        return out
    }

    /** 取一个通道的加权值并归一化；shift 是 ARGB 里该通道的位偏移。 */
    private fun channel(
        p00: Int,
        p01: Int,
        p10: Int,
        p11: Int,
        wx: Float,
        wy: Float,
        shift: Int,
    ): Float {
        val top = component(p00, shift) * (1 - wx) + component(p01, shift) * wx
        val bottom = component(p10, shift) * (1 - wx) + component(p11, shift) * wx
        val value = (top * (1 - wy) + bottom * wy) / 255f
        return (value - 0.5f) / 0.5f
    }

    private fun component(pixel: Int, shift: Int): Float = ((pixel shr shift) and 0xFF).toFloat()
}
