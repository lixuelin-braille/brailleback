/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 */

package com.linxi.brailleback

/** 微信读书的 Android 包名。 */
internal const val WECHAT_READING_PACKAGE = "com.tencent.weread"

/**
 * 当前内容是不是微信读书的正文，以及「上一行/下一行」在它里面要不要
 * 走点显器这一侧的就地翻屏。
 *
 * 判定只看两件事：当前内容是微信读书的节点，且不在输入法编辑态。不再看
 * 点显器键名或机型：任何点显器只要把按键映射成标准的
 * `CMD_NAV_LINE_PREVIOUS` / `CMD_NAV_LINE_NEXT`（或本来就发平移命令），
 * 在微信读书里都会走到同一套翻屏逻辑。其他应用仍按原来的机型判定，
 * 不受这个通用分支影响。
 */
internal fun shouldPanWeChatLineKey(packageName: String?, editingWithIme: Boolean): Boolean {
    return !editingWithIme && packageName == WECHAT_READING_PACKAGE
}

/** 当前内容所属应用的包名：优先首节点，其次末节点；都没有时返回 null。 */
internal fun Content.contentPackageName(): String? {
    return getFirstNode()?.packageName?.toString()
        ?: getLastNode()?.packageName?.toString()
}
