package com.linxi.brailleback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 光标覆盖点规则测试。
 *
 * 背景：覆盖点原来一律 `cell or 0xC0`。八点显示器能看见第 7、8 点，六点设备物理上
 * 没有这两点，等于什么都没做——开「显示光标点」也看不到位置（docs/182 §2.2）。
 * 六点分支改为清空该格，靠闪烁显形；八点分支必须与旧字节逐位一致。
 */
class CursorOverlayTest {

    @Test
    fun `八点保留原有点位并加上第七第八点`() {
        // 0x21 = 第 1、6 点；叠加后应为 0xE1
        assertEquals(0xE1.toByte(), CursorOverlay.cell(0x21.toByte(), eightDot = true))
    }

    @Test
    fun `八点空格的格也变成只有第七第八点`() {
        assertEquals(0xC0.toByte(), CursorOverlay.cell(0x00, eightDot = true))
    }

    @Test
    fun `六点清空该格`() {
        assertEquals(0x00.toByte(), CursorOverlay.cell(0x21.toByte(), eightDot = false))
    }

    @Test
    fun `六点不会残留第七第八点`() {
        // 输入本身带 0xC0 时也不能原样留下：六点设备没有这两点，留着等于没标
        assertEquals(0x00.toByte(), CursorOverlay.cell(0xC0.toByte(), eightDot = false))
    }

    @Test
    fun `八点结果只受原有的低六点影响`() {
        // 逐位校验：0x2A = 第 2、4、6 点 → 0xEA
        assertEquals(0xEA.toByte(), CursorOverlay.cell(0x2A.toByte(), eightDot = true))
    }
}
