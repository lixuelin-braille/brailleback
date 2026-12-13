/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架类型与来源判定：纯字符串规则，纯 JVM 可测。
 *
 * 为什么不在这嗅探正文：音乐的 .xml 要正文含 `<score-...` 才算乐谱（口径在
 * music/MusicFileImport.kt），书架快照里没有正文；扩展名这一层只做粗分，
 * 真正拿不准的类型由阅读器打开时记进 ShelfBook.kind，下次入架直接采信记录。
 */

package com.linxi.brailleback.bookshelf

/** 盲文电子书后缀：与 BrailleFileDecoder 内部的盲文后缀同一组（brf/brl/bdo/bdoc）。 */
private val BRAILLE_EXT = setOf("brf", "brl", "bdo", "bdoc")

/** 音乐后缀：.musicxml 直认；.xml 在书架粗分层也归 MUSIC，正文校验留给音乐通道。 */
private val MUSIC_EXT = setOf("musicxml", "xml")

internal object BookKinds {

    /**
     * 判定书的通道类型。
     *
     * 存储里记着的 [remembered] 优先：MATH 没有扩展名特征，MUSIC 的简谱常是
     * .txt，这两类只能靠「打开过对应通道」记住；一旦记过，扩展名粗分不许覆盖。
     * 没记过时按扩展名：musicxml/xml → MUSIC，brf/brl/bdo/bdoc → BRAILLE，
     * 其余 DOCUMENT。
     */
    fun of(ext: String, remembered: BookKind?): BookKind {
        remembered?.let { return it }
        val e = ext.lowercase()
        return when {
            e in MUSIC_EXT -> BookKind.MUSIC
            e in BRAILLE_EXT -> BookKind.BRAILLE
            else -> BookKind.DOCUMENT
        }
    }

    /**
     * 按 URI 前缀判来源。
     *
     * file:// → FILE，content:// → CONTENT，其余 OTHER。前缀匹配天然跳过
     * 查询串（`?q=1`）与片段（`#...`）；scheme 大小写不敏感。
     */
    fun sourceOf(uri: String): BookSource = when {
        uri.startsWith("file://", ignoreCase = true) -> BookSource.FILE
        uri.startsWith("content://", ignoreCase = true) -> BookSource.CONTENT
        else -> BookSource.OTHER
    }
}
