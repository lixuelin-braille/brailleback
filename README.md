# brailleback盲文

## 这是什么

安卓盲文辅助软件，把手机屏幕上的文字转成盲文点位，接到点显器上用手指阅读。

- 给盲人：接上点显器就能读书、操作手机；应用自带中文盲文输入法。
- 给明眼人：基于 Google BrailleBack（eyes-free）定制的安卓无障碍应用，内置自研中文盲文排版与分词。
- 名字寓意："林"+"夕"相叠为"梦"，希望帮视障朋友"看见"世界、实现梦想。

## 能做什么

- **读**：把书籍、网页等正文翻成盲文点位，推送到点显器。
- **写**：内置盲文输入法，按点位打字。
- **摸（图形与数学）**：盲文图形与数学表达式可以上显点显器。
- **连（点显器）**：支持 USB 与蓝牙连接点显器。

## 怎么装

1. **Release 安装包**：从仓库 release 页面下载 APK 安装。
2. **侧载安装**：先在系统里允许「安装未知应用」；Android 13+ 若无障碍开关打不开，到应用信息 → 右上角三点 → 允许受限设置；小米等机型还要在应用管理里关闭自动 / 手动管理。排障细节见 `docs/119`（该文档在未合并分支上，合入后链接生效）。
3. **装完第一步**：打开应用，运行「设备与权限自检」，按播报逐项处理。

## 怎么反馈

- 在仓库 issue 区提交反馈。
- 能附日志更好：在设置 → 开发者选项里导出日志一并附上。
- 盲人用户可以直接说现象（什么书、走到哪一步、听到什么播报），不用描述技术细节。

## 已知限制

- 翻译期滚屏偶有停顿。
- 点显器只支持 USB / 蓝牙。
- Android 13+ 侧载需注意受限设置。

> 📚 **完整文档见 [`docs/`](./docs/README.md)**
>
> 当前重点：**[182-下一步功能规划（2026-12-05）](./docs/182-下一步功能规划-2026-12-05.md)**
> 稳定性清单（07）里 S1/S2/S4 等已修复，仅 S5/S8 继续观察
> 项目方针：**不迁移到 TalkBack，专注现有项目的稳定性**

## 开发者

### 技术架构

- 基础：**Google BrailleBack**（eyes-free 开源）定制
  - ⚠️ 注意：不是 TalkBack。TalkBack fork 在另一个目录 `/d/软件/林夕读屏`，
    是"未来可能的迁移目标"，但**当前决策是不迁移**（见 `docs/98-存档-…`）
- 核心价值：自研中文盲文引擎
  - `JiebaDict` 自实现 jieba 分词（DAG + 最大概率，零第三方依赖）
  - `BrailleSegmenter` 规则引擎（书名号/数字/化学式保护、虚词分写、2+2 语节分写）
  - 阳光强制分写词库（1,439 条）+ 专名词表
  - 通用盲文全字符表（zhcn-cbs-full，含生僻字同音覆盖）
  - 避头点 + 避尾点（国标排版规则）
- 语言：Java + Kotlin 混编（分词引擎纯 Java/Kotlin）；
  liblouis（盲文转换）与 brltty（点显器驱动）通过 JNI 调用

### 模块

| 模块 | 说明 |
|:---|:---|
| `brailleback` | 主应用（无障碍服务、导航、规则、折行、音效、输入法、UI） |
| `service` | 盲文服务（**自研中文分词引擎** + liblouis JNI + brltty/HID 点显器驱动 + 盲文表/词库） |
| `client` | 客户端库（AIDL 契约与数据类） |
| `libraries/utils` | 通用工具（无障碍节点工具、标签管理、MIDI） |
| `libraries/compatutils` | Android 各版本兼容封装 |

**应用身份**：`applicationId = com.linxi.brailleback`（主模块 Java 包名同为 `com.linxi.brailleback`）。
已与 Google 原版 `com.googlecode.eyesfree.brailleback` 解耦，可同机并存安装。
AIDL 包名、2 个自定义权限名、3 个服务 action 名，连同 `service`/`addon` 的 JNI 包名，
属于对外契约层，**故意保持原样**，改动规则与原因见
[63-包名与应用身份独立化](./docs/63-包名与应用身份独立化.md)。

### 工程布局

2026-11-20 起统一为 AGP 标准目录，**11 个模块都不再有 `sourceSets` 覆写**：

