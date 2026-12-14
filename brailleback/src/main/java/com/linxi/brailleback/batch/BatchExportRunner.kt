/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量导出的单本处理：读文件 → 取阅读流 → 编码 → 写进用户选的目录。
 *
 * 和阅读器里那条导出路径的区别只在「入口」：那边流已经在内存里（读者正看着），
 * 这边每本都要现场解码。因此这里有两条铁律：
 * 1. 一次只装一本——本方法的局部变量在下一本开始前就没人引用了，堆里不会攒书；
 * 2. 没有翻译缓存就明确判「未翻译」，绝不在后台现跑一遍整本翻译：批量翻译
 *    几十本会把手机烤热、耗电，而且用户等不到结果也没法中途用机。
 *
 * 不跑转译体检：体检要把全书按版面重走一遍，批量里等于 CPU 翻倍。
 * 需要体检就在阅读器里单本导（那边会逐条念清单）。
 */

package com.linxi.brailleback.batch

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

import com.linxi.brailleback.BrailleBackTranslation
import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleExportResult
import com.linxi.brailleback.BrailleExporter
import com.linxi.brailleback.BrailleFileDecoder
import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.PageGeometry
import com.linxi.brailleback.R
import com.linxi.brailleback.ReaderTranslationCache

import java.io.IOException
import java.nio.charset.StandardCharsets

/** 单本失败的原因；每一条都要能对用户说清「下一步做什么」。 */
internal enum class BatchFailure {
    OPEN,
    EMPTY,
    DECODE,
    NOT_TRANSLATED,
    NO_TRANSLATOR,
    WRITE,
}

/** 单本结果：成功时 [warnings] 带着三类计数，失败时 [failure] 说明原因。 */
internal data class BatchItemResult(
    val fileName: String,
    val bookName: String,
    val failure: BatchFailure? = null,
    val warnings: BrailleExportResult? = null,
) {
    val ok: Boolean get() = failure == null
}

/**
 * 整批共用的参数：进线程前就定死，逐本之间不再变。
 *
 * [pageHeader] 为 null 有两种可能——用户关了页码，或翻译服务没就绪；
 * 两者对用户的说法不同，所以 [pageNumbersWanted] 单独带着这个事实。
 */
internal data class BatchJob(
    val format: BrailleExportFormat,
    val geometry: PageGeometry,
    val wrapMode: BrailleWrapMode,
    val pageHeader: ((Int) -> String)? = null,
    val pageNumbersWanted: Boolean = false,
    val tableName: String = "unknown",
    val backTranslate: ((ByteArray) -> String?)? = null,
    /**
     * 「同名文件处理」是覆盖时置真：写盘前先找同名文档并截断重写，
     * 而不是再 `createDocument` 让 provider 自动改名成「书.brf (1)」。
     */
    val overwriteExisting: Boolean = false,
)

internal class BatchExportRunner(private val context: Context) {

