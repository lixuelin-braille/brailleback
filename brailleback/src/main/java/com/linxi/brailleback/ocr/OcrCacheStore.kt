/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * OCR 缓存的持久化与容量管理。
 *
 * 旧版本把识别结果放在 cacheDir：系统一清缓存，几百页扫描件就要整本重认一遍。
 * 现在统一放 filesDir/ocr_cache（应用数据，用户不清数据就一直在），首次访问时
 * 把旧 cacheDir 里的同名缓存迁过来；同时按总容量做 LRU 淘汰——淘汰最久没碰过的
 * 整本书/整张图，而不是拆散当前正在识别的那一本。
 */

package com.linxi.brailleback.ocr

import android.content.Context
import java.io.File
import java.security.MessageDigest

internal object OcrCacheStore {

    /** OCR 缓存总容量上限：缓存里只有文字，32MB 已能装下大量扫描件。 */
    const val MAX_BYTES = 32L * 1024 * 1024

    private const val ROOT_NAME = "ocr_cache"
    private const val PDF_DIR = "pdf-ocr"

    fun root(context: Context): File = File(context.filesDir, ROOT_NAME)

    /**
     * 稳定缓存键：SHA-256 摘要前 16 位十六进制（64 bit）。
     * 不再用 uri.hashCode()——32 位哈希碰撞概率偏高，不同文件可能落到同一缓存目录互相污染。
     */
    fun key(uri: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(uri.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    /** 旧版按 hashCode 十六进制命名的键；仅用于兼容回退与清理旧缓存。 */
    internal fun legacyKey(uri: String): String = Integer.toHexString(uri.hashCode())

    /** 某本 PDF 的逐页缓存目录；顺带把旧 cacheDir / 旧持久目录的同名缓存迁过来。 */
    fun pdfDir(context: Context, uri: String): File {
        val key = key(uri)
        val legacy = legacyKey(uri)
        val target = File(File(root(context), PDF_DIR), key)
        migrateDir(File(File(root(context), PDF_DIR), legacy), target)
        migrateDir(File(context.cacheDir, "$PDF_DIR/$legacy"), target)
        return target
    }

    fun imageFile(context: Context, uri: String): File {
        val key = key(uri)
        val legacy = legacyKey(uri)
        val target = File(root(context), "image-$key.txt")
        migrateFile(File(context.filesDir, "$ROOT_NAME/image-$legacy.txt"), target)
        migrateFile(File(context.cacheDir, "ocr/image-$legacy.txt"), target)
        return target
    }

    fun docFile(context: Context, uri: String): File {
        val key = key(uri)
        val legacy = legacyKey(uri)
        val target = File(root(context), "doc-$key.txt")
        migrateFile(File(context.filesDir, "$ROOT_NAME/doc-$legacy.txt"), target)
        migrateFile(File(context.cacheDir, "ocr/doc-$legacy.txt"), target)
        return target
    }

    /** 空白（含纯空白字符）结果不落缓存：空页下次仍会重认，避免空缓存把该页永久跳过。 */
    internal fun shouldCacheText(text: String): Boolean = text.isNotBlank()

    /** 写缓存文件，并触发容量淘汰；[preserve] 所在条目不会被淘汰。 */
    fun writeText(context: Context, file: File, text: String): Boolean {
        val written = runCatching {
            file.parentFile?.mkdirs()
            file.writeText(text)
        }.isSuccess
        if (written) enforceLimit(context, preserve = file)
        return written
    }

    /** 清掉这个 uri 的全部识别缓存（新 SHA-256 键与旧 hashCode 键都清）；返回是否真的删了东西。 */
    fun clear(context: Context, uri: String): Boolean {
        val newKey = key(uri)
        val oldKey = legacyKey(uri)
        var removed = false
        val legacy = context.cacheDir
        val persistent = context.filesDir
        listOf(
            File(persistent, "$ROOT_NAME/image-$newKey.txt"),
            File(persistent, "$ROOT_NAME/image-$oldKey.txt"),
            File(persistent, "$ROOT_NAME/doc-$newKey.txt"),
            File(persistent, "$ROOT_NAME/doc-$oldKey.txt"),
            File(legacy, "ocr/image-$newKey.txt"),
            File(legacy, "ocr/image-$oldKey.txt"),
            File(legacy, "ocr/doc-$newKey.txt"),
            File(legacy, "ocr/doc-$oldKey.txt"),
        ).forEach { file ->
            if (file.isFile && file.delete()) removed = true
        }
        listOf(
            File(File(persistent, ROOT_NAME), "$PDF_DIR/$newKey"),
            File(File(persistent, ROOT_NAME), "$PDF_DIR/$oldKey"),
            File(legacy, "$PDF_DIR/$newKey"),
            File(legacy, "$PDF_DIR/$oldKey"),
        ).forEach { dir ->
            if (dir.exists() && dir.deleteRecursively()) removed = true
        }
        return removed
    }

    /** 按总容量做 LRU 淘汰，返回腾出的字节数。 */
    fun enforceLimit(
        context: Context,
        maxBytes: Long = MAX_BYTES,
        preserve: File? = null,
    ): Long = enforceLimitOnRoot(root(context), maxBytes, preserve)

    /**
     * 纯文件逻辑，方便 JVM 单测：扫描 [root] 下的整书目录与单文件条目，
     * 按最后修改时间从旧到新淘汰，保留 [preserve] 所在条目（允许单项超上限）。
     */
    internal fun enforceLimitOnRoot(root: File, maxBytes: Long, preserve: File? = null): Long {
        if (!root.isDirectory) return 0L
        val entries = collectEntries(root)
        var total = entries.sumOf { it.size }
        if (total <= maxBytes) return 0L
        val keep = topEntry(root, preserve)
        var freed = 0L
        for (entry in entries.sortedBy { it.lastModified }) {
            if (total <= maxBytes) break
            val protected = keep != null && entry.file.absolutePath == keep.absolutePath
            if (!protected) {
                val size = entry.size
                val deleted = if (entry.file.isDirectory) {
                    entry.file.deleteRecursively()
                } else {
                    entry.file.delete()
                }
                if (deleted) {
                    total -= size
                    freed += size
                }
            }
        }
        return freed
    }

    internal fun totalBytes(root: File): Long = collectEntries(root).sumOf { it.size }

    private data class Entry(val file: File, val size: Long, val lastModified: Long)

    private fun collectEntries(root: File): List<Entry> {
        val entries = ArrayList<Entry>()
        val pdfRoot = File(root, PDF_DIR)
        root.listFiles()?.forEach { child ->
            if (child.isDirectory && child.name == PDF_DIR) {
                pdfRoot.listFiles()?.forEach { dir ->
                    if (dir.isDirectory) entries += Entry(dir, sizeOf(dir), newestOf(dir))
                    else entries += Entry(dir, dir.length(), dir.lastModified())
                }
            } else if (child.isFile) {
                entries += Entry(child, child.length(), child.lastModified())
            }
        }
        return entries
    }

    private fun sizeOf(dir: File): Long =
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun newestOf(dir: File): Long =
        dir.walkTopDown().filter { it.isFile }.maxOfOrNull { it.lastModified() } ?: dir.lastModified()

    /** 把文件/目录归一成 root 下的顶层条目：PDF 里的页文件归到那本书的目录。 */
    private fun topEntry(root: File, file: File?): File? {
        if (file == null) return null
        val rootPath = root.absolutePath.trimEnd(File.separatorChar)
        val path = file.absolutePath
        if (!path.startsWith(rootPath)) return null
        val relative = path.substring(rootPath.length).trimStart(File.separatorChar)
        val parts = relative.split(File.separatorChar).filter { it.isNotEmpty() }
        return when {
            parts.isEmpty() -> null
            parts.first() == PDF_DIR && parts.size >= 2 -> File(File(root, PDF_DIR), parts[1])
            else -> File(root, parts.first())
        }
    }

    private fun migrateFile(legacy: File, target: File) {
        if (!legacy.isFile) return
        if (!target.exists()) {
            target.parentFile?.mkdirs()
            val moved = legacy.renameTo(target)
            if (!moved) runCatching { legacy.copyTo(target, overwrite = true) }
        }
        if (target.exists()) runCatching { legacy.delete() }
    }

    private fun migrateDir(legacy: File, target: File) {
        if (!legacy.isDirectory) return
        target.mkdirs()
        legacy.listFiles()?.forEach { src ->
            if (src.isFile) {
                val dst = File(target, src.name)
                if (!dst.exists()) {
                    val moved = src.renameTo(dst)
                    if (!moved) runCatching { src.copyTo(dst, overwrite = true) }
                }
            }
        }
        runCatching { legacy.deleteRecursively() }
    }
}
