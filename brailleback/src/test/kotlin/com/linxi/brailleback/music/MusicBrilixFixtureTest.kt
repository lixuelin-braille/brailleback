package com.linxi.brailleback.music

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * 夹具驱动：把「参考实现 Brailix 真跑出来的点位」逐格对上我们的编码器。
 *
 * 夹具由 `tools/music/gen-brailix-fixtures.py` 调用 Brailix 的 `translate_tree` 生成，
 * 覆盖音符四种形状×7 级、四档休止、九个音组号、附点、变音、拍号、调号、小节线与终止线、
 * 连线、连音符、音程号。**夹具是判定基准**：这里红了就是我们的实现与 Brailix 不一致，
 * 要么改我们，要么在 [EXEMPT] 里写明例外（并且 docs/237 同步）。
 *
 * 夹具是**静态快照**：CI 里没有 Python，也就没有 Brailix，所以文件本身的 SHA-256 锁在
 * [EXPECTED_SHA256] 里。Brailix 升级或有人手改了夹具，`夹具快照未被改动` 会先红，
 * 提示重跑生成脚本，而不是让点位断言去猜为什么变。哈希按 LF 归一后算，
 * 避免 Windows 的 autocrlf 把 CRLF 检出当成改动。
 *
 * 例外只允许一条理由：BANA 后端本身没发这个符号（它漏功能），比如 `<alter>`。
 */
class MusicBrilixFixtureTest {

    private data class Case(val id: String, val kind: String, val xml: String, val expected: List<String>)

    @Test
    fun `夹具快照未被改动`() {
        val digest = MessageDigest.getInstance("SHA-256").digest(normalizedOf(resourceBytes()))
        val hex = digest.joinToString("") { "%02x".format(it) }
        assertEquals(
            "brailix-music-points.json 与锁定的快照不一致：要么有人手改了夹具，" +
                "要么重跑 tools/music/gen-brailix-fixtures.py 重新生成（需要本机 " +
                "D:\\软件\\brailix-test\\brailix-repo-src 与 Python）；确实要换快照就同步改 EXPECTED_SHA256。",
            EXPECTED_SHA256,
            hex,
        )
    }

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

    private fun resourceBytes(): ByteArray {
        val stream = javaClass.getResourceAsStream(RESOURCE)
            ?: error("缺少夹具 $RESOURCE（先跑 tools/music/gen-brailix-fixtures.py）")
        return stream.use { it.readBytes() }
    }

    /** 哈希按 LF 归一后再算：Windows 的 autocrlf 会把检出写成 CRLF，那不是内容改动。 */
    private fun normalizedOf(bytes: ByteArray): ByteArray =
        String(bytes, StandardCharsets.UTF_8).replace("\r\n", "\n").toByteArray(StandardCharsets.UTF_8)

    private fun loadCases(): List<Case> {
        val text = String(normalizedOf(resourceBytes()), StandardCharsets.UTF_8)
        val root = InputStreamReader(text.byteInputStream(StandardCharsets.UTF_8), StandardCharsets.UTF_8)
            .use { reader -> JsonParser.parseReader(reader).asJsonObject }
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
        /** 夹具在仓库里的路径（classpath）。 */
        const val RESOURCE: String = "/music/brailix-music-points.json"

        /**
         * `tools/music/gen-brailix-fixtures.py` 生成的那份夹具的 SHA-256（LF 归一后）。
         * 87 条用例：note 28、key 14、octave 9、interval 7、meter 6、accidental 5、
         * tuplet 5、rest 4、barline 5、dot 2、tie 1、slur 1。
         */
        const val EXPECTED_SHA256: String = "0661639eb22680e35f765d8a231aeae515a3fd31836f338446b7a7077a90da14"

        /** 例外：Brailix 后端漏发、我们按 docs/237 明确补上的用例。 */
        val EXEMPT: Map<String, String> = emptyMap()
    }
}
