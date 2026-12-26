/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * docs/254 03-09：「单文件方数上限」行名 / 单位 / 说明随拆分方式动态切换。
 * 按页拆 → 每卷页数 / 页；按方数（行）拆 → 每卷行数 / 行。纯 JVM 单测。
 */

package com.linxi.brailleback.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportSettingsVolumeLabelTest {

    @Test
    fun `按页拆的上限行是页数口径`() {
        val values = ExportSettingsValues(splitMode = "page", volumeLimit = 500)
        assertEquals("页", ExportSettingsModel.volumeUnit("page"))
        assertEquals("每卷页数", ExportSettingsModel.volumeRowName("page"))
        assertTrue(ExportSettingsModel.volumeRowEffect("page").contains("页"))

        val row = ExportSettingsModel.groups(values)
            .flatMap { it.rows }
            .first { it.id == ExportSettingId.VOLUME_LIMIT }
        assertEquals("每卷页数", row.name)
        assertEquals("500 页", row.value)
    }

    @Test
    fun `按方数拆的上限行是行数口径`() {
        val values = ExportSettingsValues(splitMode = "cells", volumeLimit = 1200)
        assertEquals("行", ExportSettingsModel.volumeUnit("cells"))
        assertEquals("每卷行数", ExportSettingsModel.volumeRowName("cells"))
        assertTrue(ExportSettingsModel.volumeRowEffect("cells").contains("行"))

        val row = ExportSettingsModel.groups(values)
            .flatMap { it.rows }
            .first { it.id == ExportSettingId.VOLUME_LIMIT }
        assertEquals("每卷行数", row.name)
        assertEquals("1200 行", row.value)
    }
}
