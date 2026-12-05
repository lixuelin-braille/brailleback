/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 删词：搜索结果框里删掉最后一个词。输入框（IME）那一侧交给编辑器自己的
 * Ctrl+Backspace 语义，不走这里；这里只服务搜索模式内部维护的查询串。
 *
 * 纯 Kotlin，可单测。
 */

package com.linxi.brailleback

object WordDeletion {

    /**
     * 去掉最后一个词：先吃掉词尾空白，再吃掉这个词本身，**保留词前的分隔符**。
     *
     * 中文查询串里没有空格分词，于是「一个词」≈ 整段非空白字符；这比删一个
     * 字更接近用户按「删除一个字词」时的预期（整段搜索词一起清掉）。
     */
    fun dropLastWord(text: String): String {
        var end = text.length
        while (end > 0 && text[end - 1].isWhitespace()) end--
        while (end > 0 && !text[end - 1].isWhitespace()) end--
        return text.substring(0, end)
    }
}
