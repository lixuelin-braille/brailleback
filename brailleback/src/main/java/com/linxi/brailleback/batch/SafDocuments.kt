/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * SAF 读写的最小封装：批量导出与分卷写盘共用同一套「找同名 / 建临时文件 / 安全提交」逻辑。
 *
 * 安全提交协议（docs/254 03-01/03-04）：
 * 1. 先写 `.part` 临时文档，整份写完并回读校验后才替换旧文件；
 * 2. 覆盖旧文件时先把旧件改名备份成 `.old`，新件改名成功后再删备份；任何一步失败都
 *    保留旧件（提交失败时把备份改回原名，临时件就地删除）；
 * 3. 写失败 / 取消只删临时件，绝不删目标旧文件。
 */

package com.linxi.brailleback.batch

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

import com.linxi.brailleback.FragmentCapture
import com.linxi.brailleback.ReadbackVerify
import com.linxi.brailleback.readHeadTailFragments

import java.io.IOException
import java.io.OutputStream

/** 原子写流：提交成功后可拿正式文档 uri。 */
internal abstract class AtomicSink : OutputStream() {
    abstract val committedUri: Uri?
    /** 取消 / 失败中止：只删临时件，保留旧件。 */
    abstract fun abort()
}

internal object SafDocuments {

    private const val TAG = "SafDocuments"
    private const val BACKUP_SUFFIX = ".old"

    /** 试列目录：持久授权是否还有效（能查到子项列表即视为可访问）。 */
    fun canAccess(context: Context, tree: Uri): Boolean = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(children, arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { true }
            ?: false
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }

