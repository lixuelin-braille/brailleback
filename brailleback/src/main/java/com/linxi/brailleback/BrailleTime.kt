/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 点显器报时用的时间文案：24 小时制「HH:mm」，例如 12:34。 */
internal object BrailleTime {
    fun nowText(nowMillis: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(nowMillis))
}
