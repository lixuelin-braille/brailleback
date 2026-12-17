package com.linxi.brailleback.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.content.res.AssetManager
import android.graphics.Bitmap
import java.io.Closeable
import java.nio.FloatBuffer

/** 识别出的一行：文本 + 平均置信度 + 原图上的上下边界（用来在朗读时定位）。 */
internal data class OcrLine(
    val text: String,
    val confidence: Float,
    val top: Float,
    val bottom: Float,
)

internal data class OcrResult(val lines: List<OcrLine>, val elapsedMs: Long) {
    val text: String get() = lines.joinToString("\n") { it.text }
    val isEmpty: Boolean get() = lines.isEmpty()
}

/**
 * 拍照识字的引擎：一张位图进，若干行文字出。
 *
 * 五段流水线：等比缩放 → 检测 → 连通域出框 → 逐框识别 → 按行拼文本。
 * 两个会话在构造时一次加载（约 150 ms），之后复用；run 里加锁是因为
 * ORT 的 Java 会话本身允许并发，但这里共用同一块像素数组，串行更省内存。
 * 扫描页传 scanMode=true：先做灰度对比度增强与倾斜纠偏（纯 Kotlin），再进模型。
 */
internal class OcrEngine(context: Context) : Closeable {

    private val environment: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val detSession: OrtSession
    private val recSession: OrtSession
    private val dictionary: OcrDictionary
    private val lock = Any()

    init {
        val assets = context.applicationContext.assets
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(2)
        detSession = environment.createSession(assets.read(OcrModels.DET_MODEL), options)
        recSession = environment.createSession(assets.read(OcrModels.REC_MODEL), options)
        dictionary = OcrDictionary.parse(String(assets.read(OcrModels.REC_DICT), Charsets.UTF_8))
    }

    fun run(bitmap: Bitmap, scanMode: Boolean = false): OcrResult = synchronized(lock) {
        val started = System.currentTimeMillis()
        val width = bitmap.width
        val height = bitmap.height
        if (width <= 0 || height <= 0) return OcrResult(emptyList(), 0L)
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        var frame = ImageFrame(pixels, width, height)
        if (scanMode) frame = OcrPreprocess.enhanceScan(frame)

        val boxes = detect(frame)
        if (boxes.isEmpty()) return OcrResult(emptyList(), System.currentTimeMillis() - started)
        val lines = readLines(frame, boxes)
        OcrResult(lines, System.currentTimeMillis() - started)
    }

    /** 逐行识别：先按水平带分行，行内从左到右拼，拼接规则见 OcrTextLayout。 */
    private fun readLines(frame: ImageFrame, boxes: List<OcrBox>): List<OcrLine> {
        val lines = ArrayList<OcrLine>()
        for (row in OcrTextLayout.rows(boxes)) {
            val parts = ArrayList<String>(row.size)
            var confidence = 0f
            for (box in row) {
                val text = recognize(frame, box)
                if (text.text.isNotEmpty()) {
                    parts += text.text
                    confidence += text.confidence
                }
            }
            if (parts.isEmpty()) continue
            lines += OcrLine(
                text = OcrTextLayout.join(parts),
                confidence = confidence / parts.size,
                top = row.minOf { it.top },
                bottom = row.maxOf { it.bottom },
            )
        }
        return lines
    }

    private fun detect(frame: ImageFrame): List<OcrBox> {
        val inputSize = OcrPreprocess.detSize(frame.width, frame.height)
        val data = OcrPreprocess.tensor(
            frame, 0, 0, frame.width, frame.height, inputSize[0], inputSize[1],
        )
        val tensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(data),
            longArrayOf(1, 3, inputSize[1].toLong(), inputSize[0].toLong()),
        )
        tensor.use {
            detSession.run(mapOf(detSession.inputNames.first() to it)).use { result ->
                val output = result.get(0) as OnnxTensor
                val shape = output.info.shape
                val mapWidth = shape[3].toInt()
                val mapHeight = shape[2].toInt()
                val map = FloatArray(mapWidth * mapHeight)
                output.floatBuffer.get(map)
                return DbPostprocess.boxes(
                    map, mapWidth, mapHeight,
                    frame.width.toFloat() / mapWidth, frame.height.toFloat() / mapHeight,
                    frame.width, frame.height,
                )
            }
        }
    }

    private fun recognize(frame: ImageFrame, box: OcrBox): CtcDecoder.Text {
        val left = box.left.toInt().coerceIn(0, frame.width - 1)
        val top = box.top.toInt().coerceIn(0, frame.height - 1)
        val right = box.right.toInt().coerceIn(left + 1, frame.width)
        val bottom = box.bottom.toInt().coerceIn(top + 1, frame.height)
        val cropWidth = right - left
        val cropHeight = bottom - top
        val recWidth = OcrPreprocess.recWidth(cropWidth, cropHeight)
        val data = OcrPreprocess.tensor(
            frame, left, top, cropWidth, cropHeight, recWidth, OcrModels.REC_HEIGHT,
        )
        val tensor = OnnxTensor.createTensor(
            environment,
            FloatBuffer.wrap(data),
            longArrayOf(1, 3, OcrModels.REC_HEIGHT.toLong(), recWidth.toLong()),
        )
        tensor.use {
            recSession.run(mapOf(recSession.inputNames.first() to it)).use { result ->
                val output = result.get(0) as OnnxTensor
                val shape = output.info.shape
                val steps = shape[1].toInt()
                val classes = shape[2].toInt()
                val logits = FloatArray(steps * classes)
                output.floatBuffer.get(logits)
                return CtcDecoder.decode(logits, steps, classes, dictionary)
            }
        }
    }

    override fun close() {
        detSession.close()
        recSession.close()
    }

    private fun AssetManager.read(path: String): ByteArray = open(path).use { it.readBytes() }
}