    /** 输出目录里已有的文件名。列不出目录时返回空集（去重退化成只按批内重名）。 */
    fun listNames(context: Context, tree: Uri): Set<String> {        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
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
            Log.w(TAG, "列目录失败: ${e.message}")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "目录 uri 不合法: ${e.message}")
        }
        return names
    }

    /** 在输出目录里按显示名找已有文档；找不到或列不出目录都给 null。 */
    fun findDocument(context: Context, tree: Uri, fileName: String): Uri? = try {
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

    /**
     * 原子写盘：先建一个 .part 临时文档写完，关闭流、回读校验后再安全提交。
     *
     * 覆盖旧文件时，旧文件在新内容完整落盘并通过校验之前一直不动；提交阶段先备份旧件
     * 再替换，任何一步失败都保留旧件。写失败 / 取消时临时文档就地删除。
     * 返回的流必须由调用方 `use {}` 关闭，提交（改名）发生在 close() 里。
     */
    fun openWriteAtomic(
        context: Context,
        tree: Uri,
        fileName: String,
        mime: String,
        overwrite: Boolean,
    ): OutputStream? = openWriteAtomicTracked(context, tree, fileName, mime, overwrite)

    /** 带提交 uri 的原子写流：拆分写盘要拿正式文档 uri 做书签键。 */
    fun openWriteAtomicTracked(
        context: Context,
        tree: Uri,
        fileName: String,
        mime: String,
        overwrite: Boolean,
    ): AtomicSink? = try {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree))
        val tempName = "$fileName.part"
        val tempDoc = DocumentsContract.createDocument(resolver, parent, mime, tempName)
        if (tempDoc == null) {
            Log.w(TAG, "建临时文件失败: $tempName")
            null
        } else {
            val stream = try {
                resolver.openOutputStream(tempDoc, "w")
            } catch (e: IOException) {
                Log.w(TAG, "开临时写流失败（$fileName）", e)
                null
            } catch (e: SecurityException) {
                Log.w(TAG, "没有写这个目录的权限", e)
                null
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "临时文档 uri 不合法", e)
                null
            }
            if (stream == null) {
                deleteQuietly(resolver, tempDoc)
                null
            } else {
                AtomicWriteStream(context, tree, tempDoc, fileName, overwrite, stream)
            }
        }
    } catch (e: IOException) {
        Log.w(TAG, "建临时文档失败（$fileName）", e)
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "没有写这个目录的权限", e)
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "目录 uri 不合法", e)
        null
    }

    /**
     * 安全提交：临时文档校验通过后替换旧文件。返回提交后的正式文档 uri；失败返回 null。
     *
     * 提交顺序（备份协议）：
     * 1. 找到同名旧件；没有旧件就直接把临时文档改名成正式名；
     * 2. 有旧件：先把旧件改名成 `.old` 备份；备份失败则放弃提交，旧件保持不动；
     * 3. 临时文档改名成正式名；失败则把备份改回原名，临时件删除；
     * 4. 成功后删除备份（删不掉就保留 `.old`，不影响新件）。
     */
    internal fun commitAtomic(
        context: Context,
        tree: Uri,
        tempDoc: Uri,
        fileName: String,
        overwrite: Boolean,
    ): Uri? {
        val resolver = context.contentResolver
        val existing = if (overwrite) findDocument(context, tree, fileName) else null
        if (existing == null) {
            return renameTemp(resolver, tree, tempDoc, fileName)
        }
        val backupName = "$fileName$BACKUP_SUFFIX"
        val backup = renameDocumentQuietly(resolver, existing, backupName)
        if (backup == null) {
            // 旧件备份失败：不动旧件，删掉临时件，提交中止。
            deleteQuietly(resolver, tempDoc)
            Log.w(TAG, "旧件备份失败，保留旧文件: $fileName")
            return null
        }
        val finalDoc = renameTemp(resolver, tree, tempDoc, fileName)
        if (finalDoc == null) {
            // 新件落不上：把备份改回原名，尽量恢复旧件。
            renameDocumentQuietly(resolver, backup, fileName)
            deleteQuietly(resolver, tempDoc)
            Log.w(TAG, "新件提交失败，已恢复旧文件: $fileName")
            return null
        }
        // 备份已完成使命：删不掉就留在目录里，不能反过来删新件。
        deleteQuietly(resolver, backup)
        return finalDoc
    }

    private fun renameTemp(
        resolver: ContentResolver,
        tree: Uri,
        tempDoc: Uri,
        fileName: String,
    ): Uri? = try {
        DocumentsContract.renameDocument(resolver, tempDoc, fileName)
            ?: error("rename returned null")
        // 改名后重新按名解析一次，拿到正式文档 uri；解析不到就用临时文档 uri 兜底。
        findDocumentResolver(resolver, tree, fileName) ?: tempDoc
    } catch (e: IOException) {
        Log.w(TAG, "提交临时文件失败（$fileName）", e)
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "提交临时文件无权限（$fileName）", e)
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "提交临时文件失败：uri 不合法（$fileName）", e)
        null
    }

    private fun findDocumentResolver(
        resolver: ContentResolver,
        tree: Uri,
        fileName: String,
    ): Uri? = try {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree))
        resolver.query(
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
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** 只用来改名备份 / 回滚：失败返回 null，不抛异常。 */
    private fun renameDocumentQuietly(
        resolver: ContentResolver,
        uri: Uri,
        newName: String,
    ): Uri? = try {
        DocumentsContract.renameDocument(resolver, uri, newName)
    } catch (e: SecurityException) {
        Log.w(TAG, "改名无权限: ${e.message}")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "改名 uri 不合法: ${e.message}")
        null
    } catch (e: IOException) {
        Log.w(TAG, "改名失败: ${e.message}")
        null
    }

    private fun deleteQuietly(resolver: ContentResolver, uri: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (e: SecurityException) {
            Log.w(TAG, "删除临时文档无权限", e)
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "删除临时文档 uri 不合法", e)
        }
    }

    /** 回读：统计目标文件字节数；打不开 / 出错返回 -1。 */
    fun countBytes(context: Context, uri: Uri): Long = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            var total = 0L
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
            }
            total
        } ?: -1L
    } catch (e: IOException) {
        Log.w(TAG, "回读统计失败: ${e.message}")
        -1L
    } catch (e: SecurityException) {
        Log.w(TAG, "回读无权限: ${e.message}")
        -1L
    }

    /** 安静删除一个文档：拆分卷回读失败时清理该卷用。 */
    fun deleteDocumentQuietly(context: Context, uri: Uri) {
        deleteQuietly(context.contentResolver, uri)
    }

    /** 回读：取目标文件首/尾片段；打不开返回 null。 */
    fun readHeadTail(context: Context, uri: Uri): Pair<ByteArray, ByteArray>? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            readHeadTailFragments(input)
        }
    } catch (e: IOException) {
        Log.w(TAG, "回读片段失败: ${e.message}")
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "回读片段无权限: ${e.message}")
        null
    }

    /**
     * 写后回读校验：字节数 + 首末片段都一致才算通过。
     * [capture] 是写盘过程中采集到的片段；返回 false 表示内容对不上。
     */
    fun verifyReadback(
        context: Context,
        uri: Uri,
        capture: FragmentCapture,
    ): Boolean {
        val actualSize = countBytes(context, uri)
        if (actualSize != capture.size) return false
        val (head, tail) = readHeadTail(context, uri) ?: return false
        return ReadbackVerify.fragmentsMatch(
            expectedSize = capture.size,
            expectedHead = capture.headBytes(),
            expectedTail = capture.tailBytes(),
            actualSize = actualSize,
            actualHead = head,
            actualTail = tail,
        )
    }

    /** 开一条直写流（非原子）：保留给不经过临时文档的旧路径；新代码优先用原子写。 */
    fun openWrite(
        context: Context,
        tree: Uri,
        fileName: String,
        mime: String,
        overwrite: Boolean,
    ): OutputStream? = try {
        val parent = DocumentsContract.buildDocumentUriUsingTree(
            tree, DocumentsContract.getTreeDocumentId(tree))
        val existing = if (overwrite) findDocument(context, tree, fileName) else null
        val doc = existing ?: DocumentsContract.createDocument(
            context.contentResolver, parent, mime, fileName)
        if (doc == null) {
            Log.w(TAG, "建文件失败: $fileName")
            null
        } else {
            val mode = if (existing != null) "wt" else "w"
            val stream = try {
                context.contentResolver.openOutputStream(doc, mode)
            } catch (e: IllegalArgumentException) {
                // 少数 provider 不认 "wt"：退回默认模式，至少内容是对的。
                Log.w(TAG, "不支持截断模式，退回普通写: ${e.message}")
                context.contentResolver.openOutputStream(doc)
            }
            if (stream == null) Log.w(TAG, "开流失败: $fileName")
            stream
        }
    } catch (e: IOException) {
        Log.w(TAG, "写盘失败（$fileName）: ${e.message}")
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "没有写这个目录的权限: ${e.message}")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "目录 uri 不合法: ${e.message}")
        null
    }

    /** 写完再提交的包装流：写过程中任何异常都会把 failed 置真，close 时只删临时文件不改正式文件。 */
    private class AtomicWriteStream(
        private val context: Context,
        private val tree: Uri,
        private val tempDoc: Uri,
        private val fileName: String,
        private val overwrite: Boolean,
        private val out: OutputStream,
    ) : AtomicSink() {
        private val capture = FragmentCapture()
        private var failed = false
        private var closed = false

        override var committedUri: Uri? = null
            private set

        override fun abort() {
            if (closed) return
            failed = true
            closed = true
            runCatching { out.close() }
            deleteQuietly(context.contentResolver, tempDoc)
        }

        override fun write(b: Int) {
            try {
                out.write(b)
                capture.write(byteArrayOf(b.toByte()), 0, 1)
            } catch (e: IOException) {
                failed = true
                throw e
            }
        }

        override fun write(b: ByteArray) {
            try {
                out.write(b)
                capture.write(b, 0, b.size)
            } catch (e: IOException) {
                failed = true
                throw e
            }
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            try {
                out.write(b, off, len)
                capture.write(b, off, len)
            } catch (e: IOException) {
                failed = true
                throw e
            }
        }

        override fun flush() {
            try {
                out.flush()
            } catch (e: IOException) {
                failed = true
                throw e
            }
        }

        override fun close() {
            if (closed) return
            closed = true
            val resolver = context.contentResolver
            if (failed) {
                runCatching { out.close() }
                deleteQuietly(resolver, tempDoc)
                return
            }
            try {
                out.flush()
                out.close()
            } catch (e: IOException) {
                failed = true
                deleteQuietly(resolver, tempDoc)
                throw e
            }
            // 回读校验不通过：删掉临时件，旧文件保持不动。
            if (!verifyReadback(context, tempDoc, capture)) {
                deleteQuietly(resolver, tempDoc)
                throw IOException("readback mismatch: $fileName")
            }
            committedUri = commitAtomic(context, tree, tempDoc, fileName, overwrite)
            if (committedUri == null) {
                throw IOException("commit failed: $fileName")
            }
        }
    }
}
