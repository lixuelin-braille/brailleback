/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架条目打开阅读器时的通道路由：纯 JVM 规则，不碰 Context / SAF / 偏好，
 * 可在单测里直接验证 kind → extra 的映射。
 *
 * 阅读页只有 [com.linxi.brailleback.BrailleReaderActivity] 一套，这里只决定
 * 这本书带哪个 extra 进阅读器，不另起第二套阅读界面：
 * - MATH → EXTRA_MATH_DOC（数理化题目文档通道）
 * - MUSIC → EXTRA_MUSIC_DOC（乐谱通道）
 * - BRAILLE / DOCUMENT / 未记 → EXTRA_URI（普通盲文 / 文档通道）
 */

package com.linxi.brailleback.bookshelf

/** 进阅读器时走的通道；与 BrailleReaderActivity 的三个 extra 一一对应。 */
internal enum class ShelfReaderChannel { MATH_DOC, MUSIC_DOC, URI }

/** 一条路由结论：目标阅读页固定为 BrailleReaderActivity，[channel] 决定携带的 extra。 */
internal data class ShelfReaderRoute(
    val channel: ShelfReaderChannel,
    val uri: String,
)

internal object ShelfReaderRoutePolicy {

    /**
     * 按保存的类型 [kind] 路由。
     *
     * 记过的 MATH / MUSIC 优先走对应通道；盲文 / 文档 / 没记类型的都回落
     * [ShelfReaderChannel.URI]，由阅读器按内容继续分派（盲文点位 / 明眼文字翻译）。
     */
    fun route(uri: String, kind: BookKind?): ShelfReaderRoute = when (kind) {
        BookKind.MATH -> ShelfReaderRoute(ShelfReaderChannel.MATH_DOC, uri)
        BookKind.MUSIC -> ShelfReaderRoute(ShelfReaderChannel.MUSIC_DOC, uri)
        BookKind.BRAILLE, BookKind.DOCUMENT, null -> ShelfReaderRoute(ShelfReaderChannel.URI, uri)
    }
}
