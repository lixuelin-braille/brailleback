# 222 · EPUB / HTML 里的 MathML 通道（2026-12-13）

> `docs/220` §4 挂着的最后一条结构性缺口：抽取器只认 `.docx` 的 OMML，EPUB/XHTML 里的
> `<math>` 被当成标签删掉，只留下平铺的文字内容——分数线变「12」、上下标变「x2」。
> 现在这条通道打通了。

## §1 改了什么

| 输入 | 之前 | 现在 |
|:--|:--|:--|
| HTML/EPUB 里 `<mfrac><mn>1</mn><mn>2</mn></mfrac>` | `12`（标签删掉，内容平铺） | `⠼⠁⠆` |
| `<msup><mi>x</mi><mn>2</mn></msup>+2x+1=0` | `x2+2x+1=0` | `⠰⠭⠌⠆⠀⠖⠼⠃⠰⠭⠀⠖⠼⠁⠀⠶⠼⠚` |
| `<mi>S</mi><mo>=</mo><mi>π</mi><msup><mi>r</mi><mn>2</mn></msup>` | `S=πr2` | `⠠⠎⠀⠶⠨⠏⠰⠗⠌⠆` |
| 不认识的 MathML 结构 | 同上（平铺） | 退回可见文字（`见附件`），不丢内容 |

## §2 具体做法

`EbookTextExtractor.htmlToText` 里加一段，与 DOCX 的 OMML 完全同构：

1. 剥标签之前先用 `HTML_MATH`（`<math …>…</math>`，跨行、忽略大小写）把每段 MathML
   换成私有区占位符 `\uE000{序号}\uE001`；
2. 照旧去注释/脚本/块级标签、解码实体、收行；
3. 最后把占位符换成盲文点位：`MathBraille.encode(mathml)`。失败就 `ANY_TAG` 剥标签
   取可见文字（空的话给「〔公式〕」），与 DOCX 的 `formulaToBraille` 口径一致。

这样一个入口同时覆盖 EPUB（各章 XHTML 都过 `htmlToText`）、单页 HTML、`.xhtml`/`.shtml`。
阅读器那条路也跟着受益：以前 EPUB 里的公式在阅读页是一串平铺字符，现在是点位；
DOCX 早就是这个行为，两边的口径终于一致了。

MathML 里的 `<math xmlns="…">` 不用先处理命名空间：`MathBraille` 的 XML 解析器是
`namespaceAware=false`，标签名就是 `math`/`mfrac`。

## §3 验证

- `EbookTextExtractorTest` 新增 3 例：HTML 里的分数 + 一元二次方程、EPUB（container +
  OPF + 章节 XHTML）里的 `S=πr²`、转不了时保留可见文字（`<mtext>见附件</mtext>`）。
- `:brailleback:testDebugUnitTest` 全绿（共 189 个测试类任务全跑）、`detektCheck`、
  `:brailleback:lintDebug`、`:brailleback:assembleDebug` 通过。
- 模拟器 `emulator-5554` 冒烟：推一份带三段 MathML 的 `.html`，`am start --es document_file`，
  `uiautomator dump` 取正文，实际输出：

| 原文 | 输出 |
|:--|:--|
| `已知 ½ 米，求面积 S` | `⟨已知⟩ ⠼⠁⠆ ⟨米，求面积 S⟩` |
| `x²+2x+1=0` | `⠰⠭⠌⠆⠀⠖⠼⠃⠰⠭⠀⠖⠼⠁⠀⠶⠼⠚` |
| `S=πr²` | `⠠⠎⠀⠶⠨⠏⠰⠗⠌⠆` |

  注：模拟器上汉字仍是 `\uXXXX` 逐字符点位（`docs/221` §3 记过的既有桥接行为，与本轮无关）。

## §4 不做 / 下一步

- MathML 的 `<mtable>`、`<menclose>`、`<mfenced>` 等结构仍按既有编码器能力走，没专门扩。
- 数学页的「导入题目文档」现在四种容器（docx/epub/html/txt）都能带公式，但 **PDF 仍不在列**，
  也没有公式 OCR（用户此前的口径：不做 OCR）。
- 下一步候选：EPUB 目录/章节标题在数学页里的分行（现在章节之间只有空行）；化学式带汉字
  （`溶液`、`稀盐酸`）。
