/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 盲文反译成汉字：把阅读流（Unicode 盲文 U+2800 系列）按词反译，供「导出汉字版」用。
 *
 * 规矩只有一条：**不确定就标「?」，绝不静默编字**。反译是多对一，同音字本来就分不回来；
 * 翻译表没定义的方、整词反译为空，都属于「机器不知道」，一律落成问号并计数，
 * 文件开头由调用方写一行「共 N 处不确定」。
 *
 * 纯逻辑、无 Android 依赖：翻译函数从外面传进来，单测可以喂假表。
 */

package com.linxi.brailleback

import java.io.ByteArrayOutputStream

/** 反译结果：正文与不确定处数（问号个数）。 */
internal data class BackTranslation(
    val text: String,
    val uncertainCount: Int,
)

internal object BrailleBackTranslation {

    private const val BRAILLE_BASE = 0x2800
    private const val BRAILLE_LAST = 0x28FF
    private const val BLANK = 0x2800
    private const val FORM_FEED = '\u000C'
    private const val UNCERTAIN = '?'

    /**
     * 把阅读流反译成汉字。
     *
     * 边界口径：
     * - 空方 U+2800 是词间分隔 → 输出一个半角空格；
     * - 换行 `\n`、BRF 的换页符 `\u000C` → 输出换行；
     * - 其余盲文方（U+2801–U+28FF）进当前词，交给 [translate] 一次性反译；
     * - 夹杂的明眼字符原样保留（不丢信息，也便于人工核对）。
     *
     * 不确定的判定：整词反译返回 null 或空串。这类词大多落在「表里没有这组点位」上，
     * 此时宁可出一个「?」让人工补，也不能凭上下文猜一个字。
     */
    fun toHanzi(stream: String, translate: (ByteArray) -> String?): BackTranslation {
        val source = BrailleExporter.normalizeStream(stream)
        val out = StringBuilder(source.length)
        val cells = ByteArrayOutputStream()
        var uncertain = 0

        fun flush() {
            if (cells.size() == 0) return
            val bytes = cells.toByteArray()
            cells.reset()
            val text = translate(bytes)
            if (text.isNullOrEmpty()) {
                out.append(UNCERTAIN)
                uncertain++
            } else {
                out.append(text)
            }
        }

        for (c in source) {
            val code = c.code
            when {
                code in (BRAILLE_BASE + 1)..BRAILLE_LAST -> cells.write(code - BRAILLE_BASE)
                code == BLANK -> {
                    flush()
                    out.append(' ')
                }
                c == '\n' || c == FORM_FEED -> {
                    flush()
                    out.append('\n')
                }
                // Windows 换行里的 \r 不单独占一行。
                c == '\r' -> Unit
                else -> {
                    flush()
                    out.append(c)
                }
            }
        }
        flush()

        // 排版本会把行尾补空方凑满方数，反译后会变成行尾一串空格：对读屏和打印都没用，按行清掉。
        val trimmed = out.toString().split('\n').joinToString("\n") { it.trimEnd(' ') }
        return BackTranslation(trimmed, uncertain)
    }
}
