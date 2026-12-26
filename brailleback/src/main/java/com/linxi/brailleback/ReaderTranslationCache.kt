/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 翻译结果落盘：同一本书第二次打开直接读上次的点位，不再重翻。
 *
 * 一本书一对文件，按「书 + 盲文表」分目录：
 * - `<key>.brl`  Unicode 盲文阅读流，UTF-8，只追加
 * - `<key>.pos`  逐格源字符下标，小端 int32，与 .brl 一一对应
 * - `<key>.ok`   整本翻完后写下的完成标记；没有它就不算命中
 *
 * 完成标记单独一个文件，而不是在 .brl 末尾塞个尾巴：翻译是「边翻边存」，
 * 中途被杀进程、点停止、翻译失败都会留下半本书，那些半截结果不能当缓存用。
 *
 * 写入方只有翻译线程一个（见 translateParagraphs 的 onPersist），顺序天然是对的；
 * 读取方是主线程，只在打开书时读一次。
 */

package com.linxi.brailleback

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

internal object ReaderTranslationCache {

    private const val TAG = "BrailleReaderCache"
    private const val DIR = "reader_cache"

    /** 清全宽度缓存 / 批量查找时扫过的最大方数（与阅读器采用上限一致）。 */
    private const val MAX_LAYOUT_WIDTH = DisplayCellPolicy.MAX_READING_CELLS

    /** 读回来的一份完整翻译。 */
    internal class Stored(val text: String, val cells: IntArray)

    /** 扫描件已翻译前缀：只覆盖原文前 [sourceLength] 个字符，后面还可以续翻。 */
    internal class ScannedPrefix(val stored: Stored, val sourceLength: Int)

    internal fun isComplete(
        context: Context,
        uri: Uri,
        table: String,
        layoutWidth: Int = 0,
    ): Boolean = okFile(context, uri, table, layoutWidth).isFile

    /**
     * 读完整缓存。没有完成标记、文件缺失或读失败都返回 null，调用方照常翻译。
     *
     * [layoutWidth] 是排版宽度：结构化文档的标题居中按它补左空方，不同宽度译文不同，
     * 必须按宽度分键；纯文本 / 扫描件传 0（与宽度无关）。
     * 读失败不抛：缓存是可丢弃的加速层，坏了就当没有。
     */
    internal fun read(
        context: Context,
        uri: Uri,
        table: String,
        layoutWidth: Int = 0,
    ): Stored? {
        if (!isComplete(context, uri, table, layoutWidth)) return null
        val stored = readFiles(context, uri, table, layoutWidth) ?: return null
        if (stored.text.isEmpty()) return null
        return stored
    }

    /**
     * 批量导出不知道阅读器当时排版宽度：按任意宽度找一份完整缓存（优先 0）。
     * 单本阅读仍应走 [read] 精确匹配宽度，避免拿到旧宽度的标题居中结果。
     */
    internal fun readAnyWidth(context: Context, uri: Uri, table: String): Stored? {
        val fingerprint = fingerprintFor(context, uri)
        for (width in 0..MAX_LAYOUT_WIDTH) {
            val key = TranslationCacheKey.build(uri.toString(), table, fingerprint, width)
            if (fileForKey(context, key, ".ok").isFile) {
                val stored = readFilesByKey(context, key)
                if (stored != null && stored.text.isNotEmpty()) return stored
            }
        }
        return null
    }

    /** 读扫描件已翻译前缀；标记与当前原文前缀不匹配（或没有标记）返回 null。 */
    internal fun readScannedPrefix(
        context: Context,
        uri: Uri,
        table: String,
        sourceText: String,
        layoutWidth: Int = 0,
    ): ScannedPrefix? {
        val marker = runCatching { okFile(context, uri, table, layoutWidth).readText() }.getOrNull()
        val length = ScannedTranslationMarker.matchingPrefixLength(marker, sourceText) ?: return null
        val stored = readFiles(context, uri, table, layoutWidth) ?: return null
        if (stored.text.isEmpty()) return null
        Log.d(TAG, "scanned hit: prefix=$length/${sourceText.length} chars=${stored.text.length}")
        return ScannedPrefix(stored, length)
    }

