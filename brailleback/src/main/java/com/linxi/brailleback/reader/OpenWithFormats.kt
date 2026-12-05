/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 外部打开（「用其他应用打开」/「分享到」）的格式判定。
 *
 * 全部是纯函数：不碰 Context、不读资源，JVM 单测可直接跑。
 * 判定顺序固定为「文件显示名的扩展名 → MIME → URI 末段扩展名 → 兜底纯文本」。
 *
 * 微信、QQ 分享文件时 MIME 常见 `application/octet-stream`，`.brf` 也报这个；
 * 所以必须先看扩展名，否则盲文文件会被当成二进制拒掉。
 */

package com.linxi.brailleback.reader

internal object OpenWithFormats {

    /** 一点线索都没有时按纯文本处理：阅读器本来就会对未知后缀按文本解码。 */
    const val FALLBACK_EXT = "txt"

    /** 各家文件提供方对未知类型统一报这个；它不携带任何格式信息。 */
    const val MIME_OCTET_STREAM = "application/octet-stream"

    /**
     * 阅读器真能读的格式，与 [com.linxi.brailleback.BrailleFileDecoder] /
     * [com.linxi.brailleback.EbookTextExtractor] / [com.linxi.brailleback.PdfTextExtractor]
     * 的能力保持一致。
     */
    val SUPPORTED_EXT = setOf(
        "txt", "text",
        "brf", "brl", "bdo", "bdoc",
        // xht 与 EbookTextExtractor 的 SUPPORTED_EXT 保持一致：那份认它，
        // 这份漏了会让「外部打开 .xht」被判未知格式挡在门外面。
        "epub", "html", "htm", "xhtml", "xht", "shtml", "shtm",
        // PDF 只取文字层，扫描件取不出字，会在阅读器里报「没有文字层」。
        "pdf",
        "md", "markdown",
        "docx", "docm",
        // 老式办公文档：.doc 走 POI/HWPF，.odt/.fodt 走 zip+XML，.rtf 走控制字剥离。
        "doc", "odt", "fodt", "rtf",
        // Kindle：.mobi/.azw3/.prc 是 PalmDB + PalmDOC，取正文，不做 DRM 解密。
        // .pdb 是老 Palm 电子书（TEXtREAd），同一套记录表；.umd 是掌上书苑格式。
        "mobi", "azw3", "azw", "prc", "pdb", "umd",
        // CHM：ITSF 容器 + LZX 解压，只取 htm/txt 正文；纯图片的 CHM 会说没有文字。
        "chm",
        // 幻灯片：.ppt/.pps 走 POI HSLF，.pptx/.ppsx 走 zip+XML，取文字与备注。
        "ppt", "pptx", "pps", "ppsx",
    )

    /**
     * 图片后缀：不送阅读器，改送「拍照识字」页识别成文本。
     * 这里必须是「有结论」的格式，否则 provider 报 octet-stream 时会被当纯文本硬解码。
     */
    val IMAGE_EXT = setOf(
        "jpg", "jpeg", "jfif", "png", "gif", "bmp", "webp", "heic", "heif", "avif",
    )

    /**
     * 明确不支持的二进制/排版格式。口径与
     * [com.linxi.brailleback.BrailleReaderActivity.UNSUPPORTED_EXT] 相同：
     * 那份是阅读器解码前的最后一道闸，这份用于「外部打开」提前给提示，避免
     * 用户点开 MOBI 后先进阅读器再被弹回来。两处各自持有，改动时请一起改。
     *
     * 图片不在其中：图片走 [IMAGE_EXT] 转 OCR，不是「打不开」。
     */
    val UNSUPPORTED_EXT = setOf(
        "wps",
        "rar", "zip", "7z",
    )

    /** MIME → 扩展名。只登记常见的；未登记的 text 系 MIME 一律按纯文本。 */
    private val MIME_TO_EXT = mapOf(
        "text/plain" to "txt",
        "text/html" to "html",
        "application/xhtml+xml" to "xhtml",
        "text/markdown" to "md",
        "text/x-markdown" to "md",
        "application/epub+zip" to "epub",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.ms-word.document.macroenabled.12" to "docm",
        "application/msword" to "doc",
        "application/rtf" to "rtf",
        "text/rtf" to "rtf",
        "application/vnd.oasis.opendocument.text" to "odt",
        "application/pdf" to "pdf",
        "application/vnd.amazon.ebook" to "azw3",
        "application/x-mobipocket-ebook" to "mobi",
        "application/zip" to "zip",
        "application/x-zip-compressed" to "zip",
        "application/x-rar-compressed" to "rar",
        "application/vnd.rar" to "rar",
        "image/jpeg" to "jpg",
        "image/jfif" to "jfif",
        "image/avif" to "avif",
        "image/png" to "png",
        "image/gif" to "gif",
        "image/bmp" to "bmp",
        "image/webp" to "webp",
    )

