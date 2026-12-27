/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 可折叠目录行展开顺序单测：默认全折叠，展开哪篇只铺哪篇的小标题。
 */

package com.linxi.brailleback

import com.linxi.brailleback.reader.ReaderChapters
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderTocTreeTest {
    private val groups = listOf(
        ReaderChapters.TocGroup("第一篇 探寻红色中国", 0, 4),
        ReaderChapters.TocGroup("第二篇 去红都的道路", 4, 4),
        ReaderChapters.TocGroup("第三篇 在保安", 8, 2),
    )

    private fun pairs(slots: List<TocTreeSlot>) =
        slots.map { it.groupIndex to it.chapterIndex }

    @Test
    fun allCollapsedShowsOnlyGroupHeadings() {
        val rows = tocTreeSlots(groups, emptySet())

        assertEquals(listOf(0 to -1, 1 to -1, 2 to -1), pairs(rows))
    }

    @Test
    fun expandingOneGroupOnlyInsertsItsChildren() {
        val rows = tocTreeSlots(groups, setOf(1))

        assertEquals(
            listOf(0 to -1, 1 to -1, -1 to 4, -1 to 5, -1 to 6, -1 to 7, 2 to -1),
            pairs(rows),
        )
    }

    @Test
    fun expandedGroupsRemainIndependent() {
        val rows = tocTreeSlots(groups, setOf(0, 2))

        assertEquals(
            listOf(
                0 to -1, -1 to 0, -1 to 1, -1 to 2, -1 to 3,
                1 to -1,
                2 to -1, -1 to 8, -1 to 9,
            ),
            pairs(rows),
        )
    }

    @Test
    fun unknownExpandedGroupIsIgnored() {
        val rows = tocTreeSlots(groups, setOf(9))

        assertEquals(listOf(0 to -1, 1 to -1, 2 to -1), pairs(rows))
    }
}