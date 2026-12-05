/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 把 OCR 出来的文字存成书架里的一本书。
 *
 * 为什么需要它：识别结果以前只能「用阅读器打开」（文件落在 cache 里），
 * 退出应用或系统清缓存后就没了，用户得重新拍、重新识别。存进书架以后
 * 它和导入的书一样出现在列表里，点开就是阅读器，翻页、进度、盲文点阵都照常。
 *
 * 落点：filesDir/ocr-shelf/ocr-<时间戳>.txt，FileProvider 只读共享；
 * 书架条目只存 uri 与书名，删书不会删文件——留着不占多少空间，也避免
 * 用户误删后又要重新识别。
 */

package com.linxi.brailleback.compose

import android.app.Activity
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
import com.linxi.brailleback.R
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object ShelfTextStore {

    /** 存成功返回这本书的 uri；文本为空或写盘失败返回 null（调用方自己提示）。 */
    fun save(context: Activity, title: String, text: String): Uri? {
        if (text.isBlank()) return null
        val dir = File(context.filesDir, DIR).apply { mkdirs() }
        // 文件名带毫秒：同一秒连存两次也不会互相覆盖。
        val file = File(dir, "ocr-${System.currentTimeMillis()}.txt")
        return try {
            file.writeText(text, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(
                context, "${context.packageName}.fileprovider", file)
            BookshelfController.recordRecent(context, uri.toString(), title)
            uri
        } catch (e: IOException) {
            Log.w(TAG, "写入书架文本失败：${e.message}")
            null
        } catch (e: IllegalArgumentException) {
            // FileProvider 的 authorities 与 manifest 不一致时抛这个。
            Log.w(TAG, "书架文本 uri 生成失败：${e.message}")
            null
        }
    }

    /** 书架里显示的书名：「识字 12-05 14:32」。 */
    fun defaultName(context: Activity): String {
        val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date())
        return context.getString(R.string.ocr_shelf_name, stamp)
    }

    private const val DIR = "ocr-shelf"
    private const val TAG = "ShelfTextStore"
}
