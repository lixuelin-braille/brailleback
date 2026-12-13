/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 音乐文档类型嗅探（纯 JVM 单测可跑）：按文件名扩展名与正文特征判定
 * MusicXML / 简谱；都不像就返回 null，交给其它通道。
 *
 * 简谱嗅探刻意保守：普通中文散文、英文段落、纯数字串（如「3.14 圆周率」）
 * 都不能被误判成简谱，阈值由测试钉住。
 */

package com.linxi.brailleback.music

internal object MusicFileImport {

    /** 简谱记号：可选升降还原前缀 + 唱名 0–7 + 附点 / 高低音后缀。 */
    private val NOTE_TOKEN = Regex("^[#bn]?[0-7][.'’,↑↓]*$")

    private val BAR_TOKENS = setOf("|", "||", "|]", "|]|", "]")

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

    /** 正文像简谱：记号数不少于 3 个，且每个空白记号都命中简谱词法（保守，不做比例放宽）。 */
    private fun looksLikeJianpu(text: String): Boolean {
        val tokens = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (tokens.size < 3) return false
        return tokens.all { it in BAR_TOKENS || NOTE_TOKEN.matches(it) }
    }
}
