/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 旁路导出的公共收尾：进度 / 取消 / 半成品清理 / 写后回读 / 完成卡（docs/251 1 期）。
 * 与主 BRF/BRL/文本导出分开放，避免 ReaderExport.kt 函数数继续膨胀。
 */

package com.linxi.brailleback

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import android.widget.Toast
import com.linxi.brailleback.audit.AuditIssueKind
import com.linxi.brailleback.compose.ReaderDialog
import java.io.IOException

/** 旁路导出（原文件 / 汉字版 / 目录 / 摘录）开工：置导出标志并弹可取消的不确定进度框。 */
internal fun BrailleReaderActivity.startBypassExportProgress() {
    mExporting = true
    mExportCancelled = false
    showExportProgress(
        getString(R.string.braille_reader_export_progress_working),
        progress = null,
        cancelEnabled = true,
    )
}

/** 旁路线程统一的取消判断：用户点取消、页面退出或销毁都算取消。 */
internal fun BrailleReaderActivity.isExportWorkCancelled(): Boolean =
    mExportCancelled || isFinishing || isDestroyed

/** 取消时抛协作式取消异常；抽成函数让旁路流程里少写裸 throw。 */
internal fun throwIfExportCancelled(cancelled: Boolean) {
    if (cancelled) throw ExportCancelledException()
}

/**
 * 写后回读：确认目标文件确实能打开且字节数与写出的计数一致。
 * 只读一遍流，不解析内容；校验失败按写盘失败处理，避免「听到已导出、打开却是 0 字节」。
 */
internal fun BrailleReaderActivity.verifyExportReadback(uri: Uri, expectedBytes: Long): Boolean {
    return try {
        var total = 0L
        val stream = contentResolver.openInputStream(uri) ?: return false
        stream.use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
            }
        }
        total == expectedBytes
    } catch (e: IOException) {
        Log.w(BrailleReaderActivity.LOG_TAG, "导出回读失败", e)
        false
    } catch (e: SecurityException) {
        Log.w(BrailleReaderActivity.LOG_TAG, "导出回读无权限", e)
        false
    }
}

/** 写字节并回读校验：字节数对不上时按写盘失败抛出，由调用方清理半成品。 */
internal fun BrailleReaderActivity.writeVerifiedBytes(uri: Uri, bytes: ByteArray) {
    val fileName = displayNameOf(uri) ?: uri.lastPathSegment ?: "export"
    val sink = ReaderSafeSink.open(
        contentResolver, uri, "application/octet-stream", fileName,
    ) ?: error("openOutputStream returned null")
    try {
        sink.write(bytes)
        sink.close()
    } catch (e: IllegalStateException) {
        sink.abort()
        throw e
    } catch (e: java.io.IOException) {
        sink.abort()
        throw e
    }
    val committed = sink.committedUri ?: uri
    if (!verifyExportReadback(committed, bytes.size.toLong())) error("readback mismatch")
}

/** 原文件逐块复制并回读校验：每块边界检查取消，避免大文件复制中途卡住。 */
internal fun BrailleReaderActivity.copyOriginalVerified(source: Uri, target: Uri) {
    val fileName = displayNameOf(target) ?: target.lastPathSegment ?: "export"
    val sink = ReaderSafeSink.open(
        contentResolver, target, "application/octet-stream", fileName,
    ) ?: error("openOutputStream returned null")
    var total = 0L
    try {
        val input = contentResolver.openInputStream(source)
            ?: error("openInputStream returned null")
        input.use { from ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                throwIfExportCancelled(isExportWorkCancelled())
                val read = from.read(buffer)
                if (read <= 0) break
                sink.write(buffer, 0, read)
                total += read
            }
        }
        sink.close()
    } catch (e: IllegalStateException) {
        sink.abort()
        throw e
    } catch (e: java.io.IOException) {
        sink.abort()
        throw e
    }
    val committed = sink.committedUri ?: target
    if (!verifyExportReadback(committed, total)) error("readback mismatch")
}

/** 旁路导出取消：删半成品并统一播报清理结果。 */
internal fun BrailleReaderActivity.finishBypassCancelled(uri: Uri) {
    val cleaned = ExportFileCleanup.deletePartial(contentResolver, uri)
    runOnUiThread {
        dismissExportProgress()
        mExporting = false
        mExportCancelled = false
        val message = getString(
            if (cleaned) R.string.braille_reader_export_cancelled_cleaned
            else R.string.braille_reader_export_cancelled)
        notifyUser(message, Toast.LENGTH_SHORT)
    }
}

