# 170-docx 公式转盲文并嵌入正文

日期：2026-12-02
上游：[169-docx表格按行还原](./169-docx表格按行还原.md)、[69-数学盲文通道](./69-数学盲文通道-方案对比与交付说明.md)、[66-外部参考-BrailixStudio与brailix内核](./66-外部参考-BrailixStudio与brailix内核.md) §7.6

## 1. 问题

169 号修完表格后，docx 里还剩一类**静默丢失**：公式。

`EbookTextExtractor.wordXmlToText` 只收 `<w:t>`、`<w:br>`、`<w:tab>`、段落与表格标记；Word 公式的正文在 `<m:t>` 里，完全不在采集范围。结果是一段包含公式的 docx，公式位置什么都没有，用户既听不到“这里有公式”，也听不到公式内容。

这不是彗光那种“会员能力未开通”，而是我们自己的提取器漏了一类节点。

## 2. 路线

不改阅读器，也不做 text/math 分段模型：`ReaderFileLoader` 只接收一个 `String`，改成分段要动阅读、导出、书签整条链路，风险远大于收益。

利用一个已确认的事实：`TranslatorService` 会把 U+2800–U+28FF 的 Unicode 盲文点阵**原样放行**（`isBrailleCellChar`）。所以：

```
OMML 片段
  → OmmlToMathml.convert      （纯 Kotlin，标准库 DOM）
  → MathML
  → MathBraille.encode        （既有数学通道，6 点）
  → Unicode 盲文串
  → 占位符替换回正文
  → 翻译链路原样透传
```

具体到 `wordXmlToText`：

1. 先用 `MATH_ELEMENT` 把 `<m:oMathPara>…</m:oMathPara>`（优先）或 `<m:oMath>…</m:oMath>` 整段抠出来，按序存进 `mathFragments`；
2. 原位置换成一个 `<w:r><w:t>` 包着的私有区占位符 `\uE000序号\uE001`，让原有分词/段落/表格逻辑照常跑；
3. 文本组装完，逐个把占位符替换成 `" " + 盲文 + " "`；
4. 行尾空格再收一次，避免公式前后留下尾随空格。

为什么用私有区占位符：正文不会出现 U+E000/U+E001；ASCII 占位符可能被正文搜索、分词或用户内容撞上。

## 3. OMML → MathML 覆盖范围

`OmmlToMathml` 只转 `MathEncoder` 已支持的标签，未知结构**展开子内容**，不抛异常、不丢字：

| OMML | MathML | 说明 |
|:---|:---|:---|
| `oMathPara` / `oMath` | `mrow` | 多公式按顺序拼 |
| `r` / `m:t` | `mi` / `mn` / `mo` / `mtext` | 按字符类切：字母、数字、运算符、其他 |
| `f` | `mfrac` | 分子 / 分母 |
| `sSup` / `sSub` / `sSubSup` | `msup` / `msub` / `msubsup` | 上下标 |
| `rad` | `mroot` / `msqrt` | 有次数且未 `degHide` 才用 `mroot` |
| `d` | `mrow` + `mo` | 取 `begChr` / `endChr`，`.` 表示空定界符 |
| `m` | `mtable` / `mtr` / `mtd` | Word 矩阵 |
| `eqArr` | `mtable` | 每行一个 `mtd` |
| `acc` / `bar` / `groupChr` | `mover` / `munder` | 重音、上/下划线、上/下括号 |
| `limLow` / `limUpp` | `munder` / `mover` | 极限 |
| `func` | `mrow` | 函数名 + 参数 |
| `nary` | `munder` / `mover` / `munderover` | 求和/积分，取 `naryPr/chr`，默认 `∑` |
| `box` / `borderBox` / `phant` | 子内容 | 纯包装 |

命名空间处理：Word 通常只在 `document.xml` 根上声明 `xmlns:m`，单独抠出的片段可能没有声明。转换前统一包一层 `<ommlRoot xmlns:m=… xmlns:w=…>`，并补常见 OOXML 前缀；片段自带的声明优先，重复声明不影响解析。

