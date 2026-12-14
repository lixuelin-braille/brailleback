/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * SAF 读写的最小封装：批量导出与分卷写盘共用同一套「找同名 / 建文件 / 开流」逻辑。
 *
 * 之前这套逻辑散在 `BatchExportRunner.write()` 里，分卷要再写一遍就必然出现
 * 「单卷覆盖生效、分卷不生效」这种偏门 bug。收成一处之后，覆盖策略只有一个实现：
 * 先按显示名找同名文档，找到就 `openOutputStream(doc, "wt")` 截断重写，
 * 找不到才 `createDocument`——因为 provider 遇同名会自动改名成「书.brf (1)」，
 * 那等于用户的「覆盖」变成了「又存一份」。
 */

package com.linxi.brailleback.batch

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

import java.io.IOException
import java.io.OutputStream

internal object SafDocuments {

    private const val TAG = "SafDocuments"

    /** 输出目录里已有的文件名。列不出目录时返回空集（去重退化成只按批内重名）。 */
    fun listNames(context: Context, tree: Uri): Set<String> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree))
        val names = HashSet<String>()
        try {
            context.contentResolver.query(
                children,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    cursor.getString(0)?.let { names += it }
                }
            }
        } catch (e: SecurityException) {
            Log.w(TAG, "列目录失败: ${e.message}")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "目录 uri 不合法: ${e.message}")
        }
        return names
    }

    /** 在输出目录里按显示名找已有文档；找不到或列不出目录都给 null。 */
    fun findDocument(context: Context, tree: Uri, fileName: String): Uri? = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(
            children,
            arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            "${DocumentsContract.Document.COLUMN_DISPLAY_NAME} = ?",
            arrayOf(fileName),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
            } else {
                null
            }
        }
    } catch (e: SecurityException) {
        Log.w(TAG, "列目录失败，无法覆盖: ${e.message}")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "目录 uri 不合法: ${e.message}")
        null
    }

    /**
     * 打开一份输出的写流。[overwrite] 为真时先找同名文档截断重写，否则新建。
     *
     * 返回 null 表示这个文件写不了（provider 拒绝、权限没了），调用方记 WRITE 失败。
     */
    fun openWrite(
        context: Context,
        tree: Uri,
        fileName: String,
        mime: String,
        overwrite: Boolean,
    ): OutputStream? = try {
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree))
        val existing = if (overwrite) findDocument(context, tree, fileName) else null
        val doc = existing ?: DocumentsContract.createDocument(
            context.contentResolver, parent, mime, fileName)
        if (doc == null) {
            Log.w(TAG, "建文件失败: $fileName")
            null
        } else {
            val mode = if (existing != null) "wt" else "w"
            val stream = try {
                context.contentResolver.openOutputStream(doc, mode)
            } catch (e: IllegalArgumentException) {
                // 少数 provider 不认 "wt"：退回默认模式，至少内容是对的。
                Log.w(TAG, "不支持截断模式，退回普通写: ${e.message}")
                context.contentResolver.openOutputStream(doc)
            }
            if (stream == null) Log.w(TAG, "开流失败: $fileName")
            stream
        }
    } catch (e: IOException) {
        Log.w(TAG, "写盘失败（$fileName）: ${e.message}")
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "没有写这个目录的权限: ${e.message}")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "目录 uri 不合法: ${e.message}")
        null
    }
}