/** 旁路导出失败：清理可能留下的半成品，再走统一失败收尾。 */
internal fun BrailleReaderActivity.finishBypassFailure(uri: Uri) {
    ExportFileCleanup.deletePartial(contentResolver, uri)
    runOnUiThread { exportFail() }
}

/** 导出文件父目录的 SAF document uri；拿不到（非 documents uri / provider 不认）时返回 null。 */
internal fun folderUriOfDocument(uri: Uri): Uri? = try {
    val docId = DocumentsContract.getDocumentId(uri)
    val parentId = docId.substringBeforeLast('/', "")
    if (parentId.isEmpty() || uri.authority == null) {
        null
    } else {
        DocumentsContract.buildDocumentUri(uri.authority, parentId)
    }
} catch (e: IllegalArgumentException) {
    Log.w(BrailleReaderActivity.LOG_TAG, "无法解析导出目录", e)
    null
} catch (e: SecurityException) {
    Log.w(BrailleReaderActivity.LOG_TAG, "无法解析导出目录（无权限）", e)
    null
}

/** 导出文件所在目录的显示名（如 Download / 书籍）。 */
internal fun folderNameOfDocument(uri: Uri): String {
    val docId = try {
        DocumentsContract.getDocumentId(uri)
    } catch (e: IllegalArgumentException) {
        Log.w(BrailleReaderActivity.LOG_TAG, "无法读取导出文档 id", e)
        return ""
    }
    val parentId = docId.substringBeforeLast('/', "")
    if (parentId.isEmpty()) return ""
    return parentId.substringAfterLast('/').substringAfter(':', parentId)
}

/** 成功结果追加「位置：目录名」，让读屏用户知道文件落在哪个文件夹。 */
internal fun BrailleReaderActivity.withExportFolder(message: String, uri: Uri): String {
    val folder = folderNameOfDocument(uri)
    return if (folder.isBlank()) message else
        "$message；${getString(R.string.braille_reader_export_folder, folder)}"
}

/** 成功收尾：一行播报（不重复 Toast）+ 完成卡（所在目录 + 打开所在目录）。 */
internal fun BrailleReaderActivity.finishBypassSuccess(uri: Uri, message: String) {
    val full = withExportFolder(message, uri)
    runOnUiThread {
        dismissExportProgress()
        mExporting = false
        mExportCancelled = false
        notifyUser(full, Toast.LENGTH_LONG)
        readerDialog = ReaderDialog.ExportDone(
            title = getString(R.string.braille_reader_export_done_title),
            message = full,
            folderUri = folderUriOfDocument(uri),
            openFolderLabel = getString(R.string.braille_reader_export_open_folder),
            closeLabel = getString(android.R.string.ok),
        )
    }
}

/** 完成卡「打开所在目录」：交给系统文件管理器打开父目录；失败时明确报出位置。 */
internal fun BrailleReaderActivity.openExportFolder(folderUri: Uri) {
    val folder = folderNameOfDocument(folderUri).ifBlank { folderUri.lastPathSegment ?: "" }
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(folderUri, DocumentsContract.Document.MIME_TYPE_DIR)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Log.w(BrailleReaderActivity.LOG_TAG, "打开导出目录失败：没有可处理的应用", e)
        notifyUser(getString(R.string.braille_reader_export_open_failed, folder), Toast.LENGTH_LONG)
    } catch (e: SecurityException) {
        Log.w(BrailleReaderActivity.LOG_TAG, "打开导出目录失败：无权限", e)
        notifyUser(getString(R.string.braille_reader_export_open_failed, folder), Toast.LENGTH_LONG)
    }
}

/** 体检跳过项的中文读法；UI 层只做标签翻译，类别来自 AuditReport.skippedChecks。 */
internal fun BrailleReaderActivity.auditKindLabel(kind: AuditIssueKind): String = when (kind) {
    AuditIssueKind.UNMAPPED_CHARACTER ->
        getString(R.string.braille_reader_audit_skipped_unmapped)
    AuditIssueKind.CONTRACTION_DENSITY ->
        getString(R.string.braille_reader_audit_skipped_contraction)
    else -> kind.name
}
