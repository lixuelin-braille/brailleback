/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量导出的单本处理：读文件 → 取阅读流 → 逐页编码 → 写进用户选的目录（必要时分卷）。
 *
 * 和阅读器里那条导出路径的区别只在「入口」：那边流已经在内存里（读者正看着），
 * 这边每本都要现场解码。因此这里有四条铁律：
 * 1. 一次只装一本——本方法的局部变量在下一本开始前就没人引用了，堆里不会攒书；
 * 2. BRF 走逐页写盘（[BraillePagedWriter] + [BatchVolumeWriter]），不再攒整份输出字符串，
 *    单本峰值从「源 + 全部折行 + 整份输出」降到「源 + 一卷页」；
 * 3. 没有翻译缓存就明确判「未翻译」，绝不在后台现跑一遍整本翻译：批量翻译
 *    几十本会把手机烤热、耗电，而且用户等不到结果也没法中途用机；
 * 4. 单本出任何意外都只让这一本记失败（[exportOne] 的宽 catch），不许炸整批。
 *
 * 不跑转译体检：体检要把全书按版面重走一遍，批量里等于 CPU 翻倍。
 * 需要体检就在阅读器里单本导（那边会逐条念清单）。
 */

package com.linxi.brailleback.batch

import android.content.Context
import android.net.Uri
import android.util.Log

import com.linxi.brailleback.BrailleBackTranslation
import com.linxi.brailleback.BrailleExportFormat
import com.linxi.brailleback.BrailleExportResult
import com.linxi.brailleback.BrailleExporter
import com.linxi.brailleback.BrailleFileDecoder
import com.linxi.brailleback.BraillePagedWriter
import com.linxi.brailleback.BrailleWrapMode
import com.linxi.brailleback.FragmentCapture
import com.linxi.brailleback.PageGeometry
import com.linxi.brailleback.R
import com.linxi.brailleback.ReaderTranslationCache
import com.linxi.brailleback.export.DuplicatePolicy
import com.linxi.brailleback.export.PlannedName

import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/** 单本失败的原因；每一条都要能对用户说清「下一步做什么」。 */
internal enum class BatchFailure {
    OPEN,
    EMPTY,
    DECODE,
    NOT_TRANSLATED,
    NO_TRANSLATOR,
    WRITE,

    /** 批量翻译中途某一段翻不出来：这本停下，不导出半本书。 */
    TRANSLATE,
}

/**
 * 单本结果：成功时 [outputs] 是写出的文件名（分卷会有多个），[warnings] 带着三类计数；
 * 失败时 [failure] 说明原因；撞上「跳过」策略时 [skipped] 为真（不算失败，也不算成功）。
 */
internal data class BatchItemResult(
    val bookName: String,
    val outputs: List<String> = emptyList(),
    val failure: BatchFailure? = null,
    val skipped: Boolean = false,
    val warnings: BrailleExportResult? = null,
) {
    val ok: Boolean get() = failure == null && !skipped
}

/**
 * 整批共用的参数：进线程前就定死，逐本之间不再变。
 *
 * [pageHeader] 为 null 有两种可能——用户关了页码，或翻译服务没就绪；
 * 两者对用户的说法不同，所以 [pageNumbersWanted] 单独带着这个事实。
 * [volumePages] 是「单本超过多少页就分卷」，0 表示不分卷。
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
    /** 明文整本翻译成盲文阅读流；null 表示这一批不做翻译（只导出已翻译的书）。 */
    val translate: ((String) -> String?)? = null,
    val volumePages: Int = 0,
    val nameRule: String = "book_index",
    val policy: DuplicatePolicy = DuplicatePolicy.RENAME,
)

internal class BatchExportRunner(private val context: Context) {

    /** 输出目录里已有的文件名；用于开头一次去重，避免批内覆盖用户旧文件。 */
    fun existingNames(tree: Uri): Set<String> = SafDocuments.listNames(context, tree)

