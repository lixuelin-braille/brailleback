package com.linxi.brailleback.ocr

/**
 * CTC 贪心解码：每个时间步取最大类，合并连续重复，丢掉 blank(0)。
 *
 * 置信度取「保留下来的字」的平均概率，不算 blank 段——blank 段本来就该是 1.0，
 * 算进去会把一张空白纸也抬成高置信度。
 */
internal object CtcDecoder {

    data class Text(val text: String, val confidence: Float)

    fun decode(logits: FloatArray, steps: Int, classes: Int, dict: OcrDictionary): Text {
        val builder = StringBuilder(steps)
        var previous = -1
        var sum = 0.0
        var kept = 0
        for (step in 0 until steps) {
            val base = step * classes
            var best = 0
            var bestScore = logits[base]
            for (c in 1 until classes) {
                val value = logits[base + c]
                if (value > bestScore) {
                    bestScore = value
                    best = c
                }
            }
            if (best != 0 && best != previous) {
                builder.append(dict.charAt(best))
                sum += bestScore
                kept++
            }
            previous = best
        }
        val confidence = if (kept == 0) 0f else (sum / kept).toFloat()
        return Text(builder.toString(), confidence)
    }
}
