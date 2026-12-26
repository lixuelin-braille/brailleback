/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 字数缓存：按书籍 uri 持久化「解析时算出的总字数」。
 *
 * 为什么单独存一个小偏好文件而不塞回 bookshelf 的 StringSet：
 * 1. 阅读器解析出正文时只改字数一项，不必重写整张书架表；
 * 2. 书架渲染每次滚动直接读缓存，绝不对大书实时统计。
 */

package com.linxi.brailleback.bookshelf

import android.content.Context

internal object BookWordCountStore {

    private const val PREFS_NAME = "book_word_counts"

    private fun keyOf(uri: String): String = "w_$uri"

    /** 读缓存；没有或数据不合法返回 null（书架就不念字数）。 */
    fun read(context: Context, uri: String): Int? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (!prefs.contains(keyOf(uri))) return null
        val v = prefs.getLong(keyOf(uri), -1L)
        return if (v in 0..Int.MAX_VALUE.toLong()) v.toInt() else null
    }

    /** 写入解析得到的字数；负数忽略。 */
    fun write(context: Context, uri: String, count: Int) {
        if (count < 0) return
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(keyOf(uri), count.toLong()).apply()
    }

    /** 删除书籍或重新导入时清掉旧缓存，避免沿用上一份文件的数字。 */
    fun remove(context: Context, uri: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(keyOf(uri)).apply()
    }
}