安全：docx 是不可信输入，解析器禁用 DOCTYPE 与外部实体（`disallow-doctype-decl`、external-general/parameter-entities），部分实现不支持这些特性时 `runCatching` 忽略，不影响正常公式。

## 4. 失败兜底

两层：

1. `OmmlToMathml.convert` 解析失败（命名空间残缺、非法 XML）→ 提取 `<m:t>` 可见文字；
2. `MathBraille.encode` 抛异常（遇到表里没有的符号、中文 `mtext` 无 provider）→ 同样退回 `<m:t>` 文字；
3. 两者都空 → `〔公式〕`。

原则：**宁可在公式位置读出“x+1”这样的线性文字，也不静默留空**。

## 5. 验证

### 5.1 单测

`EbookTextExtractorTest` 新增 2 例：

- `docx 公式转成盲文并接在正文里`：上标 `x²+2x+1=0` 断言
  `⠰⠭⠌⠆⠀⠖⠼⠃⠰⠭⠀⠖⠼⠁⠀⠶⠼⠚`；两个 OMML 分数断言
  `⠼⠁⠆⠀⠖⠼⠁⠒`；公式前后正文不丢。
- `docx 遇到不支持的公式结构仍保留可见文字`：`nary`（本轮已按上下限转）断言输出非空且含求和内容。

`OmmlToMathmlTest` 新增 3 例：`rad` → `mroot`、矩阵 → `mtable/mtr/mtd`、求和 → `munderover` + `∑`。

### 5.2 真实 docx

用 agent 工作区的 `识别测试_表格公式.docx`（python-docx 生成，3×3 表 + `x²+2x+1=0` + `1/2+1/3`，OMML 声明写在元素上）跑 `EbookTextExtractor.extract`，实际输出：

```
识别测试：表格与公式
一、表格识别：下表中每行是一名学生。
姓名  年龄  城市
张三  18  北京
李四  20  上海
二、公式识别：下面是一元二次方程。
 ⠰⠭⠌⠆⠀⠖⠼⠃⠰⠭⠀⠖⠼⠁⠀⠶⠼⠚
三、行内公式：分数二分之一加三分之一。
计算结果： ⠼⠁⠆⠀⠖⠼⠁⠒
```

表格按行、公式出盲文，与 Brailix 的实测点位一致。探针测试只用于本轮核对，跑完已删除，仓库不加外部路径依赖。

### 5.3 门禁

```
gradle :brailleback:testDebugUnitTest --tests "com.linxi.brailleback.EbookTextExtractorTest"
gradle :brailleback:testDebugUnitTest --tests "com.linxi.brailleback.math.OmmlToMathmlTest"
```

两轮均 BUILD SUCCESSFUL。随后跑全量 `:brailleback:testDebugUnitTest`：169 套件 / **1,435** 用例，0 失败、1 跳过；`detektCheck` 通过（转换器首版 `when` 复杂度 63 被 detekt 拦下，已拆成分派 + 结构函数后复跑通过）。

## 6. 没做与遗留

1. **中文 `mtext`**：数学通道的 `ChineseBrailleProvider` 在提取阶段拿不到 translator，含中文的公式会走 `MathBraille` 失败 → 退回可见文字。要出中文盲文，需要把 provider 注入提取器或改成延后编码，属下一步。
2. **未知符号**：`MathEncoder` 表里没有的运算符（部分积分号、特殊关系符）会让整条公式回退为线性文字；目前优先保证不丢，不保证点位。
3. **公式编号**：`oMathPara` 右侧的 `#(1)` 在 Word 里是独立文本，本轮未做右对齐或编号拼接。
4. **预置上下标**（`sPre`）、`phant` 的间距语义、`eqArr` 的对齐点未做；矩阵只按 `mr/e` 摊平，不保留列宽。
5. **未上真机**：只有 JVM 单测与真实 docx 的 JVM 提取，未装 APK 在 TalkBack/点显器上读这份文档。
6. **性能**：每条公式新建一次 `DocumentBuilderFactory`；一本几百条公式的书会多几十毫秒，暂未做工厂复用。