    private fun readFiles(
        context: Context,
        uri: Uri,
        table: String,
        layoutWidth: Int,
    ): Stored? {
        return try {
            readFilesByKey(context, key(context, uri, table, layoutWidth))
        } catch (e: Exception) {
            Log.w(TAG, "read failed, treating as miss: ${e.message}")
            null
        }
    }

    private fun readFilesByKey(context: Context, key: String): Stored? {
        return try {
            val text = fileForKey(context, key, ".brl").readText(Charsets.UTF_8)
            val bytes = fileForKey(context, key, ".pos").readBytes()
            val cells = IntArray(bytes.size / 4)
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in cells.indices) cells[i] = buf.getInt()
            Log.d(TAG, "hit: chars=${text.length} cells=${cells.size}")
            Stored(text, cells)
        } catch (e: Exception) {
            Log.w(TAG, "read failed, treating as miss: ${e.message}")
            null
        }
    }

    /** 扫描件追加新批次前先撤掉标记：中途被杀/中断时整份缓存不再被误认。 */
    internal fun invalidateMarker(
        context: Context,
        uri: Uri,
        table: String,
        layoutWidth: Int = 0,
    ) {
        runCatching { okFile(context, uri, table, layoutWidth).delete() }
    }

    /** 扫描件一批落完：把当前已翻原文长度与 hash 写成可续用的前缀标记。 */
    internal fun markScannedPrefix(
        context: Context,
        uri: Uri,
        table: String,
        sourceText: String,
        layoutWidth: Int = 0,
    ) {
        val ok = okFile(context, uri, table, layoutWidth)
        try {
            ok.writeText(ScannedTranslationMarker.encode(sourceText))
            Log.d(TAG, "scanned done: ${ok.name} len=${sourceText.length}")
        } catch (e: Exception) {
            Log.w(TAG, "mark scanned failed: ${e.message}")
        }
    }

    /** 开新一轮翻译：清掉旧结果和完成标记，新建空文件。 */
    internal fun begin(
        context: Context,
        uri: Uri,
        table: String,
        layoutWidth: Int = 0,
    ) {
        try {
            val dir = dir(context)
            if (!dir.isDirectory && !dir.mkdirs()) return
            val ok = okFile(context, uri, table, layoutWidth)
            val brl = brlFile(context, uri, table, layoutWidth)
            val pos = posFile(context, uri, table, layoutWidth)
            ok.delete()
            brl.delete()
            pos.delete()
            brl.createNewFile()
            pos.createNewFile()
        } catch (e: Exception) {
            Log.w(TAG, "begin failed: ${e.message}")
        }
    }

    /** 追加一块成果。翻译线程独占调用，append 顺序与上屏顺序一致。 */
    internal fun append(
        context: Context,
        uri: Uri,
        table: String,
        deltaText: String,
        deltaCells: IntArray,
        layoutWidth: Int = 0,
    ) {
        if (deltaText.isEmpty() && deltaCells.isEmpty()) return
        try {
            if (deltaText.isNotEmpty()) {
                FileOutputStream(brlFile(context, uri, table, layoutWidth), true)
                    .use { it.write(deltaText.toByteArray(Charsets.UTF_8)) }
            }
            if (deltaCells.isNotEmpty()) {
                val buf = ByteBuffer.allocate(deltaCells.size * 4)
                    .order(ByteOrder.LITTLE_ENDIAN)
                for (cell in deltaCells) buf.putInt(cell)
                FileOutputStream(posFile(context, uri, table, layoutWidth), true)
                    .use { it.write(buf.array()) }
            }
        } catch (e: Exception) {
            // 存不住就存不住：这一轮照常读，下次再翻一遍。
            Log.w(TAG, "append failed: ${e.message}")
        }
    }

    /** 整本翻完：写下完成标记，下次打开才认这份缓存。 */
    internal fun complete(
        context: Context,
        uri: Uri,
        table: String,
        layoutWidth: Int = 0,
    ) {
        val ok = okFile(context, uri, table, layoutWidth)
        try {
            ok.writeText("1")
            Log.d(TAG, "done: ${ok.name}")
        } catch (e: Exception) {
            Log.w(TAG, "complete failed: ${e.message}")
        }
    }

    /**
     * 清除本书这一轮的缓存（重新翻译、清除缓存都走这里）。
     * 排版宽度是缓存键的一部分，清缓存必须把所有宽度的变体一起清掉。
     */
    internal fun clear(context: Context, uri: Uri, table: String) {
        val fingerprint = fingerprintFor(context, uri)
        for (width in 0..MAX_LAYOUT_WIDTH) {
            val key = TranslationCacheKey.build(uri.toString(), table, fingerprint, width)
            fileForKey(context, key, ".ok").delete()
            fileForKey(context, key, ".brl").delete()
            fileForKey(context, key, ".pos").delete()
        }
        Log.d(TAG, "cleared")
    }

    private fun dir(context: Context): File = File(context.filesDir, DIR)

    private fun fileForKey(context: Context, key: String, suffix: String): File =
        File(dir(context), key + suffix)

    private fun brlFile(context: Context, uri: Uri, table: String, layoutWidth: Int) =
        fileForKey(context, key(context, uri, table, layoutWidth), ".brl")

    private fun posFile(context: Context, uri: Uri, table: String, layoutWidth: Int) =
        fileForKey(context, key(context, uri, table, layoutWidth), ".pos")

    private fun okFile(context: Context, uri: Uri, table: String, layoutWidth: Int) =
        fileForKey(context, key(context, uri, table, layoutWidth), ".ok")

    /**
     * 缓存键：书 uri + 盲文表 + 抽取链路版本 + 文件指纹（大小 / 修改时间）+ 排版宽度。
     *
     * 表名必须进来：换表（通用盲文 / 双拼 / 英文）之后点位完全不同，
     * 拿旧表的结果当新表的读，出来的是错的字，而且看不出来错在哪。
     *
     * 抽取链路版本也必须进来：正文是怎么从原文件里抽出来的（比如 PDF 的段落重建）
     * 一变，同一本书的段落边界就变了，老缓存留着只会让人以为新排版没生效。
     * 改动抽取逻辑时把这个版本号往上加一位；版本号抬升本身就让旧缓存自然失效。
     *
     * 排版宽度也进来：结构化文档（docx/epub/html/md）的标题居中按宽度补左空方，
     * 40 方下生成的译文拿到 32 方点显器上读会多出一截左边距。纯文本 / 扫描件
     * 译文与宽度无关，宽度传 0，不加后缀以共用同一份缓存。
     *
     * 文件指纹也进来：同一 uri 指向的文件被覆盖（大小 / 修改时间变了）之后，
     * 不能再读到旧译文。SAF 查不到 statSize/lastModified 时退化为稳定的 unknown 口径。
     */
    private fun key(context: Context, uri: Uri, table: String, layoutWidth: Int): String {
        val fingerprint = fingerprintFor(context, uri)
        return TranslationCacheKey.build(uri.toString(), table, fingerprint, layoutWidth)
    }

    /** 查询 SAF 条目大小与修改时间；任何一步失败都退化为 unknown，不抛异常。 */
    private fun fingerprintFor(context: Context, uri: Uri): String {
        var size: Long? = null
        var mtime: Long? = null
        if (uri.scheme == "content") {
            runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                        val mtimeIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                        if (mtimeIdx >= 0 && !cursor.isNull(mtimeIdx)) mtime = cursor.getLong(mtimeIdx)
                    }
                }
            }
        }
        return TranslationCacheKey.fingerprint(size, mtime)
    }
}

/**
 * 缓存键的纯逻辑部分：不依赖 Android 类，便于 JVM 单测。
 * [fingerprint] 由 [ReaderTranslationCache] 查 SAF 得到，拿不到时是 unknown。
 */
internal object TranslationCacheKey {
    const val PIPELINE_VERSION = "extract-5"

    fun fingerprint(size: Long?, mtime: Long?): String =
        if (size == null && mtime == null) "stat=unknown" else "size=$size;mtime=$mtime"

    fun build(
        uri: String,
        table: String,
        fingerprint: String,
        layoutWidth: Int = 0,
    ): String {
        val widthTag = if (layoutWidth > 0) "|w=$layoutWidth" else ""
        val raw = "$uri|$table|$PIPELINE_VERSION|$fingerprint$widthTag"
        val digest = MessageDigest.getInstance("SHA-1").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }
}
