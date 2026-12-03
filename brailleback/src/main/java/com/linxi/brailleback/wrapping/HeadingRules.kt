/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback.wrapping

import androidx.core.view.accessibility.AccessibilityNodeInfoCompat

/**
 * 标题识别：优先用无障碍语义，其次用已知 view id，最后用章节文字规则兜底。
 *
 * Android 9（API 28）起 `AccessibilityNodeInfo.isHeading()` 可被读屏读取：
 * WebView 会把 `h1`~`h6` 映射成 heading，原生控件可设置
 * `android:accessibilityHeading="true"`。老应用不上报语义时，用
 * `activity-name`（公众号标题）和“第X章/节/回/卷”等文字规则补足。
 */
object HeadingRules {
    /** 超过这个长度不当作标题，避免把整段正文居中。 */
    const val MAX_HEADING_LENGTH = 60

    /** 微信公众号文章标题（WebView 里的 h1#activity-name）。 */
    const val WECHAT_TITLE_VIEW_ID = "activity-name"

    /**
     * 标题层级。数值只表达**相对高低**，与 GB/T 44725-2024 4.5.1 的
     * 特级/一级/二级/三级/三级以下对应关系是：
     *
     * | 本表 | 国标 | 排法 |
     * |---|---|---|
     * | 1 | 一级 | 居中 |
     * | 2 | 二级 | 居中 |
     * | 3 | 三级 | 居中 |
     * | 4~6 | 三级以下 | **抬头 2 方，不居中** |
     *
     * 特级（书名/大标题）不参与判定：它不出现在「一个节点就是一段标题」
     * 的正文流里，硬判只会误伤。空行规则（上下各空 1 行等）依赖点显器
     * 的"行"概念，尚未实现（docs/152 §4）。
     */
    const val LEVEL_VOLUME = 1
    const val LEVEL_CHAPTER = 2
    const val LEVEL_SECTION = 3
    const val LEVEL_ORDINAL_CN = 4
    const val LEVEL_ORDINAL_PAREN = 5
    const val LEVEL_ORDINAL_DIGIT = 6

    /** 从这一级起按「三级以下」抬头排，不再居中（GB/T 44725-2024 4.5.1）。 */
    const val FIRST_INDENT_LEVEL = LEVEL_ORDINAL_CN

    /** 前后记这类固定名，没有内部编号：按「章一级」定级。 */
    private val NAMED_RE = Regex("^[序跋](言|记)?$|^前言$|^后记$|^尾声$|^引言$|^结语$|^目录$|^序言$")

    /** 英文 Chapter / Part / Section：章节同行，按章一级。 */
    private val ENGLISH_RE =
        Regex("^(chapter|part|section)\\s+[0-9ivxlcdm]+\\b", RegexOption.IGNORE_CASE)

    private val CHAPTER_PATTERNS = listOf(
        Regex("^第[0-9一二三四五六七八九十百千零两〇]+[章节回卷篇部集]"),
        Regex("^[序跋](言|记)?$"),
        Regex("^前言$|^后记$|^尾声$|^引言$|^结语$|^目录$|^序言$"),
        Regex("^(chapter|part|section)\\s+[0-9ivxlcdm]+\\b", RegexOption.IGNORE_CASE)
    )

    /** 卷/部/篇/集：一本书里最粗的一层。 */
    private val VOLUME_RE = Regex("^第[0-9０-９一二三四五六七八九十百千零两〇]+\\s*[卷部篇集]")

    /** 章/回。 */
    private val CHAPTER_RE = Regex("^第[0-9０-９一二三四五六七八九十百千零两〇]+\\s*[章回]")

    /** 节/讲/课，以及「第 3 条」这种条文化标题。 */
    private val SECTION_RE = Regex("^第[0-9０-９一二三四五六七八九十百千零两〇]+\\s*[节讲课]")
    private val ARTICLE_RE = Regex("^第[0-9０-９一二三四五六七八九十百千零两〇]+\\s*条")

    /**
     * 「（一）」「(1)」「1.」「1)」「①」这类序号标题。
     *
     * **不含**「一、」：`HeadingRulesTest` 明确要求「一、先看第一个问题」不算
     * 标题——中文正文里用「一、」开头的普通段落太常见，判成标题会把它从
     * 正文排版里踢出去。加括号或改成阿拉伯数字后歧义消失，才敢认。
     */
    private val ORDINAL_PAREN_RE = Regex("^[（(][一二三四五六七八九十0-9]{1,3}[）)]")
    private val ORDINAL_DIGIT_RE = Regex("^([0-9]{1,2}\\s*[.．、)）]|[①-⑳])")

