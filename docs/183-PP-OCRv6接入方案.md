# 183 · 百度 PP-OCRv6 接入方案（拍照即读的实现路径）

> 日期：2026-12-05
> 上游：182 的 P1-1「拍照即读」，本文把它从「用哪个模型」落到「怎么接、多大、风险在哪」
> 口径：所有体积、对齐、下载可达性都是 2026-12-05 本机实测，不是估计

---

## §0 结论先行

走 **PP-OCRv6 + ONNX Runtime for Android**，不走 Paddle-Lite，也不走 ML Kit。

> 2026-12-05 更新：用户拍板换**中间档 small**（检测 9.88 MB、识别 21.16 MB、字典 18708 条），
> APK 实测 145.57 MB（2026-12-05 加界面层后 150.39 MB，见 185）。下方 §0–§8 保留 tiny 档的原始实测数据作为对照与回退依据，换档记录见 §9。

| 项 | 实测值 |
|:---|:---|
| 检测模型 `PP-OCRv6_tiny_det` | **1.70 MB**（onnx） |
| 识别模型 `PP-OCRv6_tiny_rec` | **4.26 MB**（onnx），配置 `inference.yml` 55 KB（含 6,947 行字符表） |
| 推理库 `onnxruntime-android:1.21.1` | AAR **26.65 MB**；arm64 `libonnxruntime.so` 17.08 MB、v7a 12.44 MB |
| 16KB 对齐 | arm64 `LOAD Align = 0x4000` ✅；v7a 的 JNI 壳 `0x1000`（32 位设备是 4KB 页，不触雷） |
| APK 增量（双 ABI） | **约 +30 MB**（模型 5.96 + 原生库 29.7 未压缩） |
| 官方基准（GM1900、5 行） | 全流程 420 ms（检测 348 / 识别 66），冷加载 158 ms |

**一句话：这是目前唯一「离线、中文强、Apache-2.0、arm64 已 16KB 对齐」的组合。代价只有一个——包体积 +30 MB。**

---

## §1 为什么是这三个选择

| 候选 | 实测/事实 | 结论 |
|:---|:---|:---|
| **PP-OCRv6**（百度飞桨，2026-06-11 发布） | tiny/small/medium 三档（1.5M~34.5M 参数）；tiny 检测 Hmean 80.6、识别 73.5；medium 83.2 识别、86.2 检测，超 Qwen3-VL-235B 这类 VLM | **选 tiny**：端侧只有这一档能在手机上跑，medium 光检测模型就 59.4 MB |
| **ONNX Runtime** | 官方 PP-OCRv6 Android Demo（`deploy/ppocr-android`）就是 ORT 1.21.1 实现；阿里云镜像可拉到 AAR；arm64 库 16KB 对齐 | **选它**：官方验证过的路径，不用自己做模型转换 |
| Paddle-Lite | 需要 `.pdmodel → .nb` 的 `paddle_lite_opt`（Windows 没有官方轮子），且要自己重编 JNI 库 | 放弃：多两道转换、多一个自编原生库 |
| ML Kit（182 原方案） | 中文离线包体积未知、要破「零第三方」、模型不透明 | 放弃：PP-OCRv6 是 Apache-2.0 权重 + 明确体积 |
| OpenCV（官方 Demo 依赖） | `com.quickbirdstudios:opencv:4.5.3` 是第三方重打包，体积大、16KB 对齐未知 | **不引**：透视变换与缩放自己写纯 Kotlin，几十行 |

许可证：PaddleOCR 仓库 Apache-2.0，ONNX Runtime MIT，模型权重随仓库发布。与项目现有 LICENSE 同族，可随包分发。

---

## §2 实测清单（可复现）

**模型（BOS，2026-12-05 HTTP 200）**

```
https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/PP-OCRv6_tiny_det_onnx_infer.tar   1.71 MB
https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/PP-OCRv6_tiny_rec_onnx_infer.tar   4.32 MB
```

解压后：`det/inference.onnx` 1.70 MB；`rec/inference.onnx` 4.26 MB + `rec/inference.yml`（`PostProcess: CTCLabelDecode`，`character_dict` 起于第 43 行，共 6,947 行）。

