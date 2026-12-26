/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 扫描件逐页识别交给阅读器的中间 txt。
 *
 * 阅读器拿到 FileProvider uri 后会把正文整份读进内存，续认批次也只是再交一份新 txt；
 * 旧实现每批都新建 `pdf-ocr-<时间戳>.txt` 却从不回收，缓存目录会随批次数一直涨。
 * 这里把口径收成「同一时间只保留当前交接的这一份」：写新文件前清掉同目录旧件，
 * 转交启动失败时把刚写的文件也删掉。保留当前件是因为阅读器重试打开/重读还要按 uri 取它。
 */

package com.linxi.brailleback.ocr

import java.io.File

internal object PdfOcrTempStore {

    const val DIR_NAME = "ocr"
    const val PREFIX = "pdf-ocr-"
    const val SUFFIX = ".txt"

    /** 交接中间 txt 所在目录（cacheDir/ocr）。 */
    fun dir(cacheDir: File): File = File(cacheDir, DIR_NAME)

    /**
     * 为本次交接准备新文件：清掉目录里旧的 `pdf-ocr-*.txt`，返回一个尚不存在的目标文件。
     * 时间戳撞名时顺延，确保不会覆盖/复用旧名。
     */
    fun prepare(dir: File, now: Long = System.currentTimeMillis()): File {
        if (!dir.isDirectory) dir.mkdirs()
        var stamp = now
        var target = File(dir, "$PREFIX$stamp$SUFFIX")
        while (target.exists()) {
            stamp++
            target = File(dir, "$PREFIX$stamp$SUFFIX")
        }
        cleanup(dir, keepName = target.name)
        return target
    }

    /**
     * 清掉旧交接件，只留 [keepName]（null 表示全清）。返回删除个数。
     * 非本前缀/后缀的文件不碰；目录不存在直接返回 0。
     */
    fun cleanup(dir: File, keepName: String?): Int {
        val files = dir.listFiles() ?: return 0
        var deleted = 0
        for (f in files) {
            if (f.isFile && isTempName(f.name) && f.name != keepName &&
                runCatching { f.delete() }.getOrDefault(false)) {
                deleted++
            }
        }
        return deleted
    }

    private fun isTempName(name: String): Boolean =
        name.startsWith(PREFIX) && name.endsWith(SUFFIX)
}
