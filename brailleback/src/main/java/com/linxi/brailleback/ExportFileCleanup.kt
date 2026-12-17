/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 导出取消 / 失败后的半成品清理：SAF 文档优先走 DocumentsContract.deleteDocument，
 * 不支持时退回 ContentResolver.delete；两步都吞掉异常，清理失败不能盖住取消播报。
 */

package com.linxi.brailleback

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract

internal object ExportFileCleanup {

    /** 清理刚写到一半的 SAF 文档：主路删除成功就不再走回退路。 */
    fun deletePartial(resolver: ContentResolver, uri: Uri): Boolean =
        deleteFirstSuccessful(
            primary = { DocumentsContract.deleteDocument(resolver, uri) },
            fallback = { resolver.delete(uri, null, null) > 0 },
        )

    /**
     * 依次尝试两条删除路径：主路成功（返回 true）直接结束；主路抛异常或返回 false
     * 时再试回退路；任一步异常按失败处理，最终返回是否至少有一条路径删除成功。
     */
    fun deleteFirstSuccessful(primary: () -> Boolean, fallback: () -> Boolean): Boolean {
        val first = runCatching(primary).getOrDefault(false)
        if (first) return true
        return runCatching(fallback).getOrDefault(false)
    }
}
