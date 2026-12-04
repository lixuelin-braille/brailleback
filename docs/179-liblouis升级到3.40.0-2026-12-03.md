# liblouis 升级到 3.40.0（2026-12-03）

## 结论

| 项 | 升级前 | 升级后 |
|:---|:---|:---|
| 翻译引擎（`service/jni/liblouiswrapper`） | 3.38.0（2026-06-01） | **3.40.0（2026-12-01）** |
| 翻译引擎（`addon/brailletranslate/jni/third_party`） | 3.35.0 | **3.40.0**（两处一致） |
| 盲文表 | 3.38.0 官方 485 张 + 本地派生 | 3.40.0 官方 491 张 + 本地 9 张 = **500 张** |
| 表包 `translationtables.zip` | 484 条目 / 4,370,815 字节 | **500 条目 / 4,746,065 字节** / SHA256 `4D38F63F…5B1C3` |

`liblouis` 已进入维护模式，之后到 2027-11 还有 4 个版本，新特性转向 `louis-rs`
（Rust 实现）。本轮只升 3.40.0，不换实现。

## 改了什么

### 1. 表（`service/jni/liblouiswrapper/liblouis/tables/`）

- 用官方 3.40.0 的 491 张表整体覆盖；保留官方没有的 9 张本地文件：
  `zhcn-cbs-full.ctb`、`zhcn-cbs-homophone.ctb`、`zhcn-g1-toned-full.ctb`、
  `zhcn-cbs-missing-supplement.txt`、`es.tbl`、`hu.tbl`、`et.tbl`、`et.ctb`、
  `maketablelist.sh`（其中 `es.tbl`/`hu.tbl` 仍被 `tablelist.xml` 引用）。
- 与旧文件逐字节比对：此前记作「本地增量」的中文表（`zhcn-cbs.ctb`/`zhcn-g1.ctb`/
  `zhcn-g2.ctb`/`en-ueb-g1.ctb`）与官方内容完全相同，字节差只是 CRLF 与 LF 的换行差，
  不是内容增量；这次直接换为官方原文。
- 新进 15 张（3.39/3.40 新增）：`ky-g1.utb`、`uk-eu.utb`、`ru-math.uti`、
  `es-chess.utb`、`es-math-8dots.utb`、`es-chem-8dots.utb`、`gl.tbl`、`eu.tbl`、
  `ht-g1.utb`、`ht-frenchcompatibility.uti`、`en-nz-g1.utb`、`en-nz-g2.ctb`、
  `fr-bfu-comp6-puncs-math.uti`、`cyrillicLetterDef6Dots.uti`、
  `cyrillicTableLatinCompatibility.uti`。

### 2. 引擎源码（两处同版本）

- 9 个 `.c`、`internal.h` 换成 3.40.0 官方；`liblouis.h` 用官方 `liblouis.h.in`
  把 `@WIDECHAR_TYPE@` 换成 `unsigned short int` 生成（与旧头文件同口径）；
  `config.h` 保留本地 Android 版，只把 `PACKAGE_VERSION`/`VERSION` 同步为 `3.40.0`。
- 3.40 的源文件集合与 3.38 相同（9 个 `.c`），`Android.mk` 无需改动。

### 3. 预编译库

`service` 的库不走 Gradle（AGP 9 不允许库模块跑 ndk-build），按既有流程手动装配：

```
cd service/jni
"C:/tools/android-sdk/ndk/28.2.13676358/ndk-build.cmd" APP_ABI=arm64-v8a   NDK_OUT=jni/obj NDK_LIBS_OUT=jniLibs -j4
"C:/tools/android-sdk/ndk/28.2.13676358/ndk-build.cmd" APP_ABI=armeabi-v7a NDK_OUT=jni/obj NDK_LIBS_OUT=jniLibs -j4
```

再把 `service/jni/jniLibs/<abi>/liblouiswrap.so` 覆盖到 `service/jniLibs/<abi>/`。
`addon:brailletranslate` 由 Gradle 自己编（`:addon:brailletranslate:buildNdkBuildDebug`）。

### 4. 表包

两个位置必须逐字节一致，整目录打包（条目名 `liblouis/tables/<文件名>`）：

- `service/src/main/res/raw/translationtables.zip`
- `addon/brailletranslate/src/main/res/raw/translationtables.zip`

本轮顺带补上此前漏包的 `zhcn-cbs-full.ctb`，条目由 484 → 500。

## 验证

- `:brailleback:testDebugUnitTest` 1475 例、0 失败、1 跳过；
- `:service:testDebugUnitTest` 261 例、0 失败；
- `verifyNativeLibs` 通过（`.so` 不落后于 `service/jni` 源码）；
- 模拟器 `brailleback_api35`（`emulator-5554`）：安装后打开「盲文表」，一级列表
  **88 组 / 140 条**（换表前后都是这套 500 张表，前 83 组 / 135 条不变，末尾多出
  3.40 新增的 5 个语言组），中文组 5 项（全部六点）；选中「泰语（泰国）- 0 级」后
  logcat 无 liblouis 编译告警（3.39 修的正是 `th-g1.uti`/`th-g2.ctb` 的 bug）。

## 清单收尾（已完成）

- 3.39/3.40 新增、谷歌没有的 5 种语言表已按「谷歌没有的语言就接着补组」的既有规则
  登记进 `tablelist.xml` 末尾：`ky-g1`（`ky-g1.utb`）、`gl-g1`（`gl.tbl`）、
  `eu-g1`（`eu.tbl`）、`ht-g1`（`ht-g1.utb`）、`mi-g1`（`mao-nz-g1.ctb`），全部六点一级；
  同时在 `BrailleTableCatalog.REGION_HINTS` 补了 `ky→KG`、`gl→ES`、`eu→ES`、`ht→HT`、`mi→NZ`。
  模拟器实测清单 88 组 / 140 条，新组尾部可见，毛利语组内条目为「毛利语（新西兰）」。
- 按既定规则**仍未进清单**：`uk-eu.utb`（乌克兰语谷歌有）、`es-chess/es-math-8dots/es-chem-8dots`
  （西班牙语谷歌有且属专项表）、`en-nz-g1/g2`（英语谷歌有）、`ru-math.uti` 与
  `fr-bfu-comp6-puncs-math.uti`、`cyrillic*.uti`（include 文件，不是入口表）。
- `lou_setDataPath` 在 3.40 标记为 deprecated（logcat 有 `lou_setDataPath is deprecated`
  警告），功能正常；将来可换 `lou_setPathType`/`lou_getTable` 新入口。