**推理库（阿里云镜像，HTTP 200）**

```
https://maven.aliyun.com/repository/public/com/microsoft/onnxruntime/onnxruntime-android/1.21.1/onnxruntime-android-1.21.1.aar   26.65 MB
```

`jni/` 四 ABI：arm64 17.08 MB、v7a 12.44 MB、x86 20.21 MB、x86_64 20.43 MB（`libonnxruntime4j_jni.so` 另计，0.07~0.10 MB）。
`llvm-readelf -l` 首条 LOAD：arm64 `0x4000`、v7a `0x1000`、x86 `0x1000`、x86_64 `0x4000`。
> v7a/x86 的 `0x1000` 不构成本项目的 16KB 风险：Android 15 的 16KB 页只出现在 64 位设备上，32 位进程仍是 4KB 页。**但这条要在真机上确认一次**（见 §6）。

**官方能力边界（照抄文档，不臆测）**
- 单一模型支持 50 种语言（tiny 49，不含日文），中文/英文/繁体在同一模型内；
- 官方 Demo 参数默认值：`detLimitSideLen=64`、`detLimitType=min`、`detThresh=0.3`、`detBoxThresh=0.6`、`detUnclipRatio=1.5`、`recBatchSize=1`；
- 官方明确：调用前要 `OpenCVUtils.init`，`create()`/`recognize()` 是 suspend。

---

## §3 接入设计

### 3.1 落位

| 内容 | 位置 | 理由 |
|:---|:---|:---|
| 代码 | `brailleback/src/main/java/com/linxi/brailleback/ocr/` | 与 65 号规划的 `ocr/` 包一致；不新建模块，避免 build-logic 与 ABI 过滤的连带改动 |
| 模型 | `brailleback/src/main/assets/ocr/det/inference.onnx`、`ocr/rec/inference.onnx`、`ocr/rec/inference.yml` | 随包离线；不做首次下载（用户可能在无网环境） |
| 依赖 | `gradle/libs.versions.toml` 新增 `onnxruntime = "1.21.1"` + `onnxruntime-android` | 项目有契约测试禁止模块脚本出现版本字面量 |

### 3.2 五段流水线

| 段 | 做什么 | 要点 |
|:---|:---|:---|
| 1 预处理 | 解码 → 缩放到 32 的倍数（长边上限 4000）→ BGR 归一化 `mean=[0.485,0.456,0.406] std=[0.229,0.224,0.225]` | 与 PaddleOCR Python 侧同参，不从 Demo 的 `BGR` 开关臆测 |
| 2 检测推理 | det 模型输出概率图 | 单张图一次，`numThreads=4` |
| 3 DB 后处理 | 二值化（0.3）→ 连通域 → 外接框 → 置信度过滤（0.6）→ unclip(1.5) → 上限 3000 框 | **纯 Kotlin 实现，不引 OpenCV**；这是本方案最大的一块自写代码 |
| 4 识别 | 每个框透视裁切 → 高 48 → rec 推理 → CTC argmax → `character_dict` 解码 → 置信度 | 字符表从 `inference.yml` 解析，**不另建 txt**，避免两份真相 |
| 5 版面重建 | 按 y 聚行（行内按 x）→ 段落切分 | 复用 `PdfTextExtractor` 的段落重建思路，不新写一套 |

### 3.3 生命周期与线程

- **懒加载**：首次进「拍照识字」页才 `OrtEnvironment` + 两个 `OrtSession`；实测冷加载 158 ms 量级，不值得常驻内存。
- **串行**：一个 `Mutex` 管住「一次一张图」，不做并发；识别中再选图直接排队。
- **释放**：页面销毁时 `session.close()`；`OrtEnvironment` 进程级单例，不重复创建。
- **异常**：模型缺失/加载失败给中文原因（`ocr_model_missing` / `ocr_init_failed`），不静默出空文本。

---

## §4 体积与精度取舍（要你拍板的那一档）

