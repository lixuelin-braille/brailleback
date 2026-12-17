/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描页预处理（灰度对比度拉伸、倾斜检测、纯 Kotlin 纠偏）回归与基准。
 */

package com.linxi.brailleback.ocr

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanPreprocessTest {

    private fun white(width: Int, height: Int): ImageFrame =
        ImageFrame(IntArray(width * height) { WHITE }, width, height)

    private fun setGray(frame: ImageFrame, x: Int, y: Int, gray: Int) {
        if (x in 0 until frame.width && y in 0 until frame.height) {
            frame.pixels[y * frame.width + x] = (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray
        }
    }

    private fun drawTiltedLines(
        width: Int,
        height: Int,
        degree: Float,
        lines: Int,
        thickness: Int,
        gray: Int = 20,
    ): ImageFrame {
        val frame = white(width, height)
        val rad = degree * PI / 180.0
        val slope = tan(rad).toFloat()
        val centerX = width / 2f
        for (i in 0 until lines) {
            val baseY = (height * (i + 1.5f) / (lines + 2)).toInt()
            for (x in width / 8 until width * 7 / 8) {
                val y = baseY + ((x - centerX) * slope).roundToInt()
                for (t in -thickness / 2..thickness / 2) setGray(frame, x, y + t, gray)
            }
        }
        return frame
    }

    @Test
    fun contrastStretchExpandsFadedGrayRange() {
        val width = 200
        val height = 100
        val frame = white(width, height)
        for (y in 20 until 80) {
            for (x in 20 until 180) {
                val gray = if ((x / 4 + y / 4) % 2 == 0) 110 else 180
                setGray(frame, x, y, gray)
            }
        }
        val out = OcrPreprocess.contrastStretch(frame)
        val min = out.pixels.minOf { it and 0xFF }
        val max = out.pixels.maxOf { it and 0xFF }
        assertTrue("stretched min=$min", min <= 5)
        assertTrue("stretched max=$max", max >= 250)
    }

    @Test
    fun contrastStretchKeepsBlankPageUnchangedGray() {
        val frame = white(64, 64)
        for (i in frame.pixels.indices) {
            frame.pixels[i] = (0xFF shl 24) or (200 shl 16) or (200 shl 8) or 200
        }
        val out = OcrPreprocess.contrastStretch(frame)
        assertEquals(200, out.pixels.first() and 0xFF)
    }

    @Test
    fun estimateSkewFindsClockwiseTilt() {
        val frame = drawTiltedLines(600, 800, degree = 6f, lines = 8, thickness = 5)
        val angle = OcrPreprocess.estimateSkew(frame)
        assertTrue("estimated=$angle", abs(angle - 6f) <= 0.75f)
    }

    @Test
    fun estimateSkewFindsCounterClockwiseTilt() {
        val frame = drawTiltedLines(600, 800, degree = -5f, lines = 8, thickness = 5)
        val angle = OcrPreprocess.estimateSkew(frame)
        assertTrue("estimated=$angle", abs(angle + 5f) <= 0.75f)
    }

    @Test
    fun estimateSkewZeroOnBlankPage() {
        assertEquals(0f, OcrPreprocess.estimateSkew(white(300, 400)))
    }

    @Test
    fun rotateDeskewsTiltedLines() {
        val frame = drawTiltedLines(600, 800, degree = 6f, lines = 5, thickness = 4)
        val angle = OcrPreprocess.estimateSkew(frame)
        val deskewed = OcrPreprocess.rotate(frame, angle)
        assertTrue(deskewed.width >= frame.width)
        assertTrue(deskewed.height >= frame.height)
        // 纠偏后同一行文字应落在很窄的纵向带内（原倾斜跨度超过 200px）。
        val darkRows = (0 until deskewed.height).filter { y ->
            (0 until deskewed.width).any { x -> (deskewed.pixels[y * deskewed.width + x] and 0xFF) < 128 }
        }
        // 每行文字的条带应连续；取第一条暗行带的高度衡量。
        var bestRun = 0
        var run = 0
        var last = -10
        for (row in darkRows) {
            run = if (row == last + 1) run + 1 else 1
            last = row
            if (run > bestRun) bestRun = run
        }
        assertTrue("deskewed run=$bestRun", bestRun <= 16)
    }

    @Test
    fun enhanceScanBenchmarkAtRenderSize() {
        val frame = drawTiltedLines(1600, 2263, degree = 3f, lines = 24, thickness = 4)
        val started = System.nanoTime()
        val out = OcrPreprocess.enhanceScan(frame)
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        println("enhanceScan 1600x2263 synthetic: ${elapsedMs}ms -> ${out.width}x${out.height}")
        assertTrue(out.pixels.isNotEmpty())
        assertTrue("enhance too slow: ${elapsedMs}ms", elapsedMs < 5_000)
    }

    private companion object {
        const val WHITE = -1
    }
}