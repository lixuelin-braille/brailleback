/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 纯 JVM 单测：书架条目打开阅读器时的 kind → 通道路由（见 ShelfReaderRoutePolicy）。
 * 阅读页只有 BrailleReaderActivity 一套，这里钉住各类别落到哪个 extra，
 * 防止以后再长出第二套阅读界面或把数理化 / 乐谱通道走错。
 */

package com.linxi.brailleback.bookshelf

import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfReaderRouteTest {

    private val uri = "content://documents/primary:Books/題.docx"

    @Test
    fun mathGoesToMathDocChannel() {
        val route = ShelfReaderRoutePolicy.route(uri, BookKind.MATH)
        assertEquals(ShelfReaderChannel.MATH_DOC, route.channel)
        assertEquals(uri, route.uri)
    }

    @Test
    fun musicGoesToMusicDocChannel() {
        val route = ShelfReaderRoutePolicy.route(uri, BookKind.MUSIC)
        assertEquals(ShelfReaderChannel.MUSIC_DOC, route.channel)
        assertEquals(uri, route.uri)
    }

    @Test
    fun brailleGoesToUriChannel() {
        assertEquals(
            ShelfReaderChannel.URI,
            ShelfReaderRoutePolicy.route(uri, BookKind.BRAILLE).channel,
        )
    }

    @Test
    fun documentGoesToUriChannel() {
        assertEquals(
            ShelfReaderChannel.URI,
            ShelfReaderRoutePolicy.route(uri, BookKind.DOCUMENT).channel,
        )
    }

    @Test
    fun unknownKindFallsBackToUriChannel() {
        assertEquals(
            ShelfReaderChannel.URI,
            ShelfReaderRoutePolicy.route(uri, null).channel,
        )
    }
}
