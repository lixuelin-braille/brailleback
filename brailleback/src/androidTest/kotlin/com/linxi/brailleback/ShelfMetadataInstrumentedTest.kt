/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 仪器测试：字数缓存读写，以及导出折行统一进导出设置后的旧偏好迁移。
 */

package com.linxi.brailleback

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.googlecode.eyesfree.utils.SettingsStore
import com.linxi.brailleback.bookshelf.BookWordCountStore
import com.linxi.brailleback.export.ExportRuntime
import com.linxi.brailleback.export.ExportSettingId
import com.linxi.brailleback.export.ExportSettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ShelfMetadataInstrumentedTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val uri = "content://test/shelf-metadata-book.txt"

    @Before
    fun clean() {
        BookWordCountStore.remove(context, uri)
        SettingsStore.get(context).edit()
            .remove("export_wrap_mode").remove("export_word_wrap").commit()
    }

    @Test
    fun wordCountCacheRoundTripsAndClears() {
        assertNull(BookWordCountStore.read(context, uri))
        BookWordCountStore.write(context, uri, 12345)
        assertEquals(12345, BookWordCountStore.read(context, uri))
        // 0 是真实值（空书），读得出来；书架展示层再决定省略「0 字」。
        BookWordCountStore.write(context, uri, 0)
        assertEquals(0, BookWordCountStore.read(context, uri))
        BookWordCountStore.remove(context, uri)
        assertNull(BookWordCountStore.read(context, uri))
    }

    @Test
    fun legacyWordWrapBooleanMigratesIntoUnifiedExportPlan() {
        // 旧版只有布尔开关：false = 按方数硬切。
        SettingsStore.get(context).edit()
            .remove("export_wrap_mode").putBoolean("export_word_wrap", false).commit()
        assertEquals(BrailleWrapMode.CELL,
            ExportRuntime.plan(ExportSettingsStore.load(context), liveCells = null).wrapMode)

        // 新键写入后，阅读器与批量共用的同一个导出计划立刻拿到新值。
        ExportSettingsStore.put(context, ExportSettingId.WRAP_MODE, "none")
        assertEquals(BrailleWrapMode.NONE,
            ExportRuntime.plan(ExportSettingsStore.load(context), liveCells = null).wrapMode)
    }
}