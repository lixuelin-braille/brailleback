/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 触觉导出的 SAF 原子写盘：先在同目录建 .part 临时文档，写完并校验字节数后再替换正式文件；
 * 任何失败只删临时文档，不动旧件。写盘口径与批量导出的 SafDocuments.openWriteAtomic 一致。
 */

package com.linxi.brailleback.tactile

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract

internal object TactileSafWriter {

    /** BMP 最小文件头：14 字节文件头 + 40 字节信息头。 */
    const val BMP_HEADER_MIN: Int = 54

    private const val TEMP_SUFFIX = ".part"

    /**
     * 校验待落盘字节：非空且达到 BMP 文件头最小长度。纯逻辑，不碰 Framework，JVM 单测可直接跑。
     */
    internal fun isValidBmp(bytes: ByteArray): Boolean = bytes.size >= BMP_HEADER_MIN

    /**
     * 原子写入到 [targetUri] 所在目录：
     * 1. 在父目录建 `显示名.part` 临时文档；
     * 2. 写入全部字节并 flush，校验长度达标；
     * 3. 删掉 CreateDocument 建好的空正式文件，把临时文档改名落定。
     * 任一步失败只删临时文档并抛异常，旧文件保持原样。返回落定后的文档 uri。
     */
    fun writeAtomic(
        resolver: ContentResolver,
        targetUri: Uri,
        displayName: String,
        mime: String,
        bytes: ByteArray,
    ): Uri {
        val parent = parentUri(targetUri) ?: error("cannot resolve parent of $targetUri")
        val tempName = "$displayName$TEMP_SUFFIX"
        val tempDoc = DocumentsContract.createDocument(resolver, parent, mime, tempName)
            ?: error("create temp document failed: $tempName")
        try {
            resolver.openOutputStream(tempDoc, "w")?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: error("open temp stream failed: $tempName")
            if (!isValidBmp(bytes)) error("written bytes below BMP header size")
            // 校验通过再动旧件：空正式文件是 CreateDocument 建好的壳，删掉后临时文档改名顶替。
            runCatching { DocumentsContract.deleteDocument(resolver, targetUri) }
            return DocumentsContract.renameDocument(resolver, tempDoc, displayName)
                ?: error("rename returned null")
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // 任一步失败都只删临时件并把原异常抛回调用方
            runCatching { DocumentsContract.deleteDocument(resolver, tempDoc) }
            throw e
        }
    }

    /** 由目标文档 uri 推父目录文档 uri；provider 不认 / 非 documents uri 时返回 null。 */
    private fun parentUri(uri: Uri): Uri? {
        val docId = try {
            DocumentsContract.getDocumentId(uri)
        } catch (_: IllegalArgumentException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        val parentId = docId.substringBeforeLast('/', "")
        if (parentId.isEmpty() || uri.authority == null) return null
        return DocumentsContract.buildDocumentUri(uri.authority, parentId)
    }
}
