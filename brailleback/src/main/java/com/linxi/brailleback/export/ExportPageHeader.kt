/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 导出页眉生成器：阅读器单本导出与批量导出共用同一口径。
 *
 * 「第 N 页」必须走当前翻译表正向译成点位，并用 Unicode 盲文表示，
 * 不能写死点阵；缓存同一页的译文，避免批量反复翻译同一个页眉。
 */

package com.linxi.brailleback.export

import com.googlecode.eyesfree.braille.translate.BrailleTranslator

internal fun exportPageHeader(
    translator: BrailleTranslator,
    template: String,
): (Int) -> String {
    val cache = HashMap<Int, String>()
    return { page ->
        cache.getOrPut(page) {
            val cells = translator.translate(template.format(page), 0)?.cells
            buildString {
                cells?.forEach { byte ->
                    append((0x2800 + (byte.toInt() and 0x3F)).toChar())
                }
            }
        }
    }
}
