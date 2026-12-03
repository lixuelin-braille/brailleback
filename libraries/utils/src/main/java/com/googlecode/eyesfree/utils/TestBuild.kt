/*
 * Copyright (C) 2026 The BrailleBack Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License"); you may not
 * use this file except in compliance with the License. You may obtain a copy
 * of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */

package com.googlecode.eyesfree.utils

/**
 * 构建日志口径总开关。
 *
 * 2026-11-26 集成分支（`test/build-all-20261126`）曾把文件日志默认开到 VERBOSE：
 * 主日志 100 KB / 6 份、`driver stats` 与 `dots stats` 每 30 秒两行，实际把
 * 256 KB 窗口在几十分钟内刷满，连接瞬间的握手信息全部被轮转掉。
 *
 * 现已恢复常规口径：INFO、256 KB / 3 份、无测试标记，统计行降到 DEBUG
 * （只有把“日志详细程度”调到“详细”才落盘）。连接 / 驱动 / 方数 / 键表这类
 * 一次性事件改由 `brailleback-events.log` 单独保留，不依赖本开关。
 *
 * 需要重新做现场取证时，把 [VERBOSE_BY_DEFAULT] 置 true 即可回到旧的测试口径。
 */
object TestBuild {

    /** 是否默认把文件日志开到 VERBOSE（常规口径为 false）。 */
    const val VERBOSE_BY_DEFAULT = false

    /** 写入主日志文件首行的构建标记；常规口径下不写。 */
    const val MARKER = "TEST-BUILD 2026-11-26 test/build-all-20261126"
}
