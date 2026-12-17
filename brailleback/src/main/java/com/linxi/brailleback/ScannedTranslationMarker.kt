/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描件翻译缓存的「已翻译原文前缀」标记。
 *
 * 扫描件原文是分批长出来的：先翻前 6 页，后台续认再往后追加。缓存里记下
 * 「翻到哪个原文长度、这段前缀的 hash」，重开时如果当前原文以它开头，就能
 * 直接复用已翻前缀，只翻新增的尾部；如果原文被改过/短了则不复用，避免错位。
 *
 * 纯 Kotlin，方便 JVM 单测。
 */

package com.linxi.brailleback

internal object ScannedTranslationMarker {

    private const val PREFIX = "scan:"

    /** 与 String.hashCode 同一算法，只算前 [length] 个字符。 */
    fun prefixHash(text: String, length: Int): Int {
        var hash = 0
        for (i in 0 until length) {
            hash = 31 * hash + text[i].code
        }
        return hash
    }

    fun encode(sourceText: String): String =
        "$PREFIX${sourceText.length}:${sourceText.hashCode()}"

    /** 标记与 [sourceText] 的前缀匹配则返回已翻前缀长度（可为全文长度），否则 null。 */
    fun matchingPrefixLength(marker: String?, sourceText: String): Int? {
        val trimmed = marker?.trim() ?: return null
        if (!trimmed.startsWith(PREFIX)) return null
        val parts = trimmed.removePrefix(PREFIX).split(':')
        val length = parts.getOrNull(0)?.toIntOrNull() ?: return null
        val hash = parts.getOrNull(1)?.toIntOrNull() ?: return null
        if (parts.size != 2 || length <= 0 || length > sourceText.length) return null
        return length.takeIf { prefixHash(sourceText, it) == hash }
    }
}
