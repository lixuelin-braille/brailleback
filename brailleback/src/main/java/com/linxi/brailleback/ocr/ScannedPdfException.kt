/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描版 PDF：没有文字层的 PDF。
 *
 * 阅读器走到「PDF 没有文字层」时不吞掉这个结论，而是抛这个异常，
 * 让加载层把用户带到逐页识别页（PdfOcrActivity），而不是只弹一句
 * 「请换来源」就结束。
 */

package com.linxi.brailleback.ocr

import android.net.Uri

internal class ScannedPdfException(
    val uri: Uri,
    message: String,
) : Exception(message)
