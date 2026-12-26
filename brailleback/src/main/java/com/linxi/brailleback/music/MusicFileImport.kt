/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 音乐文档类型嗅探与解码（纯 JVM 单测可跑）：按文件名扩展名、正文特征与字节编码判定
 * MusicXML / 简谱；都不像就返回 null，交给其它通道。
 *
 * 简谱嗅探口径：标题行、歌词行、调号/速度行可以是普通文字，允许混在谱面里；
 * 只有「记号行」（一行里简谱记号占多数、且不少于 2 个）计入命中，整体记号数达到
 * 保守下限才放行。普通中文散文、英文段落、纯数字串（如「3.14 圆周率」）命中不了
 * 记号词法，由测试钉住不误判。
 *
 * 解码：先按严格 UTF-8 解码；遇到非法字节序列再兜底 GB18030（GBK 简谱常见）；
 * 两种编码都失败单独报「解码失败」，与「不是音乐文档」区分开。
 */

package com.linxi.brailleback.music

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.CharacterCodingException

internal object MusicFileImport {

    /** 简谱记号：可选升降还原前缀 + 唱名 0–7 + 附点 / 高低音后缀。 */
    private val NOTE_TOKEN = Regex("^[#bn]?[0-7][.'’,↑↓]*$")

    private val BAR_TOKENS = setOf("|", "||", "|]", "|]|", "]")

    /** 延音记号（与 JianpuParser 同口径）。 */
    private val DASH_TOKENS = setOf("-", "–", "—")

    /** 小数 / 千分位数字（如 3.14、1,000）：不是简谱音级，出现即按普通数字文本处理。 */
    private val NUMERIC_LITERAL = Regex("""^[+-]?\d+(?:[.,]\d+)+$""")

    /** 解码结果：正文成功 / 编码解码失败。 */
    internal sealed class DecodeResult {
        data class Ok(val text: String) : DecodeResult()
        data class DecodeFailed(val reason: String) : DecodeResult()
    }

    /**
     * 判定文档形态。
     *
     * @param name 文件名（可空）；扩展名取最后一个 `.` 之后的部分
     * @param text 抽取后的正文（可含首尾空白）
     * @return MUSICXML / JIANPU；不像音乐文档返回 null
     */
    fun classify(name: String?, text: String): MusicKind? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val ext = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        // .musicxml 直接认；.xml 必须正文真是乐谱，否则普通 XML（配置、EPUB 片段）会被误吞。
        if (ext == "musicxml" || (ext == "xml" && looksLikeScore(t)) || looksLikeScore(t)) {
            return MusicKind.MUSICXML
        }
        if (ext == "txt" || ext.isEmpty()) {
            if (looksLikeJianpu(t)) return MusicKind.JIANPU
        }
        return null
    }

    /** 正文像 MusicXML：含 score 根节点标签（partwise / timewise / 带属性的 `<score `）。 */
    private fun looksLikeScore(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("<score-partwise") ||
            lower.contains("<score-timewise") ||
            lower.contains("<score ")
    }

    /**
     * 正文像简谱：按行统计记号命中。一行里记号 ≥2 个且占多数记为「记号行」；
     * 全篇记号数 ≥3、记号行 ≥1，且记号 token 不少于总 token 的一半才放行。
     */
    private fun looksLikeJianpu(text: String): Boolean {
        val lines = text.split(Regex("\r?\n")).filter { it.isNotBlank() }
        if (lines.isEmpty()) return false
        var markTokens = 0
        var markLines = 0
        var totalTokens = 0
        for (line in lines) {
            val toks = line.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (toks.isEmpty()) continue
            totalTokens += toks.size
            // 一行里混进小数（3.14）或千分位数字就不像谱面。
            if (toks.any { NUMERIC_LITERAL.matches(it) }) return false
            val hits = toks.count { it in BAR_TOKENS || it in DASH_TOKENS || NOTE_TOKEN.matches(it) }
            if (hits >= 2 && hits * 2 >= toks.size) {
                markLines++
                markTokens += hits
            }
        }
        return markTokens >= 3 && markLines >= 1 && markTokens * 2 >= totalTokens
    }

    /**
     * 字节 → 正文：严格 UTF-8 优先，非法序列兜底 GB18030；都失败返回 [DecodeResult.DecodeFailed]。
     */
    fun decode(bytes: ByteArray): DecodeResult {
        val utf8 = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            DecodeResult.Ok(utf8.decode(ByteBuffer.wrap(bytes)).toString())
        } catch (_: CharacterCodingException) {
            try {
                DecodeResult.Ok(String(bytes, Charset.forName("GB18030")))
            } catch (e: IllegalArgumentException) {
                DecodeResult.DecodeFailed("UTF-8 与 GB18030 解码均失败：${e.javaClass.simpleName}")
            }
        }
    }
}
