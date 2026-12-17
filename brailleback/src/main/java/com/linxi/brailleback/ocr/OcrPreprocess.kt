package com.linxi.brailleback.ocr

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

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

    // ------------------------------------------------------------------
    // 扫描件预处理：灰度对比度拉伸 + 倾斜检测/纠偏。
    // 全部只操作 ARGB 像素数组，不依赖 android.graphics，可在 JVM 单测里跑。
    // ------------------------------------------------------------------

    private const val SKEW_MAX_DEG = 10f
    private const val SKEW_COARSE_STEP = 1f
    private const val SKEW_FINE_STEP = 0.25f
    private const val SKEW_MIN_DEG = 0.5f
    private const val SKEW_SCALE_MAX_SIDE = 480

    /** 扫描页统一入口：先灰度增强，检测到明显歪斜再纯 Kotlin 旋转纠偏。 */
    fun enhanceScan(frame: ImageFrame): ImageFrame {
        val stretched = contrastStretch(frame)
        val angle = estimateSkew(stretched)
        if (abs(angle) < SKEW_MIN_DEG) return stretched
        return rotate(stretched, angle)
    }

    /**
     * 灰度化并做 1%–99% 对比度拉伸：发灰的纸底拉回白、淡字拉黑。
     * 动态范围本来就很窄时退回实际最小/最大灰度，整页纯白则原样返回灰度图。
     */
    fun contrastStretch(frame: ImageFrame): ImageFrame {
        val pixels = frame.pixels
        val total = pixels.size
        val gray = IntArray(total)
        val hist = IntArray(256)
        for (i in 0 until total) {
            val g = luma(pixels[i])
            gray[i] = g
            hist[g]++
        }
        if (total == 0) return ImageFrame(IntArray(0), frame.width, frame.height)
        val edge = max(1, total / 100)
        var low = percentile(hist, total, edge)
        var high = percentile(hist, total, total - edge)
        if (high - low < 24) {
            low = hist.indexOfFirst { it > 0 }.takeIf { it >= 0 } ?: 0
            high = hist.indexOfLast { it > 0 }.takeIf { it >= 0 } ?: 255
        }
        val range = high - low
        val out = IntArray(total)
        if (range < 8) {
            for (i in 0 until total) out[i] = grayPixel(gray[i])
            return ImageFrame(out, frame.width, frame.height)
        }
        for (i in 0 until total) {
            val v = ((gray[i] - low).toFloat() * 255f / range).roundToInt().coerceIn(0, 255)
            out[i] = grayPixel(v)
        }
        return ImageFrame(out, frame.width, frame.height)
    }

    /**
     * 用投影法估计页面文字倾斜角（度）：候选角从 -10° 到 +10° 粗搜再用 0.25°
     * 细搜，取水平笔画投影平方和最大的角度。正角表示文字行向右下倾斜。
     * 页面空白、噪点太多或角度小于 0.5° 返回 0。
     */
    fun estimateSkew(frame: ImageFrame): Float {
        val sample = sampleSkewDark(frame) ?: return 0f
        val pad = ceil(sample.sw * sin(Math.toRadians(SKEW_MAX_DEG.toDouble()))).toInt() + 4
        val bins = sample.sh + pad * 2 + 2
        val rows = IntArray(bins)
        val coarse = searchBestAngle(
            -SKEW_MAX_DEG, SKEW_MAX_DEG, SKEW_COARSE_STEP,
            sample, rows, pad, bins,
        )
        val fine = searchBestAngle(
            coarse.first - SKEW_COARSE_STEP, coarse.first + SKEW_COARSE_STEP, SKEW_FINE_STEP,
            sample, rows, pad, bins,
        )
        return if (abs(fine.first) < SKEW_MIN_DEG) 0f else fine.first
    }

    private class SkewDarkSample(
        val xs: IntArray,
        val ys: IntArray,
        val count: Int,
        val sw: Int,
        val sh: Int,
    )

    /** 下采样 + Otsu 二值化，收集暗像素坐标；空白/噪点过多返回 null。 */
    private fun sampleSkewDark(frame: ImageFrame): SkewDarkSample? {
        val width = frame.width
        val height = frame.height
        if (width <= 0 || height <= 0) return null
        val step = max(1, (max(width, height) + SKEW_SCALE_MAX_SIDE - 1) / SKEW_SCALE_MAX_SIDE)
        val sw = (width + step - 1) / step
        val sh = (height + step - 1) / step
        val sampled = IntArray(sw * sh)
        val hist = IntArray(256)
        var idx = 0
        for (row in 0 until sh) {
            val sy = min(row * step, height - 1)
            for (col in 0 until sw) {
                val sx = min(col * step, width - 1)
                val g = luma(frame.pixels[sy * width + sx])
                sampled[idx++] = g
                hist[g]++
            }
        }
        val threshold = otsuThreshold(hist, sampled.size)
        val xs = IntArray(sampled.size)
        val ys = IntArray(sampled.size)
        var dark = 0
        idx = 0
        for (row in 0 until sh) {
            for (col in 0 until sw) {
                if (sampled[idx++] <= threshold) {
                    xs[dark] = col
                    ys[dark] = row
                    dark++
                }
            }
        }
        if (dark < 50 || dark * 5 > sampled.size) return null
        return SkewDarkSample(xs, ys, dark, sw, sh)
    }

    private fun searchBestAngle(
        start: Float,
        end: Float,
        step: Float,
        sample: SkewDarkSample,
        rows: IntArray,
        pad: Int,
        bins: Int,
    ): Pair<Float, Long> {
        var bestAngle = start
        var bestScore = -1L
        var angle = start
        while (angle <= end + 0.001f) {
            val current = projectionScore(sample, angle, rows, pad, bins)
            if (current > bestScore || (current == bestScore && abs(angle) < abs(bestAngle))) {
                bestScore = current
                bestAngle = angle
            }
            angle += step
        }
        return bestAngle to bestScore
    }

    private fun projectionScore(
        sample: SkewDarkSample,
        angle: Float,
        rows: IntArray,
        pad: Int,
        bins: Int,
    ): Long {
        rows.fill(0)
        val rad = Math.toRadians(angle.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        for (i in 0 until sample.count) {
            val value = sample.ys[i] * c - sample.xs[i] * s
            val bin = (value + pad).roundToInt().coerceIn(0, bins - 1)
            rows[bin]++
        }
        var sum = 0L
        for (value in rows) sum += value.toLong() * value
        return sum
    }

    /**
     * 纯 Kotlin 最近邻旋转（度数制），输出扩到能包住整页的外接框，边缘填白。
     * 正角把向右下倾斜的文字行纠回水平。
     */
    fun rotate(frame: ImageFrame, degrees: Float): ImageFrame {
        if (degrees == 0f) return frame
        val rad = Math.toRadians(degrees.toDouble())
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val src = frame.pixels
        val width = frame.width
        val height = frame.height
        val newW = ceil(width * abs(c) + height * abs(s)).toInt().coerceAtLeast(1)
        val newH = ceil(width * abs(s) + height * abs(c)).toInt().coerceAtLeast(1)
        val out = IntArray(newW * newH) { WHITE }
        val cx = width / 2f
        val cy = height / 2f
        val ncx = newW / 2f
        val ncy = newH / 2f
        for (v in 0 until newH) {
            val dy = v + 0.5f - ncy
            for (u in 0 until newW) {
                val dx = u + 0.5f - ncx
                val sx = (dx * c - dy * s + cx).toInt()
                val sy = (dx * s + dy * c + cy).toInt()
                if (sx in 0 until width && sy in 0 until height) {
                    out[v * newW + u] = src[sy * width + sx]
                }
            }
        }
        return ImageFrame(out, newW, newH)
    }

    private fun luma(pixel: Int): Int {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return (77 * r + 150 * g + 29 * b) shr 8
    }

    private fun grayPixel(v: Int): Int = (0xFF shl 24) or (v shl 16) or (v shl 8) or v

    private fun percentile(hist: IntArray, total: Int, target: Int): Int {
        val clamped = target.coerceIn(1, total)
        var sum = 0
        for (i in 0..255) {
            sum += hist[i]
            if (sum >= clamped) return i
        }
        return 255
    }

    private fun otsuThreshold(hist: IntArray, total: Int): Int {
        var sum = 0L
        for (i in 0..255) sum += i.toLong() * hist[i]
        var sumB = 0L
        var weightB = 0
        var best = -1.0
        var threshold = 0
        for (t in 0..255) {
            weightB += hist[t]
            val weightF = total - weightB
            if (weightB != 0 && weightF != 0) {
                sumB += t.toLong() * hist[t]
                val meanB = sumB.toDouble() / weightB
                val meanF = (sum - sumB).toDouble() / weightF
                val between = weightB.toDouble() * weightF * (meanB - meanF) * (meanB - meanF)
                if (between > best) {
                    best = between
                    threshold = t
                }
            }
        }
        return threshold
    }

    private const val WHITE = -1
}
