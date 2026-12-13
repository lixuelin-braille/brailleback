package com.linxi.brailleback.music

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * 夹具驱动：把「参考实现 Brailix 真跑出来的点位」逐格对上我们的编码器。
 *
 * 夹具由 `tools/music/gen-brailix-fixtures.py` 调用 Brailix 的 `translate_tree` 生成，
 * 覆盖音符四种形状×7 级、四档休止、九个音组号、附点、变音、拍号、调号、小节线与终止线、
 * 连线、连音符、音程号。**夹具是判定基准**：这里红了就是我们的实现与 Brailix 不一致，
 * 要么改我们，要么在 [EXEMPT] 里写明例外（并且 docs/237 同步）。
 *
 * 例外只允许一条理由：BANA 后端本身没发这个符号（它漏功能），比如 `<alter>`。
 */
class MusicBrilixFixtureTest {

    private data class Case(val id: String, val kind: String, val xml: String, val expected: List<String>)

    @Test
    fun `夹具逐格对齐 Brailix`() {
        val cases = loadCases()
        assertTrue("夹具用例数应 >= 85，实际 ${cases.size}", cases.size >= 85)
        val mismatches = StringBuilder()
        cases.forEach { case ->
            val exemption = EXEMPT[case.id]
            if (exemption != null) return@forEach
            val actual = MusicBraille.encode(case.xml).cells.map(::dotsOf)
            if (actual != case.expected) {
                mismatches.append("\n  ").append(case.id).append("（").append(case.kind).append("）")
                mismatches.append("\n    期望(Brailix): ").append(case.expected.joinToString("|"))
                mismatches.append("\n    实际(我们): ").append(actual.joinToString("|"))
            }
        }
        assertEquals("与 Brailix 点位不一致：$mismatches", "", mismatches.toString())
    }

    @Test
    fun `每条用例都能被我们的编码器解析`() {
        // 夹具 XML 全都能过我们的解析，且点位数组与 Unicode 两条通道逐方一致。
        loadCases().forEach { case ->
            val result = MusicBraille.encode(case.xml)
            assertEquals(case.id, result.cells.size, result.unicode.count { it != '\n' })
        }
    }

    private fun dotsOf(mask: Int): String =
        (1..6).filter { dot -> mask and (1 shl (dot - 1)) != 0 }.joinToString("")

    private fun loadCases(): List<Case> {
        val stream = javaClass.getResourceAsStream("/music/brailix-music-points.json")
            ?: error("缺少夹具 /music/brailix-music-points.json（先跑 tools/music/gen-brailix-fixtures.py）")
        val root = InputStreamReader(stream, StandardCharsets.UTF_8).use { reader ->
            JsonParser.parseReader(reader).asJsonObject
        }
        return root.getAsJsonArray("cases").map { element ->
            val obj = element.asJsonObject
            Case(
                id = obj.get("id").asString,
                kind = obj.get("kind").asString,
                xml = obj.get("xml").asString,
                expected = obj.getAsJsonArray("cells").map { it.asString },
            )
        }
    }

    private companion object {
        /** 例外：Brailix 后端漏发、我们按 docs/237 明确补上的用例。 */
        val EXEMPT: Map<String, String> = emptyMap()
    }
}