    /**
     * 取文件名的扩展名（小写）。
     *
     * 只认最后一个点之后的部分；`.txt` 这种「点开头的隐藏文件」和末尾带点的
     * 名字都返回空串，避免把隐藏文件名整个当成扩展名。
     */
    fun extOfName(name: String?): String {
        val base = name?.trim()
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            ?.takeIf { it.isNotEmpty() }
            ?: return ""
        val dot = base.lastIndexOf('.')
        if (dot <= 0 || dot == base.length - 1) return ""
        return base.substring(dot + 1).lowercase()
    }

    /**
     * 从 URI 字符串末段取扩展名。
     *
     * `content://media/external/file/1000000123` 这种末段是纯数字，返回空串；
     * 带文件名的 `.../documents/primary:Books/三国演义.brf` 能取出 `brf`。
     */
    fun extOfUri(uriString: String?): String {
        val s = uriString?.trim().orEmpty()
        if (s.isEmpty()) return ""
        val last = s.substringBefore('?').substringAfterLast('/')
        return extOfName(last)
    }

    /**
     * MIME → 扩展名。
     *
     * `application/octet-stream` 视为「没有信息」而不是「二进制」：微信把 `.brf`
     * 也报成它，认成二进制就等于永远打不开盲文文件。
     */
    fun extOfMime(mime: String?): String {
        val base = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (base.isEmpty() || base == MIME_OCTET_STREAM) return ""
        MIME_TO_EXT[base]?.let { return it }
        if (base.startsWith("text/")) return "txt"
        return ""
    }

    /** 扩展名是不是「有明确结论」的格式（支持、明确不支持、图片转 OCR 都算）。 */
    fun isKnown(ext: String): Boolean =
        ext in SUPPORTED_EXT || ext in UNSUPPORTED_EXT || ext in IMAGE_EXT

    /** 明确不支持：应当在进阅读器之前就提示用户。 */
    fun isUnsupported(ext: String): Boolean = ext in UNSUPPORTED_EXT

    /** 图片：转给拍照识字页处理，不进阅读器。 */
    fun isImage(ext: String): Boolean = ext in IMAGE_EXT

    /**
     * 归一出一个扩展名，顺序：显示名扩展名 → MIME → URI 末段扩展名。
     *
     * 显示名的扩展名只要是有结论的格式就直接采信（`.TXT`、`.brf` 都算），
     * 这样 provider 把 MIME 报成 octet-stream 也不影响判定。全都认不出时
     * 返回空串，由 [effectiveExt] 落到纯文本。
     */
    fun resolveExt(displayName: String?, mimeType: String?, uriString: String?): String {
        val fromName = extOfName(displayName)
        if (isKnown(fromName)) return fromName
        val fromMime = extOfMime(mimeType)
        if (fromMime.isNotEmpty()) return fromMime
        val fromUri = extOfUri(uriString)
        if (isKnown(fromUri)) return fromUri
        // 陌生长后缀（.kfx 之类）原样返回：阅读器会按文本试，失败提示里也能报出真后缀。
        if (fromName.isNotEmpty()) return fromName
        return fromUri
    }

    /** 实际按什么格式处理：认不出就当纯文本。 */
    fun effectiveExt(ext: String): String = ext.ifEmpty { FALLBACK_EXT }

    /**
     * 书架里显示的占位名。
     *
     * 优先 provider 报的显示名；其次是 URI 末段（要看起来像文件名才用，
     * 数字 ID 不行）；都没有就用「[fallbackBase].扩展名」——盲人用户听到的
     * 至少得是个能区分书的名字，而不是一串 ID。
     */
    fun placeholderName(
        displayName: String?,
        uriString: String?,
        ext: String,
        fallbackBase: String,
    ): String {
        val name = displayName?.trim().orEmpty()
        if (name.isNotEmpty()) return name
        val last = uriString?.substringBefore('?')?.substringAfterLast('/')?.trim().orEmpty()
        val looksLikeFileName = last.isNotEmpty() && last.contains('.') &&
            last.substringAfterLast('.').isNotEmpty() && !last.all { it.isDigit() }
        if (looksLikeFileName) return last
        return "$fallbackBase.${effectiveExt(ext)}"
    }
}


