/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 失败原因的读法：「下一步做什么」，而不是只说「失败了」。
 *
 * 单独放一个文件是因为它同时被批量页（逐条朗读失败清单）与汇总播报使用，
 * 而批量页本身已经够长——把文案表搬出去，页面里只留控制流。
 */

package com.linxi.brailleback.batch

import android.content.Context
import com.linxi.brailleback.R

/** 单本失败原因 → 可朗读的一句话。 */
internal fun BatchFailure.label(context: Context): String = when (this) {
    BatchFailure.OPEN -> context.getString(R.string.batch_export_fail_open)
    BatchFailure.EMPTY -> context.getString(R.string.batch_export_fail_empty)
    BatchFailure.DECODE -> context.getString(R.string.batch_export_fail_decode)
    BatchFailure.NOT_TRANSLATED -> context.getString(R.string.batch_export_fail_not_translated)
    BatchFailure.NO_TRANSLATOR -> context.getString(R.string.batch_export_fail_no_translator)
    BatchFailure.WRITE -> context.getString(R.string.batch_export_fail_write)
    BatchFailure.TRANSLATE -> context.getString(R.string.batch_export_fail_translate)
}
