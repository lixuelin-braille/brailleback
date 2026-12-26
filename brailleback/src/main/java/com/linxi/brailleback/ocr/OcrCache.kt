/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 识别缓存的清理：同一张图 / 同一本扫描件认过就把文字留在持久目录里，
 * 重开不再等；但认错了（拍歪了、字太小、引擎换档）就要有办法让它重认一次。
 *
 * 缓存键统一是 uri 的 SHA-256 前缀十六进制，目录/淘汰规则见 OcrCacheStore。
 */

package com.linxi.brailleback.ocr

import android.content.Context

internal object OcrCache {

    /** 清掉这个 uri 的全部识别缓存；返回是否真的删了东西。 */
    fun clear(context: Context, uri: String): Boolean = OcrCacheStore.clear(context, uri)
}
