/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 批量进度落盘：每跑完一本写一次，下次进批量页读回来就能「继续上次」。
 *
 * 为什么不用 DataStore/SharedPreferences：进度是「一次批量会话」的临时台账，写完就该能被
 * 下一次批量覆盖，也不需要跨进程；一个 UTF-8 纯文本文件足够，而且能在纯 JVM 单测里直接验
 * （`BatchProgressStoreTest`），不依赖 Android 的 org.json 桩。
 *
 * 文件格式（一行一本，字段用制表符分隔）：
 * ```
 * braille-batch-progress v1
 * <uri>\t<name>\t<status>\t<failure>\t<output1|output2>
 * ```
 * 解析失败的整份文件按「没有进度」处理——宁可重跑一遍，也不能拿半份坏台账骗用户说已完成。
 */

package com.linxi.brailleback.batch

import java.io.File

/** 一次批量的进度台账。 */
internal class BatchProgressStore(private val file: File) {

    /** 读回上次进度；没有或读坏都返回空列表。 */
    fun load(): List<BatchBook> {
        if (!file.isFile) return emptyList()
        val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: return emptyList()
        if (lines.firstOrNull() != HEADER) return emptyList()
        return lines.drop(1).mapNotNull { line ->
            val parts = line.split('\t')
            if (parts.size < 5) return@mapNotNull null
            val status = runCatching { BatchBookStatus.valueOf(parts[2]) }.getOrNull()
                ?: return@mapNotNull null
            val failure = parts[3].takeIf { it.isNotBlank() }
                ?.let { name -> runCatching { BatchFailure.valueOf(name) }.getOrNull() }
            BatchBook(
                uri = parts[0],
                name = parts[1],
                status = status,
                failure = failure,
                outputs = parts[4].split('|').filter { it.isNotBlank() },
            )
        }
    }

    /** 覆盖写一份进度。写失败只记日志，不影响导出本身。 */
    fun save(queue: BatchQueue): Boolean {
        val text = buildString {
            append(HEADER).append('\n')
            queue.books.forEach { book ->
                append(sanitize(book.uri)).append('\t')
                append(sanitize(book.name)).append('\t')
                append(book.persistedStatus.name).append('\t')
                append(book.failure?.name.orEmpty()).append('\t')
                append(book.outputs.joinToString("|") { sanitize(it) }).append('\n')
            }
        }
        return runCatching {
            file.parentFile?.mkdirs()
            // 先写临时文件再原子改名：写到一半被杀不会留下半份台账。
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text, Charsets.UTF_8)
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        }.getOrDefault(false)
    }

    /** 清掉台账（批量全部做完并汇总过之后，下次进来是全新一批）。 */
    fun clear() {
        runCatching { if (file.exists()) file.delete() }
    }

    private fun sanitize(value: String): String =
        value.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').replace('|', '/')

    companion object {
        const val FILE_NAME = "batch-progress.txt"
        private const val HEADER = "braille-batch-progress v1"

        /** 默认位置：应用私有目录下的 `batch-progress.txt`。 */
        fun inDir(dir: File): BatchProgressStore = BatchProgressStore(File(dir, FILE_NAME))
    }
}