| 方案 | 模型 | 原生库 | APK 增量 | 精度 | 判断 |
|:---|:---|:---|:---|:---|:---|
| **A：tiny + 双 ABI**（推荐） | 5.96 MB | 29.7 MB | **约 +30 MB** | 检测 80.6 / 识别 73.5 | 兼容 32 位老机；debug 包 89.4 → 约 119 MB |
| B：tiny + 仅 arm64 | 5.96 MB | 17.2 MB | 约 +23 MB | 同上 | 32 位设备直接装不上（缺 .so 会崩），覆盖面收窄 |
| C：small | 30 MB | 同上 | 约 +54 MB | 检测 84.1 / 识别 81.3 | 精度换体积不划算，且单页耗时翻倍 |

**建议 A。** 依据 155 决策卡「代价预算」：+30 MB 会让 APK 从 89.4 涨到约 119 MB（release 约 84 MB），属于**用户能感知的代价**，但在「拍课本就能读」这个收益面前可以接受；且离线、无网可用，比云端 OCR 更符合盲人用户的实际场景。

---

## §5 落地步骤（每步可独立验收）

| 步 | 内容 | 验收 |
|:--:|:---|:---|
| 1 | 模型入库 + 版本目录加依赖 | `assembleDebug` 通过；APK 增量与 §4 预测差 ≤ 2 MB |
| 2 | `CtcDecoder` + 字符表解析（纯函数） | 单测：空帧、重复帧折叠、`<blank>` 跳过、越界保护；变异各红一例 |
| 3 | `DbPostprocess`（二值化/连通域/框/unclip） | 单测：单框、多框、全黑、全白、贴边；输出框数与面积可断言 |
| 4 | 预处理 + 透视裁切 | 单测：宽高比保持、32 倍数、裁切后 48×W |
| 5 | `OcrPipeline` 串起来 | 模拟器 `brailleback_api35`（x86_64 有 .so）跑一张真实课本页，输出行数与文本长度合理 |
| 6 | 工具箱入口 + 阅读器接入 | 选图 → 识别 → 文本进阅读器 → 走既有翻译链路 |
| 7 | 真机一轮 | K80 上单页 ≤ 1.5 s；20 页课本「摸得懂」≥ 4/5 |

**门禁**：`testDebugUnitTest`（brailleback + service）/ `assembleDebug` / `lintDebug` / 模拟器冒烟，四道全绿才算完成。

---

## §6 风险（先说清，不藏）

1. **DB 后处理是自写代码**：官方 Demo 用 OpenCV 做轮廓与 `minAreaRect`，我们换成纯 Kotlin 的连通域 + 轴对齐最小外接框。代价：倾斜文本的框会略大一点（多含背景），识别前透视裁切能吸收一部分。**验收看 20 页真实课本的「摸得懂」比例，不看单框 IoU。**
2. **预处理参数未在真机标定**：官方 Demo 默认 `detLimitSideLen=64/limitType=min` 与 Python 侧常用 960 不同，我先照 Demo 默认跑，再用 5 页样本对比「行数/漏行」决定是否调。
3. **包体积 +30 MB**：release 走 R8 后约 84 MB，仍是重包；如果后续要压，唯一干净做法是只留 arm64（方案 B）。
4. **多语言**：模型本身支持 50 种语言，但本项目只做中文/英文两档 UI，先不暴露语言选项。
5. **混淆规则**：ORT 的 Java 类被 R8 裁掉会运行时崩，必须按官方 `proguard-rules.pro` 加 keep（release 才暴露，debug 测不出来）。
6. **未验**：真机耗时、16KB 设备加载、倾斜页识别率、竖排/双栏（这轮不做）。

---

## §7 与 182 的关系

182 的 P1-1 原本写「先探针 ML Kit，不过就退回分享文本」。本文把探针提前做完了，结论是：**不用 ML Kit，直接上 PP-OCRv6 tiny + ORT**，体积代价 +30 MB 已量准。182 §3.1 的「期 0 探针」相应作废，改为「§5 的七步」。

「分享文本」兜底仍保留：不装 OCR 的用户、或识别失败的页，仍可用别的 App 识别后分享进来。


---

## §8 落地记录（2026-12-05 当轮已做实，非计划）

这一步不是「准备做」，是已经落进仓库并跑过编译与单测的部分。

