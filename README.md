# brailleback盲文（林夕盲文）

把手机屏幕上的文字转成盲文点位，送到点显器上，让视障朋友用手指「读」手机。
基于 Google BrailleBack 定制，内置自研中文盲文分词与排版引擎、中文盲文输入法。

- **给盲人用户**：接上点显器就能读书、操作手机，也可以用盲文输入法打字。
- **给明眼人**：源码公开、可自行构建安装的安卓无障碍应用。
- **名字寓意**：「林」与「夕」相叠为「梦」，希望帮视障朋友「看见」世界、实现梦想。

项目仓库：[lixuelin-braille/brailleback](https://github.com/lixuelin-braille/brailleback)

## 功能

- **读**：把书籍、网页等正文译成盲文点位，推送到点显器。
- **写**：内置中文盲文输入法，按点位打字。
- **摸（图形与数学）**：盲文图形与数学表达式可以上点显器。
- **连（点显器）**：支持 USB 与蓝牙连接点显器。

中文盲文引擎（`service` 模块，自研、零第三方运行依赖）：

- `JiebaDict`：自实现 jieba 分词（DAG + 最大概率）。
- `BrailleSegmenter`：分写规则引擎（书名号、数字、化学式保护，虚词分写，2+2 语节分写）。
- 阳光强制分写词库（1,439 条）+ 专名词表 + 通用盲文全字符表。
- 避头点 / 避尾点等国标排版规则。
- 盲文翻译与点显器驱动经 JNI 调用 liblouis 与 BRLTTY。

## 安装

1. **安装包**：从仓库 Releases 页面下载 APK 安装。
2. **侧载提示**：先在系统里允许「安装未知应用」；Android 13 及以上若无障碍开关点不开，到「应用信息 → 右上角三点 → 允许受限设置」；小米等机型还需在应用管理里关闭自动 / 手动管理。
3. **装完第一步**：打开应用，运行「设备与权限自检」，按语音播报逐项处理。

应用包名为 `com.linxi.brailleback`，已与 Google 原版 `com.googlecode.eyesfree.brailleback` 解耦，可与原版同机安装。

## 反馈

- 在本仓库的 Issues 区提交反馈。
- 能附日志更好：在「设置 → 开发者选项」里导出日志一并附上。
- 盲人用户直接说现象即可（什么书、走到哪一步、听到什么播报），不需要描述技术细节。

## 已知限制

- 翻译期滚屏偶有停顿。
- 点显器只支持 USB / 蓝牙。
- Android 13 及以上侧载需注意受限设置，详见上面的安装提示。

## 文档

完整文档见 [docs/README.md](./docs/README.md)，常用入口：

| 文档 | 内容 |
|:---|:---|
| [docs/README.md](./docs/README.md) | 文档索引 |
| [00-项目总览与架构](./docs/00-项目总览与架构.md) | 架构、数据流、构建、资源 |
| [05-中文盲文引擎详解](./docs/05-中文盲文引擎详解.md) | 分词规则、常量表、质量改进 |
| [06-下一步开发指引](./docs/06-下一步开发指引.md) | 路线、TODO、扩展点、调试 |
| [07-稳定性改进清单](./docs/07-稳定性改进清单.md) | 稳定性问题与改法 |
| [179-liblouis升级到3.40.0](./docs/179-liblouis升级到3.40.0-2026-12-03.md) | 引擎升级与盲文表验证 |
| [121-发布工程与密钥保管](./docs/121-发布工程与密钥保管.md) | release 签名、指纹、版本号与备份要求 |

## 开发者

### 工程结构

| 模块 | 说明 |
|:---|:---|
| `brailleback` | 主应用（无障碍服务、导航、规则、折行、音效、输入法、界面） |
| `service` | 盲文服务（中文分词引擎 + liblouis JNI + BRLTTY / HID 点显器驱动 + 盲文表与词库） |
| `client` | 客户端库（AIDL 契约与数据类） |
| `addon` | 附加模块：`brailleime`（盲文输入法）、`brailletranslate`（liblouis 翻译）、`braillecommon`、`brailleinterfaces`、`brailleimeanalytics`、`tbcompat` |
| `libraries/utils` | 通用工具（无障碍节点工具、标签管理、MIDI 等） |
| `libraries/compatutils` | Android 各版本兼容封装 |

语言为 Java + Kotlin 混编。源码按 AGP 标准目录组织：`src/main/java/`、`src/main/aidl/`、`src/main/res/`、`src/main/assets/`、`src/main/AndroidManifest.xml`，测试在 `src/test/` 与 `src/androidTest/`。

包名、AIDL 包名、自定义权限名与服务 action 名属于对外契约层，改动规则见 [63-包名与应用身份独立化](./docs/63-包名与应用身份独立化.md)。

### 构建

环境要求：JDK 17+，Android SDK（compileSdk / targetSdk 37，minSdk 29），NDK 28.2；Gradle 9.4.1 + AGP 9.2.0。依赖版本统一在 `gradle/libs.versions.toml`。

```bash
# 调试包
./gradlew assembleDebug

# 单元测试
./gradlew :brailleback:testDebugUnitTest :service:testDebugUnitTest

# lint 门禁
./gradlew :brailleback:lintDebug :service:lintDebug
```

产物位于 `brailleback/build/outputs/apk/debug/brailleback-debug.apk`，包含 arm64-v8a 与 armeabi-v7a 双架构。

### 持续集成

`.github/workflows/ci.yml` 在 push / PR 时自动运行单元测试与 lint 门禁，并构建 addon 模块检查。`MissingTranslation` 已降级为警告：新增字符串只保证简体中文，其余语言缺译是已知状态。

## 贡献

欢迎提交 Issue 与 Pull Request，提 PR 前请先阅读 [CONTRIBUTING.md](./CONTRIBUTING.md)。改动若能通过上面的单测与 lint 门禁更好。

## 许可与致谢

本项目按 **Apache License 2.0** 发布，许可证全文见 [LICENSE](./LICENSE)。本项目是 Google BrailleBack（eyes-free）的定制 / 派生版本，保留全部上游版权声明；第三方组件许可与出处详见 [NOTICE](./NOTICE)。

- Google BrailleBack（eyes-free）— Apache License 2.0，本项目上游
- liblouis — LGPL-2.1-or-later，盲文翻译 / 反译库
- BRLTTY — 驱动源码 LGPL-2.1-or-later，点显器驱动
- jieba — MIT License，中文分词算法与词频词典
- libraries/utils 兼容工具 — MIT License，Copyright (c) 2017 Alex Leffelman