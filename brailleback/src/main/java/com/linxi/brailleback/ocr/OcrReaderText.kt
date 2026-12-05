/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 拍照识字结果 → 阅读器文本。纯函数，不碰 Context，JVM 单测可直接跑。
 *
 * 为什么单独一层：识别结果的「行」是视觉行，直接拼给阅读器会被二次折行，
 * 但段落边界已经丢了。这里只做两件保守的事：
 * 1. 行间用换行保留原有视觉分行，阅读器按自己的方数再折；
 * 2. 行尾的连字符不吞（中文没有，英文扫描件里常见），避免把 "Braille-\nBack"
 *    拼成 "BrailleBack" 这种猜词行为——读错不如读成两行。
 */

package com.linxi.brailleback.ocr

internal object OcrReaderText {

    /** 低于这个平均置信度的行，界面上提示「可能不准」。 */
    const val LOW_CONFIDENCE = 0.7f

    /** 送阅读器的正文：逐行换行，空行原样保留（扫描件里的段落间隙就靠它）。 */
    fun of(result: OcrResult): String = result.lines.joinToString("\n") { it.text.trimEnd() }

    /** 低置信度行数，用于结果页提示。 */
    fun lowConfidenceCount(result: OcrResult): Int =
        result.lines.count { it.confidence < LOW_CONFIDENCE }
}
