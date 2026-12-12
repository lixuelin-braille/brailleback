/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 题目文档 → 盲文：把电子书抽取出来的整篇文字，按「已经是盲文」和「还是汉字」两类分开处理。
 *
 * 为什么要这一层：`.docx` / `.epub` / `.md` 走的是阅读器同一套抽取器
 * （[EbookTextExtractor]），里面的公式已经由它转成盲文点位插进正文，剩下的
 * 题干、选项、单位全是汉字。汉字要交给阅读器的翻译链路（[ChineseBrailleProvider]），
 * 盲文点位必须原样留着——再过一遍中文翻译会把点位当成普通字符翻掉。
 *
 * 边界：不做排版重排、不认 Markdown 语法、不改抽取结果里的换行；
 * 没有注入提供者（JVM 单测、或翻译服务不可用）时，汉字原样保留并在 UI 侧说明。
 */

package com.linxi.brailleback.math

object MathDocumentBraille {

    private const val BRAILLE_START = 0x2800
    private const val BRAILLE_END = 0x28FF

    /**
     * 整篇文档转盲文。
     *
     * @param text 抽取后的纯文本（可含已是 U+2800–U+28FF 的盲文点位）
     * @param provider 汉字翻译提供者；null 或翻译结果为空时该段原样保留
     */
    fun encode(text: String, provider: ChineseBrailleProvider?): String {
        if (text.isEmpty()) return text
        val out = StringBuilder(text.length)
        val run = StringBuilder()
        for (ch in text) {
            when {
                ch == '\n' -> {
                    flush(run, out, provider)
                    out.append('\n')
                }
                ch.code in BRAILLE_START..BRAILLE_END -> {
                    flush(run, out, provider)
                    out.append(ch)
                }
                else -> run.append(ch)
            }
        }
        flush(run, out, provider)
        return out.toString()
    }

    /** 把攒下的一段连续普通文字翻成盲文；翻不出来就原样接着写。 */
    private fun flush(run: StringBuilder, out: StringBuilder, provider: ChineseBrailleProvider?) {
        if (run.isEmpty()) return
        val chunk = run.toString()
        run.setLength(0)
        val braille = provider?.translateToUnicode(chunk)
        if (braille.isNullOrEmpty()) out.append(chunk) else out.append(braille)
    }
}
