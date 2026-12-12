/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 书架批量导入的纯逻辑：只有「怎么算数」和「怎么说话」，不碰 Context 与 SAF。
 *
 * 拆出来的理由和批量导出一致：这部分能跑 JVM 单测，
 * 而真正调系统选择器、写偏好的那层在 [com.linxi.brailleback.compose.BookshelfController] 里。
 */

package com.linxi.brailleback.batch

/** 一次多选之后，各归各类的本数。 */
internal data class BatchImportTally(
    /** 真正新增进书架的。 */
    val added: Int,
    /** 本来就在书架里、只会被提到最前。 */
    val duplicates: Int,
    /** 超出书架上限、被挤掉的最旧本数。 */
    val dropped: Int,
) {
    val isEmpty: Boolean get() = added == 0 && duplicates == 0
}

internal object BatchImports {

    /**
     * 算这次多选的结果。
     *
     * [picked] 是用户选中的 uri（可能同一本被点到两次，所以要先去重）；
     * [existing] 是当前书架已有 uri；[limit] 是书架上限。
     *
     * 顺序不影响结果：去重按首次出现算，重复点同一本不会在书架里出现两行。
     */
    fun tally(picked: List<String>, existing: Set<String>, limit: Int): BatchImportTally {
        val wanted = picked.distinct()
        val duplicates = wanted.count { it in existing }
        val added = wanted.size - duplicates
        // 新增后总量可能超上限，超出的部分挤掉最旧的；already 已在架上的书不算新增，
        // 但它们仍占位置，所以用「原数量 + 新增」作基数。
        val kept = (existing.size + added).coerceAtMost(limit.coerceAtLeast(0))
        val dropped = (existing.size + added - kept).coerceAtLeast(0)
        return BatchImportTally(added = added, duplicates = duplicates, dropped = dropped)
    }
}