| 内容 | 位置 |
|:---|:---|
| Kotlin + Java 源码 | `src/main/java/`（Android 惯例：Kotlin 也放 java 源根） |
| AIDL | `src/main/aidl/` |
| 资源 / 资产 | `src/main/res/`、`src/main/assets/` |
| 清单 | `src/main/AndroidManifest.xml` |
| 单元测试 / 仪器测试 | `src/test/`、`src/androidTest/` |

唯一保留的覆写是 `service` 的两条：`main.jniLibs.srcDirs = ['jniLibs']`（预编译 `.so` 的唯一入库位置）、
`test.assets.srcDirs = ['src/main/assets']`（单测直接读同一份词表，不复制第二份）。
迁移过程与踩坑见 [`docs/45-源码布局与工程结构现代化`](./docs/45-源码布局与工程结构现代化.md)。

### 构建

环境：AGP 9.2.0 + Gradle 9.4.1，JDK 17+，compileSdk/targetSdk 37（Android 17），minSdk 29（Android 10），NDK 28.2（AGP 默认）。
依赖版本与 `compileSdk/targetSdk/minSdk` 统一在 **`gradle/libs.versions.toml`**，
模块脚本里不再出现 `group:artifact:version` 字面量（有契约测试守着）。

```bash
# 推荐：用系统 gradle 并强制重跑（wrapper 会从网络下载；不加强制可能全 UP-TO-DATE 不出包）
gradle :brailleback:assembleDebug --rerun-tasks

# 或官方方式（wrapper 已配腾讯镜像）
./gradlew assembleDebug
```

产物：`brailleback/build/outputs/apk/debug/brailleback-debug.apk`（debug 实测 57.7 MB，arm64-v8a + armeabi-v7a 双架构；minSdk 抬到 29 后 dex 不压缩，体积比早期 33.4 MB 那一版大是预期内的。迁移布局并去掉重复的 layout-v17 后从 62.5 MB 降到 57.7 MB）

> ⚠️ 已知小问题：`local.properties` 的 `ndk.dir` 指向 NDK 29，与 AGP 默认的 28.2 不一致，
> 会报 `CXX1104` 且 `.so` 未 strip（不影响运行，仅 APK 偏大）。详见 `docs/00`。

### 持续集成

`.github/workflows/ci.yml` 两个 job：

- **单元测试**：push / PR 自动跑 `:brailleback:testDebugUnitTest`（本地实测 83 套件 / 743 用例，
  含 `:service:testDebugUnitTest`），输出用例总数并上传 XML 报告。
- **lint 门禁**：`:brailleback:lintDebug :service:lintDebug`，`abortOnError=true`——
  error 级问题（`NewApi`、`RegisterReceiverFlag`、`WrongConstant` 等）直接让 CI 变红。
  该 job 会装 NDK `28.2.13676358`（app 依赖 addon 的 ndk-build）。

本地等价命令：

```bash
./gradlew :brailleback:testDebugUnitTest --rerun-tasks --no-build-cache
./gradlew :brailleback:lintDebug :service:lintDebug
```

CI 里额外传 `-x verifyNativeLibs`：那个任务比对「jni 源码 mtime vs `jniLibs/*.so` mtime」，
只有本地编辑顺序下才有意义，CI 全新 checkout 会误报。

`MissingTranslation` 在两个模块的 `lint.xml` 里降级为 warning：仓库有 52 个语言目录，
新增字符串只保证简体，缺译是已知状态，但不该让构建整片变红。

## 文档

| 文档 | 内容 |
|:---|:---|
| [docs/README.md](./docs/README.md) | **文档索引** |
| [00-项目总览与架构](./docs/00-项目总览与架构.md) | 架构、数据流、构建、资源 |
| [179-liblouis升级到3.40.0](./docs/179-liblouis升级到3.40.0-2026-12-03.md) | 引擎 3.38/3.35 → 3.40.0，表 500 张，表包重建与验证 |
| [01~04 各模块文档](./docs/README.md) | brailleback / service / client / libraries |
| [05-中文盲文引擎详解](./docs/05-中文盲文引擎详解.md) | 分词规则、常量表、质量改进 |
| [06-下一步开发指引](./docs/06-下一步开发指引.md) | 路线、TODO、扩展点、调试 |
| **[07-稳定性改进清单](./docs/07-稳定性改进清单.md)** | **当前重点：5 个真问题及改法** |
| [121-发布工程与密钥保管](./docs/121-发布工程与密钥保管.md) | release 签名、指纹、版本号与备份要求 |
| *[45-源码布局与工程结构现代化](./docs/45-源码布局与工程结构现代化.md)* | *2026-11-20：11 模块迁到标准目录、契约测试路径改写、踩坑记录* |
