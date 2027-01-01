/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 外部打开文件的暂存与长期副本。
 *
 * 微信/QQ 通过 FileProvider 分享的 content:// URI 往往只带一次性读权限，
 * 离开对方应用后 takePersistableUriPermission 也救不回来。刚打开时先复制到
 * filesDir/open-with-pending/ 暂存（此时读权限一定有效）；退出阅读器时再问
 * 是否保存：保存就把暂存文件移进 filesDir/open-with/ 并写书架，取消就删掉。
 */

package com.linxi.brailleback

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException

internal object ExternalFileStore {

    private const val PENDING_DIR = "open-with-pending"
    private const val PERMANENT_DIR = "open-with"
    private const val MAX_NAME_BYTES = 180
    private const val STALE_PENDING_MS = 24L * 60 * 60 * 1000

    /**
     * 把来源 URI 的完整内容复制到应用私有暂存目录，返回自家 FileProvider URI。
     *
     * 文件名沿用原显示名（清洗并补扩展名）；写入用临时文件再改名，失败不会留下半截书。
     */
    @Throws(IOException::class)
    fun copyToPending(context: Context, source: Uri, name: String, ext: String): Uri {
        val dir = File(context.filesDir, PENDING_DIR).apply { mkdirs() }
        cleanupStalePending(dir)
        val target = File(dir, safeFileName(name, ext))
        copyUriToFile(context, source, target)
        return providerUri(context, target)
    }

    /**
     * 用户确认保存：把暂存副本移进长期目录，返回长期 FileProvider URI。
     * 同名书重复保存会覆盖同一路径，书架不重复、阅读进度也能接上。
     */
    @Throws(IOException::class)
    fun promotePending(context: Context, pendingUri: Uri, name: String, ext: String): Uri {
        val pendingDir = File(context.filesDir, PENDING_DIR)
        val permanentDir = File(context.filesDir, PERMANENT_DIR).apply { mkdirs() }
        var source = File(pendingDir, safeFileName(name, ext))
        if (!source.isFile) {
            val fromUri = pendingUri.lastPathSegment
            if (!fromUri.isNullOrBlank()) source = File(pendingDir, safeFileName(fromUri, ext))
        }
        if (!source.isFile) throw IOException("待保存文件不存在：${source.name}")
        val target = File(permanentDir, source.name)
        if (target.exists() && !target.delete()) {
            throw IOException("清理旧副本失败：${target.name}")
        }
        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            source.delete()
        }
        return providerUri(context, target)
    }

    /** 用户取消保存或放弃打开：删掉暂存副本，书架与长期目录都不留。 */
    fun discardPending(context: Context, pendingUri: Uri) {
        val dir = File(context.filesDir, PENDING_DIR)
        val name = pendingUri.lastPathSegment ?: return
        runCatching {
            val file = File(dir, name)
            if (file.canonicalFile.parentFile == dir.canonicalFile) file.delete()
        }
    }

    private fun copyUriToFile(context: Context, source: Uri, target: File) {
        val dir = target.parentFile ?: throw IOException("没有目标目录")
        val temp = File.createTempFile("import-", ".tmp", dir)
        try {
            val input = context.contentResolver.openInputStream(source)
                ?: throw IOException("打不开来源文件：$source")
            input.use { src ->
                temp.outputStream().use { dst -> src.copyTo(dst) }
            }
            if (target.exists() && !target.delete()) {
                throw IOException("清理旧副本失败：${target.name}")
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun providerUri(context: Context, file: File): Uri = try {
        FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", file)
    } catch (e: IllegalArgumentException) {
        throw IOException("生成书架文件地址失败", e)
    }

    /** 进程被杀等异常退出留下的暂存文件，24 小时后顺手清掉。 */
    private fun cleanupStalePending(dir: File) {
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { file ->
            if (file.isFile && now - file.lastModified() > STALE_PENDING_MS) file.delete()
        }
    }

    /**
     * 清洗外部显示名：只留文件名部分、替换非法字符、补齐扩展名，并按 UTF-8 字节截断。
     * 纯字符串函数（不碰 Android），可直接单测。
     */
    internal fun safeFileName(name: String, ext: String): String {
        val cleanExt = ext.trim().trimStart('.').lowercase().filter { it.isLetterOrDigit() }
        val leaf = name.trim().substringAfterLast('/').substringAfterLast('\\')
        var sanitized = leaf.map { ch ->
            when {
                ch.code < 0x20 || ch == '\u007F' -> '_'
                ch in "\\/:*?\"<>|" -> '_'
                else -> ch
            }
        }.joinToString("").trim().trimEnd('.')
        if (sanitized.isEmpty() || sanitized == "." || sanitized == "..") sanitized = "book"
        val suffix = if (cleanExt.isNotEmpty()) ".$cleanExt" else ""
        if (suffix.isNotEmpty() && !sanitized.endsWith(suffix, ignoreCase = true)) {
            sanitized += suffix
        }
        return truncateToBytes(sanitized, suffix, MAX_NAME_BYTES)
    }

    private fun truncateToBytes(name: String, suffix: String, maxBytes: Int): String {
        if (name.toByteArray(Charsets.UTF_8).size <= maxBytes) return name
        val stem = if (suffix.isNotEmpty() && name.endsWith(suffix, ignoreCase = true)) {
            name.dropLast(suffix.length)
        } else {
            name
        }
        val budget = (maxBytes - suffix.toByteArray(Charsets.UTF_8).size).coerceAtLeast(1)
        val out = StringBuilder()
        var used = 0
        var i = 0
        while (i < stem.length) {
            val cp = stem.codePointAt(i)
            val part = String(Character.toChars(cp))
            val bytes = part.toByteArray(Charsets.UTF_8).size
            if (used + bytes > budget) break
            out.append(part)
            used += bytes
            i += Character.charCount(cp)
        }
        val kept = out.toString().trimEnd('.', ' ')
        return kept.ifEmpty { "book" } + suffix
    }
}
