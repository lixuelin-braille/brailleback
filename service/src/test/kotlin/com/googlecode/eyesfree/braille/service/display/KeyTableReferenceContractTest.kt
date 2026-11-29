/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.googlecode.eyesfree.braille.service.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 键位表与驱动源码的引用契约。
 *
 * <p>背景：驱动在 braille.c 里用 {@code KEY_TABLE_DEFINITION(name)} /
 * {@code DEFINE_KEY_TABLE(name)} 声明「这个型号用哪张键表」，键表却是一堆
 * 独立的 .ktb/.kti 文件。两边任何一边更新落后，真机上的后果都是同一种：
 * 连接成功、出点正常，但一个按键都绑不上，只剩「未识别按键」。
 * 典型事故：EuroBraille 的 b.note / b.book、HandyTech 的 Activator Pro，
 * 驱动引用了 bnote/bbook/acp 三张表，但表根本没进仓库。
 *
 * <p>这里钉死两条：
 *
 * 1. 已编入的驱动引用到的每一张键表，磁盘上必须有；
 * 2. 每张表里的 {@code include} 必须能解析到真实文件（否则整张表编译失败，
 *    与「表不存在」等价）。
 */
class KeyTableReferenceContractTest {

    /** 上游 brltty 自己也没有的表，属驱动里的失效引用，不算本仓库的缺口。 */
    private val knownUnresolved = setOf("pm/model.ktb")

    private fun root(): File {
        val candidates = listOf(File("."), File(".."), File("../.."))
        return candidates.firstOrNull { File(it, "service/tables/keytables").isDirectory }
            ?: error("找不到仓库根（cwd=${System.getProperty("user.dir")}）")
    }

    private fun tableDir(): File = File(root(), "service/tables/keytables")

    private fun driverDir(): File =
        File(root(), "service/jni/brlttywrapper/third_party/brltty/Drivers/Braille")

    /** Android.mk 的 build-braille-drivers 名单，即真正编进 .so 的驱动。 */
    private fun builtDrivers(): List<String> {
        val mk = File(root(), "service/jni/brlttywrapper/Android.mk").readText()
        val start = mk.indexOf("build-braille-drivers")
        assertTrue("Android.mk 里找不到 build-braille-drivers 名单", start >= 0)
        val end = mk.indexOf(")", start)
        assertTrue("build-braille-drivers 名单没有闭合括号", end > start)
        return mk.substring(start, end)
            .substringAfter("build-braille-drivers")
            .split('\\', '\n', '\r', ' ', '\t', ',')
            .map { it.trim() }
            .filter { it.matches(Regex("[A-Z][A-Za-z0-9]+")) }
    }

    private fun driverCode(dir: File): String? {
        val makefile = File(dir, "Makefile.in")
        if (!makefile.isFile) return null
        return Regex("DRIVER_CODE\\s*=\\s*(\\S+)").find(makefile.readText())
            ?.groupValues?.get(1)
    }

    @Test
    fun `驱动引用的键表都必须存在于仓库`() {
        val referenced = sortedSetOf<String>()
        val drivers = builtDrivers()
        assertTrue("没解析出已编入的驱动名单", drivers.isNotEmpty())

        for (name in drivers) {
            val dir = File(driverDir(), name)
            if (!dir.isDirectory) continue
            val code = driverCode(dir) ?: continue
            val sources = dir.listFiles { f -> f.isFile && (f.extension == "c" || f.extension == "h") }
                ?: continue
            for (source in sources) {
                val text = source.readText()
                val patterns = listOf(
                    Regex("KEY_TABLE_DEFINITION\\s*\\(\\s*([A-Za-z0-9_-]+)\\s*\\)"),
                    Regex("DEFINE_KEY_TABLE\\s*\\(\\s*([A-Za-z0-9_-]+)\\s*\\)"),
                )
                for (pattern in patterns) {
                    for (match in pattern.findAll(text)) {
                        referenced.add("$code/${match.groupValues[1]}.ktb")
                    }
                }
            }
        }

        assertTrue("一个键表引用都没扫到，正则已失效", referenced.isNotEmpty())

        val missing = referenced.filter { !File(tableDir(), it).isFile && it !in knownUnresolved }
        assertEquals(
            "以下键表被驱动引用但仓库里没有：接上对应机型时一条键位都绑不上，" +
                "表现就是「连接成功、出点正常、所有按键都报未识别」",
            emptyList<String>(),
            missing,
        )

        val staleAllowlist = knownUnresolved.filter { File(tableDir(), it).isFile || it !in referenced }
        assertEquals(
            "已知失效引用的白名单该更新了（表已补上或引用已消失）",
            emptySet<String>(),
            staleAllowlist.toSet(),
        )
    }

    @Test
    fun `表内 include 必须能解析到文件`() {
        val problems = mutableListOf<String>()
        tableDir().walkTopDown()
            .filter { it.isFile && (it.extension == "ktb" || it.extension == "kti") }
            .forEach { file ->
                val relative = file.relativeTo(tableDir()).invariantSeparatorsPath
                val parent = relative.substringBeforeLast('/', "")
                file.readLines().forEach { line ->
                    val match = Regex("^\\s*include\\s+(\\S+)\\s*$").find(line) ?: return@forEach
                    val include = match.groupValues[1]
                    // Papenmeier 用 status{statusKeys}.kti 做变量拼接，静态无法解析。
                    if (include.contains('{')) return@forEach
                    val resolved = when {
                        include.startsWith("../") -> include.removePrefix("../")
                        parent.isEmpty() -> include
                        else -> "$parent/$include"
                    }
                    if (!File(tableDir(), resolved).isFile) {
                        problems.add("$relative -> $include")
                    }
                }
            }

        assertEquals(
            "以下 include 指向不存在的文件：整张表会编译失败，等同「表不存在」",
            emptyList<String>(),
            problems.sorted(),
        )
    }
}
