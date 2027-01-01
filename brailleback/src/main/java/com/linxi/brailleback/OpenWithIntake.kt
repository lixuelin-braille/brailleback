/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 外部打开：文件管理器 / 微信 / QQ 里「用其他应用打开」或「分享到」送进来的文件。
 *
 * 只有两条动作被接受：ACTION_VIEW + data，ACTION_SEND + EXTRA_STREAM（单个）。
 * 微信/QQ 的 FileProvider 常只给临时读权限，离开后原 URI 就失效；所以刚收到文件时
 * 先复制进应用私有暂存目录（[ExternalFileStore]），用自家 URI 交给阅读器，**不立刻进书架**。
 * 用户退出阅读器时再问是否保存：保存才移进长期目录并写书架，取消就删掉暂存副本。
 *
 * 安全边界：
 * - 只接受 content:// 与 file://，别的一律忽略；
 * - 只拿读权限，从不申请写；
 * - 只通过 ContentResolver 读流复制到应用私有目录，不把来源 URI 当文件路径。
 */

package com.linxi.brailleback

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import com.googlecode.eyesfree.utils.LogUtils
import com.linxi.brailleback.bookshelf.BookKinds
import com.linxi.brailleback.compose.BookshelfController
import com.linxi.brailleback.reader.OpenWithFormats

/** 一次「外部打开」请求解析后的结果。 */
internal data class OpenWithFile(
    val uri: Uri,
    val displayName: String?,
    val mimeType: String?,
    val ext: String,
)

internal object OpenWithIntake {

    private const val TAG = "OpenWith"

    /** 是不是「外部打开」类 intent。用来区分桌面启动（不该有任何提示）。 */
    fun isOpenWithIntent(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_VIEW || intent?.action == Intent.ACTION_SEND

    /**
     * 解析 intent。不是外部打开、没有文件、或 scheme 不在白名单里时返回 null。
     *
     * @return 解析结果；调用方只在 [isOpenWithIntent] 为真时才把 null 当异常提示。
     */
    fun parse(context: Context, intent: Intent?): OpenWithFile? {
        if (intent == null) return null
        val uri: Uri? = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> sendStreamOf(intent)
            else -> null
        }
        if (uri == null) {
            Log.w(TAG, "intent=${intent.action} 没有带文件 uri")
            return null
        }
        val scheme = uri.scheme
        if (scheme != ContentResolver.SCHEME_CONTENT && scheme != ContentResolver.SCHEME_FILE) {
            Log.w(TAG, "忽略不支持的 scheme=$scheme uri=$uri")
            return null
        }
        // 只读打开：外部给的是读授权，写授权一概不要。
        val displayName = queryDisplayName(context, uri)
        val mime = intent.type?.takeIf { it.isNotBlank() }
            ?: readMimeType(context, uri)
        val ext = OpenWithFormats.resolveExt(displayName, mime, uri.toString())
        Log.d(
            TAG,
            "解析外部打开 action=${intent.action} scheme=$scheme " +
                "name=$displayName mime=$mime ext=$ext fallback=${OpenWithFormats.effectiveExt(ext)}",
        )
        return OpenWithFile(uri, displayName, mime, ext)
    }

