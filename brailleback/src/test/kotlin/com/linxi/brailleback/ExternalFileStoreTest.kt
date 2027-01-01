package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalFileStoreTest {

    @Test
    fun keepsChineseNameAndExtension() {
        assertEquals(
            "英语3500词（带页码）.brf",
            ExternalFileStore.safeFileName("英语3500词（带页码）.brf", "brf"),
        )
    }

    @Test
    fun stripsDirectoryAndReplacesUnsafeChars() {
        assertEquals(
            "a_b_c.brf",
            ExternalFileStore.safeFileName("../../evil/a:b?c.brf", "brf"),
        )
    }

    @Test
    fun appendsResolvedExtensionWhenDisplayNameMissesIt() {
        assertEquals("无后缀书名.brf", ExternalFileStore.safeFileName("无后缀书名", "brf"))
    }

    @Test
    fun blankNameFallsBackToBook() {
        assertEquals("book.brf", ExternalFileStore.safeFileName("   ", "brf"))
        assertEquals("book.brf", ExternalFileStore.safeFileName("..", "brf"))
    }

    @Test
    fun longNameIsTruncatedByUtf8BytesAndKeepsExtension() {
        val result = ExternalFileStore.safeFileName("书".repeat(200) + ".brf", "brf")
        assertTrue(result.toByteArray(Charsets.UTF_8).size <= 180)
        assertTrue(result.endsWith(".brf"))
        assertTrue(result.startsWith("书"))
    }
}
