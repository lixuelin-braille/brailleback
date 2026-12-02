# 66 · 外部参考：Brailix Studio 与 brailix 内核

> 更新时间：2026-12-02（补 §7 中文翻译内核；§1 隐患已成事实）
> 起因：核对电脑端已装的盲文翻译软件，判断哪些能力可以直接借、哪些只能抄设计。
> 关联：[65-产品团队与下一步功能脑暴](./65-产品团队与下一步功能脑暴.md)（N1 体检单 / N3 预检 / N5 校对 / N10 触觉图形）

---

## 1 装的是什么

| 项 | 实际值 |
|:---|:---|
| 软件名 | **Brailix Studio** 0.1.35（win64） |
| 形态 | Python 3.13 + PySide6（Qt6）桌面程序，`.pyd` 打包，`BrailixStudio.exe` 39 MB |
| 安装位置 | `D:\软件\brailleback盲文\.tmp-brailix-analysis\extracted\BrailixStudio\` |
| 快捷方式 | 开始菜单「Brailix Studio 盲文」，**直接指向上面 `.tmp` 里的 exe** |
| 自带文档 | `BrailixStudio 使用说明.txt`（62 KB，最详尽）、`更新日志.txt`（281 KB） |
| 开源内核 | `.tmp-brailix-analysis\brailix-repo`（**Apache-2.0**，`pyproject.toml` + `tests/` + 5 篇 docs + `ARCHITECTURE.md`） |
| 附带依赖 | `jieba`、`pypinyin`、`g2pM`、`hanlp` 相关模型、`latex2mathml`、`lxml`、`PIL`、`numpy`、`resvg_py` |

⚠️ **隐患**：软件本体装在项目仓库的临时分析目录里，快捷方式指过去。`.tmp-*` 在 `.gitignore` 里，且这类目录随时可能被清理——**清一次 `.tmp` 就等于把已装软件打断**。要么把 `extracted\BrailixStudio` 整个挪到 `D:\软件\BrailixStudio` 再改快捷方式，要么把 `BrailixStudio-0.1.35-win64.zip` 单独留档。

另一套在用的：**彗光盲文软件 1.7.11**（`C:\Program Files (x86)\CometLight\EmbosserService`，含 `CLBrailleEditor.exe` 编辑工具与 `print_service.exe` 刻印服务）——这才是能真正驱动刻印机的那一端。

---

## 2 它到底能做什么（按我们关心程度排序）

### 2.1 触觉图形（最值钱，正好对上我们的 N10）

- 入口四选一：**直接写/粘 SVG**、**生成图表**（柱状/折线/数轴/坐标轴/表格，填「每行一条」的表单）、**引一张图片**（PNG/JPG/BMP）、**图元规格**。
- 图片转点阵的可调参数：**模式**（明暗二值 / 灰度 / 边缘）、**明暗分界**（threshold）、**反转凸起**（invert）、**宽高（毫米）**。默认「深色处做成凸起」，适合线条图与带字的图；灰度模式保留层次，供高度调制打印机。
- 极性约定与刻印机一致：**凸起 = 深色**（内部存 raise level 0–255，输出时取 `255 - level`）。
- 导出：触觉图 **BMP（8 位灰度，母版）/ BMP（单色）/ PNG（明眼参考）/ PDF（明眼参考）**；文档级「**导出触觉版面页**」把正文描成真盲文点 + 图排在版面上，出 BMP/PNG/PDF，多页合成一个 PDF。
- 纸张：A4（generic）与美式 Letter，几何一律按毫米、与设备无关。
- 诊断窗格会提醒触觉可读性问题：**两个要素离太近可能摸不出是分开的**、**盲文标签压在图形上点读不出来**。

**这套参数名与语义可以直接照搬**：`path / mode / threshold / invert / width_mm / height_mm`。

### 2.2 翻译与校对

- 规范两套随时切：`cn_current`（现行盲文）、`cn_ncb`（国家通用盲文）；另有 `ja_current`。
- 输入：`.txt/.md/.blx`、`.docx/.docm/.doc`、MusicXML（`.musicxml/.xml/.mxl`）、MIDI、ABC。
- 内容：正文、数学公式（LaTeX）、化学式 `\ce{}`、英语音标 `/kæt/`、乐谱。
- 输出：`unicode`（Unicode 盲文）、`brf`（NABCC 字节）、`cells`（JSON，含点位/角色/**源区间**）、`layout`（排好版）。
- **`proofread_json()`**：每个盲方格带**源文本区间**，供下游高亮、回跳、批量纠正——与我们 `e49bd4e`「per-cell source_span」同构，可以直接对拍。
- 校对闭环：IR 树里双击改拼音、右键「在此切分 / 合并为一词」、诊断窗格「认领/评论/提交/通过」状态机、改写历史可一键恢复。

### 2.3 明确的空白（和我们一样）

- **不直接驱动物理打印机**：只能出 BRF / BMP / PDF，再交给印厂或刻印软件。
- 图片转触觉图「照片这类复杂图需要自己核对，不保证一键完美」。
- 复杂 SVG（渐变/滤镜/裁剪）走「图片设置」会被**栅格化**，图里的文字按图形画、不转盲文；想文字转盲文必须存「文字不转曲线」的 SVG 并贴进源文。

---

## 3 和我们项目的对位

| 我们的编号 | 对应它的能力 | 结论 |
|:---|:---|:---|
| **N10 图片→触觉图形** | `translate_graphic(svg, tactile_profile="generic")` → `bmp/png/pdf/tactile_preview`；`brailix[graphics]` 读位图 | **不自己写栅格化**：要么 PC 侧调它出 BMP，要么把参数与极性照抄进 Kotlin |
| **N3 打印预检** | 「导出触觉版面页」+ 诊断里的间距/压字告警 | 它的告警口径可以当我们预检规则的现成清单 |
| **N1 转译体检单** | 诊断窗格（未覆盖字符、低置信读音、未转的图片） | 校验项基本一致，严重度分级可复用 |
| **N5 逐行对照校对** | `proofread_json()` 的「格↔源区间」 | 我们已有 cell→source 映射，缺的是界面 |
| **N2 真值对语料** | `tests/` 目录 + 三种 run mode（strict/normal/lenient） | `--mode strict` 把首条警告变错误、非零退出——**正好是我们 CI 门禁想要的行为** |
| **N8 版面预设** | `tactile_profile` 命名页面几何（尺寸/分辨率/最小可抬升特征） | 「按 profile 名切纸」的抽象值得抄 |

**关键判断**：它的「翻译层 / IR / 渲染层」三段分离，和 [65 号文档 §2](./65-产品团队与下一步功能脑暴.md) 里 BrailleBlaster 的结论一致。我们现在的 `PageGeometry` + 导出器已经在同一条路上，不必重构。

---

## 4 今天就能跑通的一条链

彗光编辑工具**本身就支持图片转点图**（更新日志原文：「图片和转换的点图增加占用行列数估计，插入的点图水平居中」、「增加图像转点图点间距设置」），并能选 Index 刻印机的纸张类型、自定义纸张尺寸。

于是整条链**没有空白**：

```
手机里的一张图 / 一段文字
   ↓（PC 侧，可选）
