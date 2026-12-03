package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SlideTextExtractorTest {

    private fun pptx(vararg entries: Pair<String, String>): ByteArray {
        val buffer = ByteArrayOutputStream()
        ZipOutputStream(buffer).use { zip ->
            entries.forEach { (name, xml) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(xml.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return buffer.toByteArray()
    }

    private fun slide(vararg paragraphs: String): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><p:sld xmlns:a=\"a\" xmlns:p=\"p\"><p:cSld><p:spTree>")
        paragraphs.forEach { text ->
            append("<p:sp><p:txBody><a:p><a:r><a:t>").append(text).append("</a:t></a:r></a:p></p:txBody></p:sp>")
        }
        append("</p:spTree></p:cSld></p:sld>")
    }

    @Test
    fun supportsSlideExtensions() {
        assertTrue(SlideTextExtractor.supports("VB教程.PPT"))
        assertTrue(SlideTextExtractor.supports("a.pptx"))
        assertTrue(SlideTextExtractor.supports("a.pps"))
        assertTrue(SlideTextExtractor.supports("a.ppsx"))
        assertFalse(SlideTextExtractor.supports("a.doc"))
        assertFalse(SlideTextExtractor.supports("a.ppt.txt"))
        assertFalse(SlideTextExtractor.supports(null))
    }

    @Test
    fun emptyFileReported() {
        assertEquals(
            SlideTextExtractor.Result.Failure.EmptyFile,
            SlideTextExtractor.extract(ByteArray(0), "a.ppt"),
        )
    }

    @Test
    fun brokenBinaryReported() {
        assertEquals(
            SlideTextExtractor.Result.Failure.Broken,
            SlideTextExtractor.extract(ByteArray(2048) { 0x5A }, "a.ppt"),
        )
    }

    @Test
    fun pptxPagesComeOutInOrderWithNotes() {
        val bytes = pptx(
            "ppt/slides/slide2.xml" to slide("第二页正文"),
            "ppt/slides/slide1.xml" to slide("第一页正文"),
            "ppt/notesSlides/notesSlide1.xml" to slide("讲稿第一句"),
            "ppt/media/image1.png" to "not-a-real-png",
        )
        val result = SlideTextExtractor.extract(bytes, "deck.pptx")
        assertTrue(result is SlideTextExtractor.Result.Success)
        val text = (result as SlideTextExtractor.Result.Success).text
        assertTrue(text.indexOf("第 1 页") in 0 until text.indexOf("第 2 页"))
        assertTrue(text.contains("第一页正文"))
        assertTrue(text.contains("备注："))
        assertTrue(text.contains("讲稿第一句"))
        assertTrue(text.indexOf("讲稿第一句") < text.indexOf("第 2 页"))
    }

    @Test
    fun pptxEntitiesUnescaped() {
        val bytes = pptx("ppt/slides/slide1.xml" to slide("A &amp; B &lt;c&gt; &#65;"))
        val result = SlideTextExtractor.extract(bytes, "deck.pptx") as SlideTextExtractor.Result.Success
        assertTrue(result.text.contains("A & B <c> A"))
    }

    @Test
    fun pptxWithoutSlidesIsNoText() {
        val bytes = pptx("docProps/app.xml" to "<Properties/>")
        assertEquals(
            SlideTextExtractor.Result.Failure.NoText,
            SlideTextExtractor.extract(bytes, "deck.pptx"),
        )
    }
}