    /**
     * 把文件交给阅读器：先复制到应用私有暂存目录，再按类型走统一阅读器路由加载。
     *
     * 暂存期间不写书架；用户退出阅读器时再确认是否保存。
     * 不支持的格式在这里就用中文提示挡住，不进阅读器，避免用户听一串加载失败。
     */
    fun open(activity: Activity, file: OpenWithFile) {
        // 图片：不送阅读器（读不了二进制），转给拍照识字页识别成文本。
        if (OpenWithFormats.isImage(file.ext)) {
            Log.d(TAG, "图片转 OCR ext=${file.ext} uri=${file.uri}")
            val intent = Intent(activity, com.linxi.brailleback.ocr.OcrCaptureActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = file.uri
                type = file.mimeType ?: "image/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                activity.startActivity(intent)
            } catch (e: Exception) {
                LogUtils.logWithTag(Log.ERROR, TAG, "转交拍照识字失败：%s", e.toString())
                feedback(activity, activity.getString(R.string.open_with_failed, e.message ?: ""))
            }
            return
        }
        if (OpenWithFormats.isUnsupported(file.ext)) {
            Log.w(TAG, "不支持的外部文件 ext=${file.ext} uri=${file.uri}")
            feedback(activity, activity.getString(R.string.braille_reader_unsupported_format, file.ext))
            return
        }
        takeReadPermission(activity, file.uri)
        val name = OpenWithFormats.placeholderName(
            displayName = file.displayName,
            uriString = file.uri.toString(),
            ext = file.ext,
            fallbackBase = activity.getString(R.string.open_with_unnamed),
        )
        // 与书架 / 工具导入同一路由：按扩展名判定的通道拼阅读器 Intent，统一落到
        // BrailleReaderActivity，不另起阅读界面；记不住的类型留给阅读器通道再补。
        val kind = BookKinds.of(file.ext, null)
        // 复制可能几十 MB，放到后台线程，避免卡住主线程；完成后回主线程直接打开阅读器。
        Thread {
            val pendingUri = try {
                ExternalFileStore.copyToPending(activity, file.uri, name, file.ext)
            } catch (e: Exception) {
                LogUtils.logWithTag(Log.ERROR, TAG, "暂存外部文件失败：%s", e.toString())
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        feedback(activity, activity.getString(R.string.open_with_failed, e.message ?: ""))
                    }
                }
                return@Thread
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) {
                    ExternalFileStore.discardPending(activity, pendingUri)
                    return@runOnUiThread
                }
                val intent = BookshelfController.readerIntent(activity, pendingUri, kind).apply {
                    putExtra(BrailleReaderActivity.EXTRA_PENDING_EXTERNAL_SAVE, true)
                }
                try {
                    activity.startActivity(intent)
                } catch (e: Exception) {
                    LogUtils.logWithTag(Log.ERROR, TAG, "转交阅读器失败：%s", e.toString())
                    ExternalFileStore.discardPending(activity, pendingUri)
                    feedback(activity, activity.getString(R.string.open_with_failed, e.message ?: ""))
                }
            }
        }.start()
    }

    /** 统一反馈：读屏走 announce，无读屏才弹 Toast；与阅读器 notifyUser 同一口径。 */
    private fun feedback(activity: Activity, message: CharSequence) {
        activity.window?.decorView?.announceForAccessibility(message)
        val am = activity.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        val readerOn = am?.isEnabled == true && am.isTouchExplorationEnabled
        if (!readerOn) Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun sendStreamOf(intent: Intent): Uri? =
        intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)

    /**
     * 尽量持久化读权限。
     *
     * 图片 OCR 仍直接用来源 URI；普通文件随后会复制到应用私有目录，不再依赖它。
     * 持久化失败只留痕，不拦住本次打开。
     */
    private fun takeReadPermission(activity: Activity, uri: Uri) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
        try {
            activity.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            LogUtils.logWithTag(
                Log.WARN, TAG, "无法持久化 URI 权限（本次仍可读）：%s", e.toString())
        }
    }

    /** 取 provider 报的显示名；查不到就回落到 URI 末段。 */
    private fun queryDisplayName(context: Context, uri: Uri): String? {
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && cursor.moveToFirst()) {
                    return cursor.getString(idx)
                }
            }
        } catch (e: Exception) {
            // 部分 provider 不支持查询，回落到 URI 末段，不打断打开流程。
            LogUtils.logWithTag(Log.WARN, TAG, "查询显示名失败：%s", e.toString())
        }
        return uri.lastPathSegment
    }

    private fun readMimeType(context: Context, uri: Uri): String? = try {
        context.contentResolver.getType(uri)
    } catch (e: Exception) {
        LogUtils.logWithTag(Log.WARN, TAG, "查询 MIME 失败：%s", e.toString())
        null
    }
}
