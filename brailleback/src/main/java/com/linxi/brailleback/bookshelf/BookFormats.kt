/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架「书籍格式」标签判定（纯 JVM）：
 *
 * - 乐谱 / 数理化文档是阅读通道类型，直接念「乐谱」「数理化文档」；
 * - 其余按真实扩展名念大写格式名（TXT / EPUB / PDF / BRF / DOCX…），
 *   比笼统的「普通文档」「盲文电子书」更有信息量；
 * - 没有扩展名才回落按通道的泛称。
 */

package com.linxi.brailleback.bookshelf

internal object BookFormats {

    /** 可展示的具体扩展名（大写）；乐谱/数理化始终走通道名，返回 null。 */
    fun specificExt(kind: BookKind, ext: String): String? = when (kind) {
        BookKind.MUSIC, BookKind.MATH -> null
        BookKind.BRAILLE, BookKind.DOCUMENT ->
            ext.trim().lowercase().takeIf { it.isNotEmpty() }?.uppercase()
    }
}
