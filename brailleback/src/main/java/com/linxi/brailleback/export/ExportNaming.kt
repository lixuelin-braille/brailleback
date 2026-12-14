/*
 * Copyright (C) 2026 盲文服务 (Braille Service)
 *
 * 文件名规划：把「拆分后命名」与「同名文件处理」两项设置算成一张待写清单（纯 JVM，可单测）。
 *
 * 为什么收成一处：拆 BrF 与批量导出都要拼「书名 + 序号」并按同名策略处理，
 * 各自写一套的下场是同一个目录里两套命名规则互相打架。这里只认设置给的两个键，
 * 不碰 Context、不碰 SAF，所以能在单测里把三策略逐条钉住：
 * 改名绝不覆盖、跳过一定不漏报、覆盖一定要用户二次确认（确认在界面层做）。
 */

package com.linxi.brailleback.export

/** 同名文件处理三策略，键与「同名文件处理」的三个选项一一对应。 */
internal enum class DuplicatePolicy {
    RENAME,
    SKIP,
    OVERWRITE;

    companion object {
        /** 未知键按改名走：改名永远不丢文件，是最安全的兜底。 */
        fun of(key: String): DuplicatePolicy = when (key) {
            "skip" -> SKIP
            "overwrite" -> OVERWRITE
            else -> RENAME
        }
    }
}

/**
 * 一条待写文件：[skip] 为真表示按「跳过」策略不写；[conflict] 表示撞上了已有文件
 * （界面据此念「将覆盖」或汇总「跳过 N 个」）。
 */
internal data class PlannedName(
    val fileName: String,
    val skip: Boolean = false,
    val conflict: Boolean = false,
)

internal object ExportNaming {

    /** 三策略统一入口：返回顺序与 [desired] 一一对应，界面按同一顺序播报。 */
    fun plan(
        desired: List<String>,
        taken: Set<String> = emptySet(),
        policy: DuplicatePolicy = DuplicatePolicy.RENAME,
    ): List<PlannedName> = when (policy) {
        DuplicatePolicy.RENAME -> rename(desired, taken)
        DuplicatePolicy.SKIP -> desired.map { name ->
            PlannedName(name, skip = name in taken, conflict = name in taken)
        }
        // 覆盖不改名：撞名也照旧写，provider 会替换同名文件（确认在界面层做）。
        DuplicatePolicy.OVERWRITE -> desired.map { name ->
            PlannedName(name, skip = false, conflict = name in taken)
        }
    }

    /** 改名：第一次原样，撞名就加 `-2`、`-3`（批内重名与目录重名一起数）。 */
    private fun rename(desired: List<String>, taken: Set<String>): List<PlannedName> {
        val used = HashSet<String>(taken)
        return desired.map { name ->
            var candidate = name
            var n = 2
            while (candidate in used) {
                candidate = withSuffix(name, n)
                n++
            }
            used += candidate
            PlannedName(candidate, skip = false, conflict = candidate != name)
        }
    }

    /** 在扩展名前插序号；没有扩展名（`dot <= 0`）就直接接在后面。 */
    fun withSuffix(name: String, n: Int): String {
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) "$name-$n" else name.substring(0, dot) + "-" + n + name.substring(dot)
    }

    /**
     * 拆分后的卷名清单：命名规则取设置（书名+序号 / 只用书名），同名按策略处理。
     *
     * [count] 是拆出来的卷数（1 起算的序号），[rule] 见 [ExportSettingsModel.NAME_RULES]。
     */
    fun splitNames(
        stem: String,
        extension: String,
        count: Int,
        rule: String,
        taken: Set<String> = emptySet(),
        policy: DuplicatePolicy = DuplicatePolicy.RENAME,
    ): List<PlannedName> = plan(
        desired = (1..count).map { index ->
            ExportSettingsModel.splitFileName(stem, index, extension, rule)
        },
        taken = taken,
        policy = policy,
    )
}
