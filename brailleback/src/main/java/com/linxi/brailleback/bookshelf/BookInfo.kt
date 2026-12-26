/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架统一句柄模型：一本书在书架上的「只读快照」。
 *
 * 纯 JVM：不引 android.*，类型判定、名称归一、进度口径都能在 JVM 单测里直接跑，
 * 不依赖 Android 桩方法（桩方法在单测里只会抛 not mocked）。
 * 字段口径与 compose/BookshelfController.kt 的 ShelfBook 对齐：
 * 控制器负责读写偏好，这里只做「一条记录长什么样、怎么念」的值对象。
 */

package com.linxi.brailleback.bookshelf

/**
 * 书的通道类型。
 *
 * MUSIC / MATH 扩展名猜不出来（简谱常是 .txt、数学文档常是 .docx/.epub），
 * 只能靠「用对应通道打开过」这件事记下来；BRAILLE / DOCUMENT 可由扩展名粗分。
 */
internal enum class BookKind { MUSIC, MATH, BRAILLE, DOCUMENT }

/**
 * 书架卡片是否显示类型标签。
 *
 * 普通文档是默认类型，标出来只会重复占读屏和点显器位置；乐谱、数理化、盲文电子书才标。
 * 类型筛选里的选项不受影响，仍保留四类。
 */
internal fun BookKind.showsKindLabelOnShelfCard(): Boolean = this != BookKind.DOCUMENT

/**
 * 书的来源：决定书架上要不要念「文件 / 内容」，以及以后怎么重新取读权限。
 * 识别只看 URI 前缀，查询串与片段不影响判定。
 */
internal enum class BookSource { FILE, CONTENT, OTHER }

/**
 * 书名（`ShelfBook.title`）是从哪来的，以及「谁可以盖掉谁」。
 *
 * 优先级从低到高：正文首行 < 元数据（MusicXML `<work-title>`）< 用户改名。
 * 新来源只有比原来更高才写得进去，所以用户改过的名字永不被后两者覆盖。
 */
internal enum class TitleSource(val weight: Int) {
    /** 还没记过：书名仍取文件名。 */
    NONE(0),

    /** 正文首行（普通文档）。 */
    FIRST_LINE(1),

    /** 文件元数据里的标题（MusicXML 的 `<work-title>`）。 */
    METADATA(2),

    /** 用户在书架里改的名字。 */
    USER(3),
}

/**
 * 新来源 [next] 能不能盖掉已有来源 [current]。
 *
 * 同级别不覆盖：先记下的首行就留着，避免同一本书每次打开都换一次名字。
 */
internal fun titleSourceWins(next: TitleSource, current: TitleSource): Boolean =
    next.weight > current.weight

/**
 * 书架里的一本书（渲染用快照，不持有 Context）。
 *
 * @property uri 原始 URI 字符串，是书架去重与进度键的唯一标识
 * @property displayName 归一后的显示名；归一后为空串交给上层兜底（见 BookNames）
 * @property kind 通道类型；未记过时由扩展名粗分（见 BookKinds）
 * @property ext 小写扩展名，无扩展名是空串
 * @property progress 书架要念的进度形态（见 BookProgress）
 * @property openedAt 上次打开时间（毫秒），0 = 旧数据未知
 * @property sizeBytes 文件字节数，-1 = 没查到（别念成 0 字节）
 * @property wordCount 解析时算出的总字数（缓存值），null = 该格式不可靠或还没算过
 * @property source URI 来源类型
 */
internal data class BookInfo(
    val uri: String,
    val displayName: String,
    val kind: BookKind,
    val ext: String,
    val progress: ProgressView,
    val openedAt: Long,
    val sizeBytes: Long,
    val source: BookSource,
    val wordCount: Int? = null,
)
