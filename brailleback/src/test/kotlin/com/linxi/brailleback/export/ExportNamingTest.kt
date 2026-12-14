/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 同名三策略契约（纯 JVM）：改名 / 跳过 / 覆盖各自的行为必须能逐条钉住，
 * 因为覆盖是不可逆操作——一旦「改名」被写成「覆盖」，用户旧文件就没了。
 */

package com.linxi.brailleback.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportNamingTest {

    @Test
    fun `改名策略撞名加序号且绝不跳过`() {
        val planned = ExportNaming.plan(
            listOf("书.brf", "书.brf", "书.brf"),
            taken = setOf("书.brf"),
        )
        assertEquals(
            listOf("书-2.brf", "书-3.brf", "书-4.brf"),
            planned.map { it.fileName },
        )
        assertTrue("全都得写", planned.none { it.skip })
        assertTrue("第一条就是撞名改出来的", planned.all { it.conflict })
    }

    @Test
    fun `跳过策略不动名字只标跳过`() {
        val planned = ExportNaming.plan(
            listOf("有.brf", "空.brf"),
            taken = setOf("有.brf"),
            policy = DuplicatePolicy.SKIP,
        )
        assertEquals(listOf("有.brf", "空.brf"), planned.map { it.fileName })
        assertTrue(planned[0].skip)
        assertTrue(planned[0].conflict)
        assertFalse(planned[1].skip)
    }

    @Test
    fun `覆盖策略不动名字也不跳过`() {
        val planned = ExportNaming.plan(
            listOf("书.brf"),
            taken = setOf("书.brf"),
            policy = DuplicatePolicy.OVERWRITE,
        )
        assertEquals("书.brf", planned[0].fileName)
        assertFalse("覆盖不跳过", planned[0].skip)
        assertTrue("但要标出来，界面才好念「将覆盖」", planned[0].conflict)
    }

    @Test
    fun `策略键映射未知按改名`() {
        assertEquals(DuplicatePolicy.RENAME, DuplicatePolicy.of("rename"))
        assertEquals(DuplicatePolicy.SKIP, DuplicatePolicy.of("skip"))
        assertEquals(DuplicatePolicy.OVERWRITE, DuplicatePolicy.of("overwrite"))
        assertEquals(DuplicatePolicy.RENAME, DuplicatePolicy.of("什么都不是"))
    }

    @Test
    fun `拆分卷名按命名规则与同名策略算`() {
        val index = ExportNaming.splitNames("书", "brf", 2, "book_index")
        assertEquals(listOf("书-01.brf", "书-02.brf"), index.map { it.fileName })

        // 只用书名：三卷同名，按改名策略依次加序号，保证不覆盖。
        val only = ExportNaming.splitNames("书", "brf", 3, "book_only")
        assertEquals(listOf("书.brf", "书-2.brf", "书-3.brf"), only.map { it.fileName })

        // 只用书名 + 跳过：全部撞名，全部跳过（界面必须汇总「跳过 N 个」）。
        val skipped = ExportNaming.splitNames(
            "书", "brf", 2, "book_only",
            taken = setOf("书.brf"), policy = DuplicatePolicy.SKIP,
        )
        assertTrue(skipped.all { it.skip })
    }

    @Test
    fun `没有扩展名时序号接在名字后面`() {
        assertEquals("书-2", ExportNaming.withSuffix("书", 2))
        assertEquals("书-2.brf", ExportNaming.withSuffix("书.brf", 2))
        assertEquals(".brf-2", ExportNaming.withSuffix(".brf", 2))
    }
}