    /**
     * 导出一本。
     *
     * [planned] 是批前按同名策略算好的一条清单（[PlannedName.skip] 为真就直接记跳过）；
     * [taken] 在整批之间共享，分卷时把新卷名追加进去，保证批内也不撞。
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
        planned: PlannedName,
        job: BatchJob,
        taken: MutableSet<String>,
    ): BatchItemResult = try {
        if (planned.skip) {
            BatchItemResult(bookName, skipped = true)
        } else {
            exportOrFail(tree, uri, bookName, planned.fileName, job, taken)
        }
    } catch (e: Exception) {
        Log.w(TAG, "单本导出异常（$bookName）: ${e.message}", e)
        BatchItemResult(bookName, failure = BatchFailure.DECODE)
    }

    private fun exportOrFail(
        tree: Uri,
        uri: Uri,
        bookName: String,
        fileName: String,
        job: BatchJob,
        taken: MutableSet<String>,
    ): BatchItemResult {
        // 原文件另存：不解码、不折行，逐字节流式复制——这是唯一能拿到「原版」的路径，
        // 也是唯一连字节数组都不用攒的路径（书再大也只占一个 64KB 缓冲区）。
        if (job.format == BrailleExportFormat.ORIGINAL) {
            return copyOriginal(tree, uri, bookName, fileName, job)
        }
        val prepared = readAndDecode(uri, bookName, job)
        return when (prepared) {
            is Prepared.Fail -> BatchItemResult(bookName, failure = prepared.failure)
            is Prepared.Ok -> encodeAndWrite(tree, bookName, fileName, prepared, job, taken)
        }
    }

    private fun encodeAndWrite(
        tree: Uri,
        bookName: String,
        fileName: String,
        prepared: Prepared.Ok,
        job: BatchJob,
        taken: MutableSet<String>,
    ): BatchItemResult = when (job.format) {
        BrailleExportFormat.HANZI_TXT -> encodeHanzi(tree, bookName, fileName, prepared, job)
        BrailleExportFormat.BRF -> encodePaged(tree, bookName, fileName, prepared, job, taken)
        else -> encodeText(tree, bookName, fileName, prepared, job)
    }

    /** 汉字稿：只有这条路径要反译，判「翻译器不在」也在这里做，编码主函数就短了。 */
    private fun encodeHanzi(
        tree: Uri,
        bookName: String,
        fileName: String,
        prepared: Prepared.Ok,
        job: BatchJob,
    ): BatchItemResult {
        val translate = job.backTranslate
            ?: return BatchItemResult(bookName, failure = BatchFailure.NO_TRANSLATOR)
        val converted = try {
            BrailleBackTranslation.toHanzi(prepared.stream, translate)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "反译失败: ${e.message}")
            return BatchItemResult(bookName, failure = BatchFailure.DECODE)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "反译参数不合法: ${e.message}")
            return BatchItemResult(bookName, failure = BatchFailure.DECODE)
        }
        val header = if (converted.uncertainCount > 0) {
            context.getString(R.string.braille_reader_export_hanzi_header, converted.uncertainCount)
        } else {
            context.getString(R.string.braille_reader_export_hanzi_header_clean)
        }
        val body = "$header\n${converted.text}\n".toByteArray(StandardCharsets.UTF_8)
        val wrote = writeAll(tree, fileName, job.format.mime, body, bookName, job.overwriteExisting)
        return if (wrote) {
            BatchItemResult(bookName, outputs = listOf(fileName))
        } else {
            BatchItemResult(bookName, failure = BatchFailure.WRITE)
        }
    }

    /**
     * BRF：逐页交给分卷写盘器。
     *
     * 这条路径不再生成整份字符串——`BraillePagedWriter` 满一页就把这一页交出去，
     * 内存里只剩「当前这一卷的页」。超过设置的上限就自动多卷，命名沿用「书名 + 序号」。
     */
    private fun encodePaged(
        tree: Uri,
        bookName: String,
        fileName: String,
        prepared: Prepared.Ok,
        job: BatchJob,
        taken: MutableSet<String>,
    ): BatchItemResult {
        val writer = BatchVolumeWriter(
            open = { name -> openWrite(tree, name, job.format.mime, job.overwriteExisting) },
            baseName = fileName,
            pageLimit = job.volumePages,
            nameRule = job.nameRule,
            policy = job.policy,
            taken = taken,
        )
        val pager = BraillePagedWriter(
            geometry = job.geometry,
            wrapMode = job.wrapMode,
            rules = null,
            pageHeader = job.pageHeader,
            listCells = emptySet(),
        ) { _, text -> writer.accept(text) }
        try {
            pager.feed(prepared.stream)
            pager.finish()
            trace("encode|$bookName")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "编码参数不合法: ${e.message}")
            return BatchItemResult(bookName, failure = BatchFailure.DECODE)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "编码失败: ${e.message}")
            return BatchItemResult(bookName, failure = BatchFailure.DECODE)
        }
        val ok = writer.finish()
        if (writer.skipped) return BatchItemResult(bookName, skipped = true)
        if (!ok || writer.failed) return BatchItemResult(bookName, failure = BatchFailure.WRITE)
        return BatchItemResult(
            bookName,
            outputs = writer.outputs,
            warnings = BrailleExportResult(
                content = "",
                unmappableCells = pager.unmappable,
                droppedChars = pager.dropped,
                eightDotCells = pager.eightDot,
            ),
        )
    }

    /** BRL / 盲文 txt：这两种格式不分页，仍走整份导出（BRL 是点序、txt 是纯文本）。 */
    private fun encodeText(
        tree: Uri,
        bookName: String,
        fileName: String,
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
            return BatchItemResult(bookName, failure = BatchFailure.DECODE)
        } catch (e: IllegalStateException) {
            Log.w(TAG, "编码失败: ${e.message}")
            return BatchItemResult(bookName, failure = BatchFailure.DECODE)
        }
        val bytes = result.content.toByteArray(StandardCharsets.UTF_8)
        val wrote = writeAll(tree, fileName, job.format.mime, bytes, bookName,
            job.overwriteExisting)
        return if (wrote) {
            BatchItemResult(bookName, outputs = listOf(fileName), warnings = result)
        } else {
            BatchItemResult(bookName, failure = BatchFailure.WRITE)
        }
    }

    // ------------------------------------------------------------------ 取流

    private sealed interface Prepared {
        data class Ok(val stream: String) : Prepared
        data class Fail(val failure: BatchFailure) : Prepared
    }

    /**
     * 读文件并取这本书的盲文阅读流。
     *
     * 先看翻译缓存：明眼文字的书只要在阅读器里整本翻过一遍，`.ok` 标记就在，
     * 直接拿那份 Unicode 盲文最省事、和用户当时读到的一模一样。
     * 没有缓存才解码原件：后缀本身是盲文的（brf/brl/bdo/bdoc）直接读点位；
     * 其余后缀看内容——`.txt` 里装的也可能是点字，能认出来就不用翻译。
     *
     * 注意原字节只在这一个函数里活着：解出阅读流就交给调用方，字节数组随即可以回收，
     * 上百本批量时这就是「不跨本攒书」的关键。
     */
    private fun readAndDecode(uri: Uri, bookName: String, job: BatchJob): Prepared {
        val bytes = readAll(uri) ?: return Prepared.Fail(BatchFailure.OPEN)
        trace("io|$bookName")
        if (bytes.isEmpty()) return Prepared.Fail(BatchFailure.EMPTY)
        return cachedStream(uri, job) ?: decodeStream(bytes, bookName, job)
    }

    /** 已翻译过的书直接拿缓存点位：省一遍整本翻译，也和用户当时读到的一模一样。 */
    private fun cachedStream(uri: Uri, job: BatchJob): Prepared.Ok? {
        val cached = try {
            ReaderTranslationCache.readAnyWidth(context, uri, job.tableName)
        } catch (e: IOException) {
            Log.w(TAG, "读翻译缓存失败: ${e.message}")
            null
        } ?: return null
        // 缓存里没有原文（只有点位和源下标），缩进与避头尾所需的原文拿不到，
        // 折行按纯方数走：这是批量与单本导出唯一的排版差异，已在文档里写明。
        return Prepared.Ok(cached.text)
    }

    /**
     * 解码原件并判类型：后缀本身是盲文的（brf/brl/bdo/bdoc）直接读点位；
     * 其余后缀看内容——`.txt` 里装的也可能是点字，能认出来就不用翻译。
     */
    private fun decodeStream(bytes: ByteArray, bookName: String, job: BatchJob): Prepared {
        val decoded = BrailleFileDecoder.decodeDocument(bytes, bookName)
        trace("decode|$bookName")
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
        if (kind != BrailleFileDecoder.ContentKind.TEXT) {
            return Prepared.Ok(BrailleFileDecoder.toReadingStream(text))
        }
        // 明文：这一批开了批量翻译就现翻一遍（大书在后台线程里翻，用户能中途停），
        // 没开就照旧判「未翻译」，绝不让用户对着「成功」却拿到一本问号书。
        val translate = job.translate ?: return Prepared.Fail(BatchFailure.NOT_TRANSLATED)
        val translated = translate(text) ?: return Prepared.Fail(BatchFailure.TRANSLATE)
        trace("translate|$bookName")
        return Prepared.Ok(translated)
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
     * 原文件另存：把输入流分块搬到输出流，不整本进内存。
     *
     * 一本书几 MB 也只占一个 64KB 缓冲区——这是批量里最省内存的一条路，
     * 也是百本压测里「原文件另存」能跑满 100 本的原因。
     */
    private fun copyOriginal(
        tree: Uri,
        uri: Uri,
        bookName: String,
        fileName: String,
        job: BatchJob,
    ): BatchItemResult {
        val input = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: IOException) {
            Log.w(TAG, "读文件失败: ${e.message}")
            null
        } catch (e: SecurityException) {
            Log.w(TAG, "没有读这个文件的权限: ${e.message}")
            null
        } ?: return BatchItemResult(bookName, failure = BatchFailure.OPEN)

        val out = openWrite(tree, fileName, job.format.mime, job.overwriteExisting)
            ?: run {
                input.close()
                return BatchItemResult(bookName, failure = BatchFailure.WRITE)
            }
        val capture = FragmentCapture()
        var total = 0L
        val copied = try {
            input.use { from ->
                out.use { to ->
                    val buffer = ByteArray(COPY_BUFFER)
                    while (true) {
                        val read = from.read(buffer)
                        if (read <= 0) break
                        to.write(buffer, 0, read)
                        capture.write(buffer, 0, read)
                        total += read
                    }
                    total
                }
            }
        } catch (e: IOException) {
            Log.w(TAG, "写盘失败（$bookName）: ${e.message}")
            -1L
        }
        val target = SafDocuments.findDocument(context, tree, fileName)
        val verified = target != null &&
            copied > 0L &&
            SafDocuments.verifyReadback(context, target, capture)
        return when {
            copied == 0L -> BatchItemResult(bookName, failure = BatchFailure.EMPTY)
            copied < 0L || !verified -> BatchItemResult(bookName, failure = BatchFailure.WRITE)
            else -> BatchItemResult(bookName, outputs = listOf(fileName))
        }
    }

    /** 开一条原子写流：先写 .part 临时文档，成功后改名替换，失败时旧文件保持不动。 */
    private fun openWrite(tree: Uri, fileName: String, mime: String, overwrite: Boolean): OutputStream? =
        SafDocuments.openWriteAtomic(context, tree, fileName, mime, overwrite)

    /** 整份写一次（只有不分页的格式与汉字稿走这里）。 */
    private fun writeAll(
        tree: Uri,
        fileName: String,
        mime: String,
        bytes: ByteArray,
        bookName: String,
        overwrite: Boolean,
    ): Boolean {
        val stream = openWrite(tree, fileName, mime, overwrite) ?: return false
        return try {
            stream.use { it.write(bytes) }
            true
        } catch (e: IOException) {
            Log.w(TAG, "写盘失败（$bookName）: ${e.message}")
            false
        }
    }

    /**
     * 分段计时日志：只在显式打开这个 log tag 时才写。
     *
     * 打开方式（不用改代码）：`adb shell setprop log.tag.BatchPhase DEBUG`，
     * 线上默认关闭，不会刷日志；docs/241 第 7 节的数据就是这么采的。
     */
    private fun trace(mark: String) {
        if (Log.isLoggable(TIME_TAG, Log.DEBUG)) Log.d(TIME_TAG, mark)
    }

    private companion object {
        const val TAG = "BatchExportRunner"
        const val TIME_TAG = "BatchPhase"
        const val COPY_BUFFER = 64 * 1024
    }
}
