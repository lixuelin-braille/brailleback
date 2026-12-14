/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 单本书的分卷写盘：逐页收进来，装满一卷就写一卷，写的时候按设置的三策略处理同名。
 *
 * 为什么要「一页一页」：一本书 400KB 的源，旧实现要同时攒「全部原始行 + 全部折行结果 +
 * 整份输出字符串」，峰值是文件的好几倍；上百本批量时峰值靠 GC 兜不住。这里只在内存里
 * 压住「当前这一卷的页」（默认 500 页 ≈ 几百 KB），写完立刻放掉。
 *
 * 命名：整本不超过上限时就是原来那个名字（`书名.brf`）；一旦确有第二卷，首卷改按
 * 「书名 + 序号」写成 `书名-01.brf`，之后 `-02`、`-03`……——因为用户设了「书名 + 序号」，
 * 一卷书带 `-01` 反而是对的，而单卷书多出一个 `-01` 会被当成「拆坏了」。
 *
 * 卷与卷之间：卷内页用「换页符 FF + CRLF」拼（和单本整本导出逐字节一致，见
 * `BraillePagedWriterTest`）；非末卷末尾补一个 FF，让卷尾也是一个干净的换页点——
 * 与拆分页「切点在 FF 之后」同一口径，拼回去不会多出一个空行。
 */

package com.linxi.brailleback.batch

import com.linxi.brailleback.export.DuplicatePolicy
import com.linxi.brailleback.export.ExportNaming
import com.linxi.brailleback.export.ExportSettingsModel

import java.io.IOException
import java.io.OutputStream
import java.nio.charset.Charset

/**
 * 把逐页内容写成一份或多份文件。
 *
 * [open] 负责按文件名开出一条写流（真实实现走 SAF，测试里可以换成内存流）。
 * [taken] 是「已经占用的文件名」集合，本类写完一卷会把自己加进去，
 * 这样批内两本书撞名也会按策略处理，而不是交给 provider 偷偷改名。
 */
internal class BatchVolumeWriter(
    private val open: (fileName: String) -> OutputStream?,
    private val baseName: String,
    private val pageLimit: Int,
    private val nameRule: String,
    private val policy: DuplicatePolicy,
    private val taken: MutableSet<String>,
    private val charset: Charset = Charsets.US_ASCII,
) {

    /** 这本最终写出的文件名，按写出的顺序。 */
    val outputs: List<String> get() = written

    /** 撞上「跳过」策略：这本整本不写。 */
    var skipped: Boolean = false
        private set

    /** 有卷写不进去（provider 拒绝等）。 */
    var failed: Boolean = false
        private set

    private val written = ArrayList<String>()
    private val pages = ArrayList<String>()
    private var volumeIndex = 0

    private val stem = BatchNames.stemOf(baseName)
    private val extension = BatchNames.extOf(baseName)

    /** 收一页。超过上限就先落掉满的那一卷。 */
    fun accept(page: String) {
        if (failed || skipped) return
        pages.add(page)
        if (pageLimit > 0 && pages.size > pageLimit) {
            // 多出来的这一页说明「确有下一卷」：满卷按分卷名落盘，空出缓冲等下一页。
            val overflow = pages.removeAt(pages.lastIndex)
            flush(split = true, lastVolume = false)
            if (!failed && !skipped) pages.add(overflow)
        }
    }

    /** 收尾：把剩下的页写出去。返回是否整本写成功（跳过也算没写成功，用 [skipped] 区分）。 */
    fun finish(): Boolean {
        if (failed || skipped) return false
        if (pages.isNotEmpty()) flush(split = volumeIndex > 0, lastVolume = true)
        return !failed && !skipped && written.isNotEmpty()
    }

    private fun flush(split: Boolean, lastVolume: Boolean) {
        val index = volumeIndex + 1
        val desired = if (split) {
            ExportSettingsModel.splitFileName(stem, index, extension, nameRule)
        } else {
            baseName
        }
        val planned = ExportNaming.plan(listOf(desired), taken, policy).first()
        if (planned.skip) {
            skipped = true
            return
        }
        val name = planned.fileName
        val overwrite = policy == DuplicatePolicy.OVERWRITE
        val stream = open(name)
        if (stream == null) {
            failed = true
            return
        }
        val ok = try {
            stream.use { out ->
                pages.forEachIndexed { i, page ->
                    // 卷内页：第 2 页起前面补「FF + CRLF」，与整本导出的字节一致。
                    if (i > 0) out.write(FORM_FEED_CRLF.toByteArray(charset))
                    out.write(page.toByteArray(charset))
                }
                // 非末卷补一个 FF：卷尾停在干净的换页点，拼回去不多空行。
                if (!lastVolume) out.write(FORM_FEED.toByteArray(charset))
            }
            true
        } catch (e: IOException) {
            android.util.Log.w("BatchVolumeWriter", "写卷失败（$name）: ${e.message}")
            false
        }
        if (!ok) {
            failed = true
            return
        }
        volumeIndex = index
        written += name
        taken += name
        pages.clear()
        // 覆盖策略下同一个名字可能被下一卷再撞上，这里不影响：overwrite 的分卷名本身带序号。
        if (overwrite) Unit
    }

    private companion object {
        const val FORM_FEED = "\u000C"
        const val FORM_FEED_CRLF = "\u000C\r\n"
    }
}