    /** 输出目录里已有的文件名；用于开头一次去重，避免批内覆盖用户旧文件。 */
    fun existingNames(tree: Uri): Set<String> {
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
            // 列不出目录不影响导出：去重退化成「只按批内重名」，
            // 覆盖风险由 createDocument 的同名自动改名兜底。
            Log.w(TAG, "列目录失败: ${e.message}")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "目录 uri 不合法: ${e.message}")
        }
        return names
    }

    /**
     * 导出一本。
     *
     * [bookName] 是书名（书架里显示的名字），用来取阅读流标题、判后缀；
     * [fileName] 是已经去重好的目标文件名。
     *
     * 外面这层 catch 是刻意宽：
     * 单本出任何意外（厂商 ROM 的 provider 抛奇葩异常、解码器下标越界）
     * 都只该让这一本记失败，不能让整批线程炸掉——批量跑了几十本之后
     * 因为第 37 本一个越界把前面结果一起丢了，是最糟的失败方式。
     */
    @Suppress("TooGenericExceptionCaught")
    fun exportOne(
        tree: Uri,
        uri: Uri,
        bookName: String,
        fileName: String,
        job: BatchJob,
    ): BatchItemResult = try {
        exportOrFail(tree, uri, bookName, fileName, job)
    } catch (e: Exception) {
        Log.w(TAG, "单本导出异常（$bookName）: ${e.message}", e)
        BatchItemResult(fileName, bookName, BatchFailure.DECODE)
    }

    private fun exportOrFail(
        tree: Uri,
        uri: Uri,
        bookName: String,
        fileName: String,
        job: BatchJob,
    ): BatchItemResult {
        val bytes = readAll(uri) ?: return BatchItemResult(fileName, bookName, BatchFailure.OPEN)
        if (bytes.isEmpty()) return BatchItemResult(fileName, bookName, BatchFailure.EMPTY)
        // 原文件另存：不解码、不折行，逐字节复制——这是唯一能拿到「原版」的路径。
        if (job.format == BrailleExportFormat.ORIGINAL) {
            val wrote = write(tree, fileName, job.format.mime, bytes, bookName, job.overwriteExisting)
            return BatchItemResult(
                fileName, bookName,
                if (wrote) null else BatchFailure.WRITE,
            )
        }
        return when (val prepared = prepare(uri, bookName, bytes, job)) {
            is Prepared.Fail -> BatchItemResult(fileName, bookName, prepared.failure)
            is Prepared.Ok -> encodeAndWrite(tree, fileName, bookName, prepared, job)
        }
    }

    private fun encodeAndWrite(
        tree: Uri,
        fileName: String,
        bookName: String,
        prepared: Prepared.Ok,
        job: BatchJob,
    ): BatchItemResult = if (job.format == BrailleExportFormat.HANZI_TXT) {
        encodeHanzi(tree, fileName, bookName, prepared, job)
    } else {
        encodeText(tree, fileName, bookName, prepared, job)
    }

    /** 汉字稿：只有这条路径要反译，判「翻译器不在」也在这里做，编码主函数就短了。 */
    private fun encodeHanzi(
        tree: Uri,
        fileName: String,
        bookName: String,
        prepared: Prepared.Ok,
        job: BatchJob,
    ): BatchItemResult {
        val translate = job.backTranslate
            ?: return BatchItemResult(fileName, bookName, BatchFailure.NO_TRANSLATOR)
        val converted = try {
            BrailleBackTranslation.toHanzi(prepared.stream, translate)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "反译失败: ${e.message}")
            return BatchItemResult(fileName, bookName, BatchFailure.DECODE)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "反译参数不合法: ${e.message}")
            return BatchItemResult(fileName, bookName, BatchFailure.DECODE)
        }
        val header = if (converted.uncertainCount > 0) {
            context.getString(R.string.braille_reader_export_hanzi_header, converted.uncertainCount)
        } else {
            context.getString(R.string.braille_reader_export_hanzi_header_clean)
        }
        val body = "$header\n${converted.text}\n".toByteArray(StandardCharsets.UTF_8)
        val wrote = write(tree, fileName, job.format.mime, body, bookName, job.overwriteExisting)
        return BatchItemResult(
            fileName, bookName,
            if (wrote) null else BatchFailure.WRITE,
        )
    }

    /** BRF / BRL / 盲文 txt：走共享导出器，版面档与折行口径全由调用方给定。 */
    private fun encodeText(
        tree: Uri,
        fileName: String,
        bookName: String,
        prepared: Prepared.Ok,
        job: BatchJob,
    ): BatchItemResult {
        val result = try {
            BrailleExporter.export(
                prepared.stream,
                job.format,
                job.geometry,
                job.wrapMode,
                rules = null,
                pageHeader = job.pageHeader,
                listCells = emptySet(),
            )
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "编码参数不合法: ${e.message}")
            return BatchItemResult(fileName, bookName, BatchFailure.DECODE)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "编码失败: ${e.message}")
            return BatchItemResult(fileName, bookName, BatchFailure.DECODE)
        }
        val bytes = if (job.format == BrailleExportFormat.BRF) {
            result.content.toByteArray(StandardCharsets.US_ASCII)
        } else {
            result.content.toByteArray(StandardCharsets.UTF_8)
        }
        val wrote = write(tree, fileName, job.format.mime, bytes, bookName,
            job.overwriteExisting)
        return BatchItemResult(
            fileName, bookName,
            if (wrote) null else BatchFailure.WRITE,
            result,
        )
    }

    // ------------------------------------------------------------------ 取流

    private sealed interface Prepared {
        data class Ok(val stream: String) : Prepared
        data class Fail(val failure: BatchFailure) : Prepared
    }

    /**
     * 取这本书的盲文阅读流。
     *
     * 先看翻译缓存：明眼文字的书只要在阅读器里整本翻过一遍，`.ok` 标记就在，
     * 直接拿那份 Unicode 盲文最省事、和用户当时读到的一模一样。
     * 没有缓存才解码原件：后缀本身是盲文的（brf/brl/bdo/bdoc）直接读点位；
     * 其余后缀看内容——`.txt` 里装的也可能是点字，能认出来就不用翻译。
     */
    private fun prepare(uri: Uri, bookName: String, bytes: ByteArray, job: BatchJob): Prepared {
        val cached = try {
            ReaderTranslationCache.read(context, uri, job.tableName)
        } catch (e: IOException) {
            Log.w(TAG, "读翻译缓存失败: ${e.message}")
            null
        }
        if (cached != null) {
            // 缓存里没有原文（只有点位和源下标），缩进与避头尾所需的原文拿不到，
            // 折行按纯方数走：这是批量与单本导出唯一的排版差异，已在文档里写明。
            return Prepared.Ok(cached.text)
        }
        val decoded = BrailleFileDecoder.decodeDocument(bytes, bookName)
        val text = when (decoded) {
            is BrailleFileDecoder.DecodedDocument.Decoded -> decoded.text
            is BrailleFileDecoder.DecodedDocument.Failure -> return Prepared.Fail(BatchFailure.DECODE)
        }
        val kind = BrailleFileDecoder.detectKind(text).let { detected ->
            if (detected == BrailleFileDecoder.ContentKind.TEXT &&
                BrailleFileDecoder.isBrailleFileName(bookName)
            ) {
                BrailleFileDecoder.ContentKind.ASCII
            } else {
                detected
            }
        }
        if (kind == BrailleFileDecoder.ContentKind.TEXT) {
            return Prepared.Fail(BatchFailure.NOT_TRANSLATED)
        }
        return Prepared.Ok(BrailleFileDecoder.toReadingStream(text))
    }

    // ------------------------------------------------------------------ IO

    private fun readAll(uri: Uri): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    } catch (e: IOException) {
        Log.w(TAG, "读文件失败: ${e.message}")
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "没有读这个文件的权限: ${e.message}")
        null
    }

    /**
     * 写进用户选的目录。文件名由调用方去重好，这里不再改名；
     * 同名时 createDocument 会由 provider 自行加序号，绝不静默覆盖。
     *
     * 注意 uri 这一步：`OpenDocumentTree` 交回的是**树** uri，
     * `createDocument` 要的是**文档** uri。直接拿树 uri 去建，
     * ExternalStorageProvider 会拒绝（真机上表现为「写不进这个目录」）。
     * 先用 `getTreeDocumentId` 拼出这个目录自己的文档 uri。
     */
    private fun write(
        tree: Uri,
        fileName: String,
        mime: String,
        bytes: ByteArray,
        bookName: String,
        overwrite: Boolean = false,
    ): Boolean = try {
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree))
        // 覆盖策略：先找同名文档再截断重写。直接 createDocument 的话 provider 会
        // 自动改名成「书.brf (1)」，用户的「覆盖」就变成了「又存一份」。
        val existing = if (overwrite) findDocument(tree, fileName) else null
        val doc = existing ?: DocumentsContract.createDocument(
            context.contentResolver, parent, mime, fileName)
        if (doc == null) {
            Log.w(TAG, "建文件失败: $fileName")
            false
        } else {
            val mode = if (existing != null) "wt" else "w"
            val stream = try {
                context.contentResolver.openOutputStream(doc, mode)
            } catch (e: IllegalArgumentException) {
                // 少数 provider 不认 "wt"：退回默认模式，至少内容是对的。
                Log.w(TAG, "不支持截断模式，退回普通写: ${e.message}")
                context.contentResolver.openOutputStream(doc)
            }
            stream?.use { it.write(bytes) } != null
        }
    } catch (e: IOException) {
        Log.w(TAG, "写盘失败（$bookName）: ${e.message}")
        false
    } catch (e: SecurityException) {
        Log.w(TAG, "没有写这个目录的权限: ${e.message}")
        false
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "目录 uri 不合法: ${e.message}")
        false
    }

    /** 在输出目录里按显示名找已有文档；找不到或列不出目录都给 null。 */
    private fun findDocument(tree: Uri, fileName: String): Uri? = try {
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

    private companion object {
        const val TAG = "BatchExportRunner"
    }
}
