/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 外部打开（「用其他应用打开」/「分享到」）的格式判定测试。
 *
 * 关键场景都来自真机上的分享行为：微信给 content:// + application/octet-stream，
 * 文件名却是 .brf；也有 provider 连文件名都不给，只剩一个数字 ID。
 */

package com.linxi.brailleback

import com.linxi.brailleback.reader.OpenWithFormats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenWithFormatsTest {

    // ------------------------------------------------------------ 扩展名

    @Test
    fun `wechat style brf with octet stream is still recognized`() {
        // 微信分享 .brf：名字对，MIME 是 application/octet-stream。
        val ext = OpenWithFormats.resolveExt(
            "三国演义.brf",
            "application/octet-stream",
            "content://com.tencent.mm.external.fileprovider/external/1234567",
        )
        assertEquals("brf", ext)
        assertFalse(OpenWithFormats.isUnsupported(ext))
        assertTrue(OpenWithFormats.isKnown(ext))
    }

    @Test
    fun `uppercase extension is lowercased`() {
        assertEquals("txt", OpenWithFormats.resolveExt("README.TXT", null, null))
        assertEquals("docx", OpenWithFormats.extOfName("报告.DOCX"))
        assertTrue(OpenWithFormats.isKnown(OpenWithFormats.extOfName("报告.DOCX")))
    }

    @Test
    fun `legacy office documents are openable by extension`() {
        // .doc / .odt / .fodt / .rtf 都能读，不该在「外部打开」这一步被挡。
        listOf("doc", "odt", "fodt", "rtf").forEach { ext ->
            assertFalse("$ext 不该被判不支持", OpenWithFormats.isUnsupported(ext))
            assertTrue("$ext 应该是已知格式", OpenWithFormats.isKnown(ext))
        }
    }

    @Test
    fun `rtf mime without extension still resolves to rtf`() {
        assertEquals("rtf", OpenWithFormats.resolveExt(null, "application/rtf", null))
        assertEquals(
            "odt",
            OpenWithFormats.resolveExt(
                null,
                "application/vnd.oasis.opendocument.text",
                null,
            ),
        )
    }

    @Test
    fun `path in display name only uses the file name`() {
        assertEquals("epub", OpenWithFormats.extOfName("/storage/emulated/0/Books/书.epub"))
        assertEquals("md", OpenWithFormats.extOfName("C:\\Users\\me\\笔记.md"))
    }

    @Test
    fun `dot files and trailing dot have no extension`() {
        assertEquals("", OpenWithFormats.extOfName(".txt"))
        assertEquals("", OpenWithFormats.extOfName("report."))
        assertEquals("", OpenWithFormats.extOfName(""))
        assertEquals("", OpenWithFormats.extOfName(null))
    }

    // ------------------------------------------------------------ MIME 回退

    @Test
    fun `no extension falls back to mime`() {
        assertEquals("txt", OpenWithFormats.resolveExt("无名文件", "text/plain", "content://x/1"))
        assertEquals("txt", OpenWithFormats.extOfMime("text/plain; charset=utf-8"))
        assertEquals("txt", OpenWithFormats.extOfMime("TEXT/PLAIN"))
        assertEquals("html", OpenWithFormats.extOfMime("text/html"))
        assertEquals(
            "docx",
            OpenWithFormats.extOfMime(
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        )
    }

    @Test
    fun `octet stream carries no mime information`() {
        assertEquals("", OpenWithFormats.extOfMime("application/octet-stream"))
        assertEquals("", OpenWithFormats.extOfMime(" application/octet-stream ; x=1"))
    }

    @Test
    fun `unknown extension prefers mime over guessing`() {
        // .kfx 认不出：先看 MIME（这里说是 text/plain），别直接跳到 URI 末段。
        assertEquals(
            "txt",
            OpenWithFormats.resolveExt("书.kfx", "text/plain", "content://x/书.kfx"),
        )
    }

    // ------------------------------------------------------------ 不支持

    @Test
    fun `pdf is supported now that the text layer is extracted`() {
        val ext = OpenWithFormats.resolveExt("论文.pdf", "application/pdf", "content://x/1")
        assertEquals("pdf", ext)
        assertTrue(OpenWithFormats.isKnown(ext))
        assertFalse(OpenWithFormats.isUnsupported(ext))
    }

    @Test
    fun `mobi is supported after the palmdoc extractor landed`() {
        // 名字被抹成数字 ID，只剩 MIME 能表态：azw3 现在要放行。
        val ext = OpenWithFormats.resolveExt(
            null, "application/vnd.amazon.ebook", "content://x/1234")
        assertEquals("azw3", ext)
        assertTrue(OpenWithFormats.isKnown(ext))
        assertFalse(OpenWithFormats.isUnsupported(ext))
    }

    @Test
    fun `prc suffix is recognised as kindle`() {
        val ext = OpenWithFormats.resolveExt("旧书.prc", null, "content://x/9")
        assertEquals("prc", ext)
        assertTrue(OpenWithFormats.isKnown(ext))
        assertFalse(OpenWithFormats.isUnsupported(ext))
        val mobiMime = OpenWithFormats.resolveExt(null, "application/x-mobipocket-ebook",
            "content://x/1234")
        assertEquals("mobi", mobiMime)
    }

    @Test
    fun `pdf mime without extension resolves to pdf`() {
        // 名字被抹掉，只剩 PDF 的 MIME：要认出是 pdf，不能当纯文本。
        val ext = OpenWithFormats.resolveExt(null, "application/pdf", "content://x/1234")
        assertEquals("pdf", ext)
        assertTrue(OpenWithFormats.isKnown(ext))
    }

    // ------------------------------------------------------------ 图片转 OCR

    @Test
    fun `image extensions route to ocr instead of being rejected`() {
        // 微信常把 .jpg 报成 octet-stream：靠显示名认出来，转给拍照识字，不是「不支持」。
        val jpg = OpenWithFormats.resolveExt(
            "作业.jpg", "application/octet-stream", "content://x/1234")
        assertEquals("jpg", jpg)
        assertTrue(OpenWithFormats.isImage(jpg))
        assertFalse(OpenWithFormats.isUnsupported(jpg))

        val pngByMime = OpenWithFormats.resolveExt(null, "image/png", "content://x/1234")
        assertEquals("png", pngByMime)
        assertTrue(OpenWithFormats.isImage(pngByMime))

        OpenWithFormats.IMAGE_EXT.forEach { ext ->
            assertTrue("$ext 应该是已知格式", OpenWithFormats.isKnown(ext))
            assertTrue("$ext 应该走 OCR", OpenWithFormats.isImage(ext))
            assertFalse("$ext 不该被判不支持", OpenWithFormats.isUnsupported(ext))
        }
    }

    @Test
    fun `archive formats stay unsupported`() {
        listOf("zip", "rar", "7z", "wps").forEach { ext ->
            assertTrue("$ext 仍应判不支持", OpenWithFormats.isUnsupported(ext))
        }
    }

    // ------------------------------------------------------------ URI 末段与兜底

    @Test
    fun `content uri without extension falls back to plain text`() {
        val uri = "content://media/external/file/1000000123"
        val ext = OpenWithFormats.resolveExt(null, null, uri)
        assertEquals("", ext)
        assertEquals("txt", OpenWithFormats.effectiveExt(ext))
        assertEquals("未命名.txt",
            OpenWithFormats.placeholderName(null, uri, ext, fallbackBase = "未命名"))
    }

    @Test
    fun `content uri with file name still yields extension`() {
        assertEquals("brl", OpenWithFormats.extOfUri(
            "content://com.android.externalstorage.documents/document/primary%3ABooks%2Fa.brl"))
        assertEquals("txt", OpenWithFormats.extOfUri("file:///sdcard/Download/a.txt?x=1"))
        assertEquals("", OpenWithFormats.extOfUri("content://x/1234"))
        assertEquals("", OpenWithFormats.extOfUri(null))
    }

    // ------------------------------------------------------------ 书架占位名

    @Test
    fun `placeholder name prefers provider display name`() {
        assertEquals(
            "秋天的怀念.brf",
            OpenWithFormats.placeholderName(
                "秋天的怀念.brf", "content://x/1234", "brf", fallbackBase = "未命名"),
        )
        assertEquals(
            "秋天的怀念.brf",
            OpenWithFormats.placeholderName(
                "  ", "content://x/秋天的怀念.brf", "brf", fallbackBase = "未命名"),
        )
        assertEquals(
            "未命名.epub",
            OpenWithFormats.placeholderName(null, "content://x/987654", "epub", "未命名"),
        )
    }
}