Brailix：图片 → 触觉图 BMP（8 位灰度母版）
   ↓
彗光 CLBrailleEditor：打开图片 → 转点图（点间距可调）→ 设定纸张
   ↓
print_service.exe → 刻印机出纸
```

**这说明 N10 的 MVP 可以只做「出 BMP」，把「栅格化到点」交给彗光**——比自己在安卓里实现一遍阈值、重采样、点距映射省掉大半工作量。

---

## 5 三档复用方案（按成本从低到高）

| 档 | 做法 | 成本 | 代价 |
|:---|:---|:---|:---|
| **A 只借参数** | 把 `mode / threshold / invert / width_mm / height_mm` 与「凸起=深色」写进我们 Kotlin 的 `tactile/`，自己实现二值化与重采样 | 小 | 边缘/灰度算法要自己调，效果未必追平 |
| **B PC 侧借内核** | `pip install brailix[graphics]`，脚本把图转 BMP，再喂彗光 | 很小 | 只能在 PC 上做，手机端出不了图 |
| **C 打包进 App** | 把 Python 内核塞进安卓 | **不可行** | CPython + PySide6 打包进 APK 不现实，且许可证要在 App 里保留 NOTICE |

**建议**：先走 B 验证「摸得懂」这条唯一重要的指标，再按 A 把参数落进 Kotlin。C 不做。

### 许可证边界（Apache-2.0）

- 可以改、可以商用、可以闭源分发衍生作品；
- 必须保留 `LICENSE` 与 `NOTICE`，标明改动；
- **不能**使用它的商标名暗示背书。
- 若只「照抄参数语义、自己写实现」，不构成衍生作品，不受这些约束。

---

## 6 待办（进 backlog，不动主链）

1. ~~把 `extracted\BrailixStudio` 迁出 `.tmp`，修快捷方式（防一次性丢失）。~~
   **2026-12-02 结局**：没来得及迁，`.tmp-brailix-analysis` 与安装体已被清理，开始菜单快捷方式指向 `D:\软件\brailleback盲文\.tmp-brailix-analysis\extracted\BrailixStudio\BrailixStudio.exe`（不存在）。源码与 venv 仍在 `D:\软件\brailix-test`（`brailix 0.1.0`、Python 3.13.13），可继续做分析；软件本体需重新下载 zip 才能恢复。
2. 用 `brailix[graphics]` 跑 3 张样图（线条图 / 带字示意图 / 照片轮廓），记录 BMP 母版与彗光转点图的实测效果与点间距取值。
3. 把彗光「图像转点图」的点间距档位抄成我们的 `TactileProfile` 预设表。
4. 用 `--mode strict` 的退出码约定，给我们的导出体检设计 CI 门禁（对应 N2/N4）。
5. ~~docx 侧 OMML → MathML → 数学盲文，把公式接进阅读链路。~~
   **2026-12-02 结局**：已落地，见 [170-docx公式转盲文并嵌入正文](./170-docx公式转盲文并嵌入正文.md)。`OmmlToMathml.kt` 覆盖分数/上下标/根号/定界符/矩阵/方程组/重音/上下限/求和；解析失败退回 `<m:t>` 可见文字，不再静默丢失。

---

## 7 中文翻译内核（2026-12-02 补读）

前一轮只核到「能做什么、输出什么」，这一轮把中文翻译内核读到可复述：源码 `D:\软件\brailix-test\brailix-repo-src\brailix`，实跑用同目录 `venv`（`brailix 0.1.0`）。

### 7.1 路线：自建点表，不走 liblouis

`backend/zh/__init__.py` 是纯拼音驱动：一个字的拼音拆成声母、韵母、声调，分别查 `resources/cn/current/initials.json`、`finals.json`、`tones.json`，按「声母格 → 韵母格 → 声调格」输出。它**没有 liblouis、没有 .ctb/.utb**，和我们的 `zhcn-cbs.ctb + liblouis` 是两条独立实现。

`profiles/cn_ncb.json` 直接复用 `cn/current` 的三张表，国家通用盲文的全部差异只放在一个 `resources/cn/ncb/exceptions.json`（3,347 B）。

### 7.2 NCB 差异写成可测试的策略 + 一张表

`backend/zh/tone/ncb_omission.py` 的判定树：

1. 无声调或轻声（`tone=5`）→ 不标；
2. 边界规则：塞音韵母音节（zhi/chi/shi/ri/zi/ci/si，韵母为空）后接零声母，且在同一连写单位内 → **保调**；
3. 有声母：查该声母的 `omit_tone`，命中则省，`keep_syllables` 例外；
4. 零声母：先查 `keep_syllables`，再查 `omit_syllables`，最后按 `default_omit_tone`。

表里 21 个声母各有省调档（b/d/g/j/x/zh/sh/z/s 省四声，p/m/n/h/q/ch/r/c 省二声，f 省一声，t 例外保 `tou2`，l 保 `le4`，z 保 `zi4`），零声母单列 `wo3/ye3/you3/yi1/er2/o1..o4` 省调、`e*/yi4/er4/wo4/ye4/you4` 保调。

另外两块：

- `char_overrides`：定字简写 8 条——的、么、你、他、她、它、再、问；前六个带「后接零声母改全拼」的边界处理，再/问强制保调。
- `word_overrides`：词级保调只有一条「地道」（首字不保、第二字保）。

这套东西比我们强的地方不在算法，而在**结构**：规则是显式数据 + 可单测的策略对象，出问题能定位到某条规则；我们的省调埋在 liblouis 表里，只能整段对拍。

### 7.3 前端：jieba 分词 + 整句注音

- 分词：`frontend/zh/analyzer`，默认 jieba（可切 char/thulac/hanlp）。
- 注音：`pypinyin` 适配器把整句拼起来一次性 `lazy_pinyin(style=TONE3)`，多音字吃的是句级词组上下文；`auto` 优先 g2pM/g2pW，未装才退 pypinyin。
- 连写：`tokens_to_inline` 每个分词结果建一个 `Word`，词与词之间插一个空方，词内连写。**连写单位就是分词单位，没有独立的成语层**。

### 7.4 实跑结果

句子「他说的地道，重庆银行行长嗯了一声，一针见血。」的分词与读音：

```
他 ta1 | 说 shuo1 | 的 de5 | 地道 di4 dao4
重庆 chong2 qing4 | 银行行长 yin2 hang2 hang2 zhang3
嗯 n2 | 了 le5 | 一声 yi1 sheng1
一针见血 yi1 zhen1 jian4 xie3
```

多音字全对，`嗯` 走 n→en 别名，零警告。

再用 8 个生僻成语测分词：筚路蓝缕、醍醐灌顶、睚眦必报、沆瀣一气、奉为圭臬、暴殄天物、鳞次栉比、管窥蠡测——**全部被 jieba 切成整词，因而整条连写**。这说明它的成语连写实际覆盖不差，但依据是 jieba 词典的概率性分词；我们有 30,219 条成语资产 + 最长匹配（168 号），是确定性的。P0 的结论不变。

### 7.5 结论

| 维度 | Brailix | 我们 |
|:---|:---|:---|
| 点位来源 | 自建拼音→点表 | liblouis `zhcn-cbs.ctb` |
| NCB 省调 | 显式表 + 策略对象 | 埋在表里 |
| 定字简写 | 8 条，带边界处理 | 表内 |
| 成语连写 | jieba 分词，无资产 | 30,219 条 + 最长匹配 |
| 诊断 | `MISSING_PINYIN / MISSING_FINAL / BAD_PINYIN` 分级 + 逐格源区间 | 有源区间，缺同级警告码 |

可借的只有「省调规则显式化 + 警告分级」这套结构，算法不必借；整体翻译质量维持原判：我们略高，它可解释性更好。

### 7.6 公式链路实测（追加，更正一条误判）

**先更正**：`TranslationResult.text` 是纯文本视图，不是盲文。MathBlock 在这个视图里会直接吐出原始 OMML XML，所以只看 `text` 会误判成「公式没转」。真正的输出要看 `render("unicode")`。

同一份 `识别测试_表格公式.docx`，`Pipeline(profile="cn_ncb")` 实跑：

- `x²+2x+1=0` → `⠰⠭⠌⠆⠀⠖⠼⠃⠰⠭⠀⠖⠼⠁⠀⠶⠼⠚`（有数学符号、数字号、等号）；
- `1/2+1/3` → `⠼⠁⠆⠀⠖⠼⠁⠒`；
- `warnings` 为空；表格也同时按行输出（`姓名  年龄  城市` / `张三  18  北京`）。

docx 里的 `m:oMathPara` 走 `input/docx/_blocks.py` → `MathBlock(source="omml")`，再由 `frontend/math/adapters/omml.py`（纯标准库，只依赖 ElementTree）转成 MathML，后端出数学盲文。**这条链路是通的**。

LaTeX 的 `.md` 输入则失败：`MATH_ADAPTER_MISSING` ×2 + `MATH_NO_IR` ×2，因为本 venv 没装 `latex2mathml`（`brailix[latex]` extra）。这是环境缺依赖，不是 OMML 的问题——OMML 适配器不需要任何第三方包。

**对我们的意义**：我们已有 `brailleback/math/MathBraille.kt`，只接 MathML / 受控线性文本（见 69 号）；缺的是 docx 侧「把 `m:oMathPara` 抽出来、转成 MathML」这一层。Brailix 这个 OMML 适配器是纯标准库、Apache-2.0、覆盖分数/上下标/根号/n 元/矩阵/重音等常用结构，可以按 Kotlin 移植（保留 NOTICE），接进现有数学通道，docx 公式就不用再静默丢失。

**2026-12-02 已落地**：没有整份移植 Brailix 适配器，而是按 `MathEncoder` 已支持的标签写了一个更小的 Kotlin 转换器 `math/OmmlToMathml.kt`，覆盖分数、上下标、根号、定界符、矩阵、方程组、重音、上下限与求和；未知结构展开子内容，失败退回 `<m:t>`。接入点与真实 docx 输出见 [170-docx公式转盲文并嵌入正文](./170-docx公式转盲文并嵌入正文.md)。

另外，中西文混排与数字边界（`T恤`、`pH值`、`10页`、`2026年`）我们项目**已经实现**：`BrailleSegmenter.LETTER_HANZI_COMPOUND_ARR` 26 条、数字接汉字补 ⠤、年份例外，`CompoundBoundaryTest` 与 `NumberHanziBoundaryTest` 都有断言，注释里也标了来源。这一项不必再借。