### 8.1 已进仓库

| 内容 | 位置 | 实测 |
| --- | --- | --- |
| 检测模型 1.70 MB | `brailleback/src/main/assets/ocr/det/inference.onnx` | 打进 APK 后同尺寸 |
| 识别模型 4.26 MB + 字典 55 KB | `assets/ocr/rec/inference.onnx`、`inference.yml` | 字典 6904 字 |
| ONNX Runtime 1.21.1 | `gradle/libs.versions.toml` + `brailleback/build.gradle` | 解析成功，编译通过 |
| 流水线 7 个 Kotlin 文件 | `com/linxi/brailleback/ocr/` | 编译零错误 |
| 单测 8 条 | `src/test/kotlin/.../ocr/OcrPipelineTest.kt` | 全绿 |

七个文件：`OcrModels`（参数）、`OcrDictionary`（解析 yml 字典）、`OcrPreprocess`（双线性缩放 + 归一化）、`DbPostprocess`（连通域出框）、`CtcDecoder`（贪心解码）、`OcrTextLayout`（分行拼接）、`OcrEngine`（装载两个会话、串起五段）。

### 8.2 体积实测

`assembleDebug` 产物 **120.35 MB**，改动前 89.40 MB，**净增 30.95 MB**：

- `lib/arm64-v8a/libonnxruntime.so` 17.08 MB
- `lib/armeabi-v7a/libonnxruntime.so` 12.44 MB
- 两个模型 + 字典 6.01 MB
- 两个 `libonnxruntime4j_jni.so` 0.12 MB

即 §4 的方案 A（tiny + 双 ABI +30 MB）已经落地。改方案 B 只需在 `abiFilters` 里砍 v7a，一行的事。

### 8.3 两个踩过的坑（写进代码注释了）

1. **检测输出已经是概率，不要套 sigmoid。** 套了以后整张图都 >0.3，连通域变成一个覆盖全图的大框，一个字都识别不出来。表现为「检测框数正常但文本全空」，很容易误判成模型坏了。
2. **归一化必须 0.5/0.5，不能用 ImageNet 均值方差。** 用 ImageNet 那套时检测还能出框，但识别每个时间步全输出 blank，结果恒为空串、置信度 0。检测模型两种都行，识别模型只认 0.5/0.5，所以统一按 0.5/0.5。

### 8.4 PC 侧参考结果（Kotlin 移植的对照基准）

用同一套参数在 PC 上跑一张 900×260 的三行样张（中文大标题 + 中英数混排 + 短中文行）：

- 检测出 3 框，长边被限制到 896、高 256（32 对齐）
- 识别结果逐行全对：`拍照识字测试`（1.00）、`BrailleBack 2026 test 123`（0.97）、`第二行中文内容`（0.94）
- 端到端（含两次推理）：CPU 单线程下数百毫秒量级

Kotlin 侧只要与这三行结果一致，就说明预处理、后处理、解码三处都对齐了。

### 8.5 还差什么

- **入口 Activity 未写**：现在只有引擎，没有任何界面能调起它。要拍板入口放哪（阅读器菜单 / 工具箱按钮 / 独立入口）。
- **真机未跑**：`adb devices` 为空，三台设备都没连；而且现有 APK 只打 arm64+v7a，x86 模拟器装不上，验证只能在真机。
- **R8 keep 未加**：release 混淆后才暴露，debug 测不出。
- **倾斜实测未做**：轴对齐框的代价要在 20 页真实课本上看「漏行率」。

---

## §9 换档记录：tiny → small（2026-12-05）

### 9.1 为什么换

§4 的取舍是「tiny 已经够用」。用户看过三档对比后拍板要精度，换中间档 small：检测 Hmean 84.1、识别 81.3（tiny 是 80.6 / 73.5）。代价是体积与耗时。

### 9.2 换的是什么（只换三个文件，代码零改动）

