/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * docs/254 03-01/03-04：阅读器主链路与四条旁路的安全写盘。
 *
 * 协议（与批量 [com.linxi.brailleback.batch.SafDocuments] 同一套口径）：
 * 1. 能从目标 document uri 推出父目录时，先写同目录 `.part` 临时件，整份写完、回读
 *    （字节数 + 首末片段）通过后再提交；
 * 2. 提交时先把已有同名件改名备份成 `.old`，新件改名成功后再删备份；任何一步失败都
 *    保留旧件（提交失败把备份改回原名，临时件就地删除）；
 * 3. 推不出父目录（非 documents uri / provider 拒绝）时降级直写：失败/取消只关闭流，
 *    不删目标旧件；这一档 provider 行为待真机验证。
 */

package com.linxi.brailleback

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log

import java.io.IOException
import java.io.OutputStream

internal object ReaderSafeSink {

    private const val TAG = "ReaderSafeSink"
    private const val BACKUP_SUFFIX = ".old"

    /**
     * 打开安全写盘流。返回的流必须由调用方 `use {}` 关闭；提交（改名/备份）发生在 close()。
     * 打不开临时件或降级直写流都返回 null。
     */
    fun open(
        resolver: ContentResolver,
        target: Uri,
        mime: String,
        fileName: String,
    ): SafeSink? {
        val parent = folderUriOfDocument(target)
        val tempDoc = if (parent != null) {
            try {
                DocumentsContract.createDocument(resolver, parent, mime, "$fileName.part")
            } catch (e: IOException) {
                Log.w(TAG, "建临时件失败: ${e.message}")
                null
            } catch (e: SecurityException) {
                Log.w(TAG, "建临时件无权限: ${e.message}")
                null
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "临时件 uri 不合法: ${e.message}")
                null
            }
        } else {
            null
        }
        val tempStream = if (tempDoc != null) {
            try {
                resolver.openOutputStream(tempDoc, "w")
            } catch (e: IOException) {
                Log.w(TAG, "开临时写流失败: ${e.message}")
                null
            } catch (e: SecurityException) {
                Log.w(TAG, "开临时写流无权限: ${e.message}")
                null
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "临时件 uri 不合法: ${e.message}")
                null
            }
        } else {
            null
        }
        if (tempDoc != null && tempStream != null) {
            return SafeSink(resolver, target, tempDoc, fileName, tempStream)
        }
        // 降级：父目录推不出或临时件建不出来，直写目标；不删旧件，只靠回读兜住写花。
        runCatching { tempDoc?.let { deleteQuietly(resolver, it) } }
        val direct = try {
            resolver.openOutputStream(target)
        } catch (e: IOException) {
            Log.w(TAG, "降级直写失败: ${e.message}")
            null
        } catch (e: SecurityException) {
            Log.w(TAG, "降级直写无权限: ${e.message}")
            null
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "降级直写 uri 不合法: ${e.message}")
            null
        }
        return if (direct == null) null else SafeSink(resolver, target, null, fileName, direct)
    }

    /** 安全写流：临时件模式做备份提交；降级模式直写目标、失败不动旧件。 */
    internal class SafeSink(
        private val resolver: ContentResolver,
        private val target: Uri,
        private val tempDoc: Uri?,
        private val fileName: String,
        private val out: OutputStream,
    ) : OutputStream() {
        private val capture = FragmentCapture()
        private var failed = false
        private var closed = false

        /** 提交后的最终文档 uri；close() 成功后可用。 */
        var committedUri: Uri? = null
            private set

        /** 取消 / 失败中止：只删临时件，保留旧件；幂等。 */
        fun abort() {
            if (closed) return
            failed = true
            closed = true
            runCatching { out.close() }
            tempDoc?.let { deleteQuietly(resolver, it) }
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
            val temp = tempDoc
            if (failed) {
                runCatching { out.close() }
                if (temp != null) deleteQuietly(resolver, temp)
                return
            }
            try {
                out.flush()
                out.close()
            } catch (e: IOException) {
                failed = true
                if (temp != null) deleteQuietly(resolver, temp)
                throw e
            }
            if (temp == null) {
                // 降级直写：回读对不上就报错，目标旧件保持不动。
                if (!verifyReadback(target)) throw IOException("degrade readback mismatch: $fileName")
                committedUri = target
                return
            }
            // 临时件先回读校验，过了才动旧件。
            if (!verifyReadback(temp)) {
                deleteQuietly(resolver, temp)
                throw IOException("readback mismatch: $fileName")
            }
            committedUri = commit(resolver, target, temp, fileName)
            if (committedUri == null) throw IOException("commit failed: $fileName")
        }

        private fun verifyReadback(uri: Uri): Boolean {
            val actualSize = countBytes(resolver, uri)
            if (actualSize != capture.size) return false
            val fragments = readHeadTail(resolver, uri) ?: return false
            return ReadbackVerify.fragmentsMatch(
                expectedSize = capture.size,
                expectedHead = capture.headBytes(),
                expectedTail = capture.tailBytes(),
                actualSize = actualSize,
                actualHead = fragments.first,
                actualTail = fragments.second,
            )
        }
    }

    /** 备份协议提交：旧件先改名备份，新件再顶替；失败回滚并保留旧件。 */
    private fun commit(
        resolver: ContentResolver,
        target: Uri,
        temp: Uri,
        fileName: String,
    ): Uri? {
        val backupName = "$fileName$BACKUP_SUFFIX"
        val existing = if (isDocumentUri(target)) target else null
        val backup = if (existing != null) renameQuietly(resolver, existing, backupName) else null
        if (existing != null && backup == null) {
            // 旧件备份失败：不动旧件，删临时件，提交中止。
            deleteQuietly(resolver, temp)
            Log.w(TAG, "旧件备份失败，保留旧文件: $fileName")
            return null
        }
        val finalDoc = renameTemp(resolver, temp, fileName)
        if (finalDoc == null) {
            if (backup != null) renameQuietly(resolver, backup, fileName)
            deleteQuietly(resolver, temp)
            Log.w(TAG, "新件提交失败，已恢复旧文件: $fileName")
            return null
        }
        if (backup != null) deleteQuietly(resolver, backup)
        return finalDoc
    }

    private fun renameTemp(resolver: ContentResolver, temp: Uri, fileName: String): Uri? = try {
        DocumentsContract.renameDocument(resolver, temp, fileName) ?: error("rename null")
        resolveByName(resolver, temp, fileName) ?: temp
    } catch (e: IOException) {
        Log.w(TAG, "提交临时件失败: ${e.message}")
        null
    } catch (e: SecurityException) {
        Log.w(TAG, "提交临时件无权限: ${e.message}")
        null
    } catch (e: IllegalArgumentException) {
        Log.w(TAG, "提交临时件 uri 不合法: ${e.message}")
        null
    }

    private fun resolveByName(resolver: ContentResolver, temp: Uri, fileName: String): Uri? = try {
        val parent = folderUriOfDocument(temp) ?: return null
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(
            parent, DocumentsContract.getTreeDocumentId(parent))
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
                DocumentsContract.buildDocumentUriUsingTree(parent, cursor.getString(0))
            } else {
                null
            }
        }
    } catch (_: SecurityException) {
            null
    } catch (_: IllegalArgumentException) {
            null
    }

    private fun renameQuietly(resolver: ContentResolver, uri: Uri, newName: String): Uri? = try {
        DocumentsContract.renameDocument(resolver, uri, newName)
    } catch (_: SecurityException) {
            null
    } catch (_: IllegalArgumentException) {
            null
    } catch (_: IOException) {
            null
    }

    private fun isDocumentUri(uri: Uri): Boolean = try {
        DocumentsContract.getDocumentId(uri); true
    } catch (_: IllegalArgumentException) {
            false
    }

    private fun deleteQuietly(resolver: ContentResolver, uri: Uri) {
        try {
            DocumentsContract.deleteDocument(resolver, uri)
        } catch (e: SecurityException) {
            Log.w(TAG, "删除临时件无权限: ${e.message}")
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "删除临时件 uri 不合法: ${e.message}")
        }
    }

    private fun countBytes(resolver: ContentResolver, uri: Uri): Long = try {
        resolver.openInputStream(uri)?.use { input ->
            var total = 0L
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                total += read
            }
            total
        } ?: -1L
    } catch (_: IOException) {
            -1L
    } catch (_: SecurityException) {
            -1L
    }

    private fun readHeadTail(resolver: ContentResolver, uri: Uri): Pair<ByteArray, ByteArray>? = try {
        resolver.openInputStream(uri)?.use { readHeadTailFragments(it) }
    } catch (_: IOException) {
            null
    } catch (_: SecurityException) {
            null
    }
}