    /** 节点是否带无障碍标题语义（WebView 的 h1~h6、原生 accessibilityHeading）。 */
    fun hasHeadingSemantics(node: AccessibilityNodeInfoCompat): Boolean = node.isHeading

    /**
     * 通用入口：语义 / view id / 文字规则任一命中即为标题。
     *
     * Android 只暴露 `AccessibilityNodeInfo.isHeading()`，**没有标题级别**
     * （android-37.0 平台源码里只有 `isHeading`/`setHeading(boolean)`，
     * 无 `getHeadingLevel`），所以级别只能靠 [levelOf] 的文字规则补。
     */
    fun isHeading(node: AccessibilityNodeInfoCompat, text: CharSequence?): Boolean =
        isHeading(
            hasHeadingSemantics = hasHeadingSemantics(node) ||
                node.viewIdResourceName == WECHAT_TITLE_VIEW_ID,
            text = text,
        )

    /**
     * 纯逻辑版本：把「节点是否带标题语义」抽成入参。
     *
     * 本模块没有 Robolectric，`AccessibilityNodeInfoCompat` 在 JVM 单测里拿不到
     * 真实实例；把节点判定挡在外面，才能在单测里覆盖「语义标题 + （一）」这种
     * 真实组合（见 [levelFor]）。
     */
    internal fun isHeading(hasHeadingSemantics: Boolean, text: CharSequence?): Boolean {
        if (text == null) {
            return false
        }
        val trimmed = text.toString().trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_HEADING_LENGTH || trimmed.contains('\n')) {
            return false
        }
        if (hasHeadingSemantics) {
            return true
        }
        return looksLikeHeading(trimmed)
    }

    /** 纯文字规则，便于单测。 */
    fun looksLikeHeading(text: String): Boolean {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_HEADING_LENGTH) {
            return false
        }
        if (trimmed.contains('\n')) {
            return false
        }
        return CHAPTER_PATTERNS.any { it.containsMatchIn(trimmed) }
    }

    /**
     * 文字定级：只回答「这段文字像第几级标题」，不管它是不是标题。
     *
     * 单独拆出来是因为两条判定口径不同：
     * - 算不算标题看 [looksLikeHeading]（保守，`一、` 不算）；
     * - 算第几级可以在**已被判成标题**之后放宽（`（一）` 只有在语义说它是
     *   标题时才需要定级，此时不会误伤正文）。
     */
    fun levelOf(text: CharSequence?): Int? {
        val trimmed = text?.toString()?.trim() ?: return null
        if (trimmed.isEmpty() || trimmed.length > MAX_HEADING_LENGTH || trimmed.contains('\n')) {
            return null
        }
        return when {
            VOLUME_RE.containsMatchIn(trimmed) -> LEVEL_VOLUME
            CHAPTER_RE.containsMatchIn(trimmed) -> LEVEL_CHAPTER
            SECTION_RE.containsMatchIn(trimmed) -> LEVEL_SECTION
            ARTICLE_RE.containsMatchIn(trimmed) -> LEVEL_ORDINAL_CN
            ORDINAL_PAREN_RE.containsMatchIn(trimmed) -> LEVEL_ORDINAL_PAREN
            ORDINAL_DIGIT_RE.containsMatchIn(trimmed) -> LEVEL_ORDINAL_DIGIT
            NAMED_RE.containsMatchIn(trimmed) -> LEVEL_CHAPTER
            ENGLISH_RE.containsMatchIn(trimmed) -> LEVEL_CHAPTER
            else -> null
        }
    }

    /**
     * 完整定级：不是标题返回 null，是标题返回层级。
     *
     * 语义标题（WebView h1~h6、`accessibilityHeading`）拿不到级别，文字也认不出
     * 卷/章/节时按**章一级**处理（保持原来的居中行为，不因"定不出级"改排版）。
     */
    fun levelFor(node: AccessibilityNodeInfoCompat, text: CharSequence?): Int? =
        levelFor(
            hasHeadingSemantics = hasHeadingSemantics(node) ||
                node.viewIdResourceName == WECHAT_TITLE_VIEW_ID,
            text = text,
        )

    /** 纯逻辑版本，便于单测（同 [isHeading]）。 */
    internal fun levelFor(hasHeadingSemantics: Boolean, text: CharSequence?): Int? {
        if (!isHeading(hasHeadingSemantics, text)) {
            return null
        }
        return levelOf(text) ?: LEVEL_CHAPTER
    }
}