| 文件 | tiny | small | 变化 |
|:---|:---|:---|:---|
| `assets/ocr/det/inference.onnx` | 1,780,590 B（1.70 MB） | 9,880,512 B（9.88 MB） | +8.18 MB |
| `assets/ocr/rec/inference.onnx` | 4,462,639 B（4.26 MB） | 21,159,378 B（21.16 MB） | +16.90 MB |
| `assets/ocr/rec/inference.yml` | 55,571 B（字典 6904 条） | 150,579 B（字典 **18708 条**） | +95 KB |
| 合计 | 6.01 MB | 29.75 MB | +23.74 MB |

模型输出类别数：tiny 6906 → small **18710**（18708 + 空格 + blank）。代码里没有硬编码类别数，`OcrDictionary` 的表长直接决定映射，越界那一类按空格处理。

**模型不入库**：单个 onnx 9–21 MB，超过 `tools/hooks` 的 8 MiB 阈值（规则见 docs/179）。改成按需拉取：

```
powershell -ExecutionPolicy Bypass -File tools\fetch-ocr-models.ps1            # 默认 small
powershell -ExecutionPolicy Bypass -File tools\fetch-ocr-models.ps1 -Tier tiny  # 回退 tiny
```

`.gitignore` 已忽略 `brailleback/src/main/assets/ocr/`；`preBuild` 挂了 `checkOcrAssets`，资产缺失时直接报错并给出上面这条命令，不会拖到运行时才崩。

下载源（HTTP 200 可复现）：

```
https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/PP-OCRv6_small_det_onnx_infer.tar   9.89 MB
https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/PP-OCRv6_small_rec_onnx_infer.tar  21.32 MB
```

### 9.3 体积实测

`assembleDebug` 产物 **145.57 MB**，换档前 120.35 MB，**净增 25.22 MB**（模型 +23.74 MB，其余是压缩差与 dex 微动）。APK 内三条：

- `assets/ocr/det/inference.onnx` 9,880,512 B（压缩后 7,754,239）
- `assets/ocr/rec/inference.onnx` 21,159,378 B（压缩后 18,694,613）
- `assets/ocr/rec/inference.yml` 150,579 B（压缩后 49,414）

要压回 32 位机器的覆盖：`abiFilters` 砍 v7a 可再省约 12.4 MB，代价是 32 位机装不上。

### 9.4 新踩的一个坑：全角空格被吃掉

small 的字符表第 **1749 项**是一个全角空格（U+3000），写法是 `  - 　`。

`OcrDictionary` 原来用 `substring(2).trim()`：Kotlin 的 `trim()` 按 `Char.isWhitespace` 判空白，U+3000 也算空白，那一项被去成空串 —— 模型把这一类判出来时输出空，正文里会缺字，而且不报错。

修法：只去半角空白，`trim(' ', '\t')`；`trimStart()` 同样换成 `trimStart(' ', '\t')`。加了一条回归测试 `dictionaryKeepsFullWidthSpaceEntry`（`OcrPipelineTest` 从 8 条到 9 条）。

### 9.5 PC 侧参考结果（small）

同一张 900×270 三行样张、同一套参数（长边 960 / 短边 64 / 32 对齐 / 0.5/0.5 / 阈值 0.3）：

- 检测输出 `288×928`，`max=1.000`，`>0.3` 的像素占 9.15%
- 逐行识别全对：`拍照识字测试`（1.000）、`BrailleBack 2026 test 123`（**0.570**）、`第二行中文内容`（0.995）

对照 tiny 的 8.4：中文两行置信度更高，中英数混排行从 0.97 掉到 0.57 —— 这一行是小字号 + 数字混排，属 small 的短板区间，真机验收时重点看这类画面。

### 9.6 还差什么

- **真机未跑**：`adb devices` 为空。small 的耗时比 tiny 长（参数量约 5 倍），单页端到端预计从数百毫秒升到 1–2 秒，必须在真机上量。
- **入口 Activity**：2026-12-05 已补，见 [185-拍照识字图片入口](./185-拍照识字图片入口-2026-12-05.md)（工具箱第四项 + 拍照/相册 + 外部分享图片）。
- **R8 keep 仍未加**。
- **回退方式**：跑 `tools\fetch-ocr-models.ps1 -Tier tiny` 换回最低档，代码不用动；本机 `%TEMP%\ocrv6small\tiny-backup` 另有一份旧文件可直接覆盖。
