/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架显示名与扩展名归一：纯字符串解析，不走 android.net.Uri。
 *
 * 不走 Uri 的原因：这段要在 JVM 单测里验证；Uri.parse 是 Android 桩方法，
 * 单测环境只会抛 not mocked。URI 末段、查询串/片段的剥离都自己做。
 */

package com.linxi.brailleback.bookshelf

internal object BookNames {

    /**
     * 取 URI 里的小写扩展名；无扩展名返回空串。
     *
     * 先剥掉查询串 `?` 与片段 `#`，再按 `/`、`\` 取末段；点开头的隐藏文件
     * （`.txt`）和末位带点的名字不当成有扩展名。
     */
    fun extOf(uri: String): String {
        val path = uri.substringBefore('?').substringBefore('#')
        val last = path.substringAfterLast('/').substringAfterLast('\\')
        val dot = last.lastIndexOf('.')
        if (dot <= 0 || dot == last.length - 1) return ""
        return last.substring(dot + 1).lowercase()
    }

    /**
     * 归一显示名。
     *
     * 顺序：正文标题 [title] 非空就用标题；否则从文件名 [rawName] 去掉与 [ext]
     * 一致的后缀，折叠内部多余空白，去首尾空白。
     *
     * 归一结果若是纯数字（每一位都是 0-9）、空串、或整串就是扩展名本身，返回空串
     * 交上层兜底：相册/导出的「01.musicxml」这类名字念出来是一串数字，分不清哪本
     * 是哪本，不如留给上层用「书名 + 扩展名」占位。
     */
    fun displayName(rawName: String?, ext: String, title: String?): String {
        val foldedTitle = fold(title.orEmpty())
        if (foldedTitle.isNotEmpty()) return foldedTitle

        val base = stripExt(rawName.orEmpty(), ext)
        val folded = fold(base)
        if (folded.isEmpty()) return ""
        if (folded.all { it.isDigit() }) return ""
        if (folded.equals(ext, ignoreCase = true)) return ""
        return folded
    }

    /** 去首尾空白并把内部连续空白折叠成一个空格：标题与文件名走同一套归一。 */
    private fun fold(text: String): String =
        text.trim().split(Regex("\\s+")).joinToString(" ")

    /** 去掉文件名末尾与 [ext] 一致的 `.后缀`；扩展名不匹配或没有点就原样返回。 */
    private fun stripExt(name: String, ext: String): String {
        if (name.isEmpty() || ext.isEmpty()) return name
        val dot = name.lastIndexOf('.')
        if (dot <= 0) return name
        val suffix = name.substring(dot + 1)
        if (suffix.equals(ext, ignoreCase = true)) return name.substring(0, dot)
        return name
    }
}
