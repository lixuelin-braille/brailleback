# 257-遗留 androidTest、内嵌图 OCR 取消、翻译宽度缓存与公式退回原因-2026-12-20

接 docs/255、docs/256 的收尾轮。未提交 git，前序工作区改动全部保留；按约定只跑编译、单元测试、detekt 与 lint，未运行模拟器/真机。

## 一、修复 stale androidTest

- `ExportFormatDialogTest.kt`、`ExportGeometryDialogTest.kt` 的 `ReaderLabels` 补新参数 `find = "查找"`。
- `ExportGeometryDialogTest.kt` 原引用已删除的 `ReaderDialog.ExportGeometry` / `onGeometryPick`，按当前导出弹窗 API 整文件重写为 3 个用例：
  1. 方数弹窗显示「跟随当前 / 固定档 / 自定义」及当前项标注；
  2. 点第 0/1/2 项回报对应下标，点取消回到导出设置；
  3. 导出主弹窗显示「方数：每行 32 方」入口且点击回调下标为 1。
- `:brailleback:compileDebugAndroidTestKotlin` 通过（只编译，未运行仪表测试）。

## 二、阅读器内嵌图 OCR 取消控件接线（04-05 遗留）

- `ReaderDialogs.kt` 新增 `OcrProgressDialog`（进度条 + 当前进度文案 + 取消键，点窗外也走取消）；`ReaderActions.kt` 的 `ReaderDialogActions` 增加 `onOcrCancel`；`BrailleReaderScreen.kt` 新增 `ReaderDialog.OcrProgress` 并分发到弹窗；`BrailleReaderActivity.kt` 接 `onOcrCancel = ::cancelEmbeddedOcr`。
- `ReaderFileLoader.kt`：
  - 识别前弹进度弹窗并重置取消标记，记录识别线程；
  - 调 `EmbeddedImageOcr.run(..., isCancelled = { 取消标记 || isFinishing || isDestroyed }, onProgress = ...)`，进度回主线程刷新弹窗文案并播报；
  - 新增 `cancelEmbeddedOcr()`：置取消标记、关弹窗、中断识别线程、播报「已取消」；
  - 新增 `EmbeddedOcrCancelledException`，`loadBytes` 单独捕获并静默收尾（不弹打开失败、不写缓存）；
  - 结束后仅在弹窗仍是 `OcrProgress` 时关窗。
- 新增双语 `strings_fix257_ocr.xml`（`reader_ocr_progress_title`，取消/已取消复用既有 `ocr_cancel` / `ocr_cancelled`）。
- 取消粒度仍是「当前这一张 OCR 结束后停下」，不强杀正在执行的识别引擎；真机响应延迟待验证。

## 三、OMML 空占位原因细分（05-04 部分完成项）

- `EbookTextExtractor.kt` 新增公开枚举/数据类 `FormulaFallbackReason`（`OMML_CONVERT_FAILED` / `MATHML_ENCODE_FAILED` / `EMPTY_FORMULA`）、`FormulaFallback`、`FormulaConversion`；`Result.Success` 增加 `formulaFallbacks`（默认空表，兼容旧构造）。
- `formulaToBrailleDetailed` 分步捕获：XML 解析/转换异常 → `OMML_CONVERT_FAILED`；空 `<math>` 或编码后空白 → `EMPTY_FORMULA`；MathML 编码异常 → `MATHML_ENCODE_FAILED`；有可见 `<m:t>` 文字退回文字，否则用 `〔公式〕` 占位并记 `placeholder=true`，`detail` 保留底层异常消息。
- `ReaderMathBook.kt` 把 `formulaFallbacks` 透传到题目文档提示，按原因计数拼入 `math_book_formula_fallback`（`%1$d 处 Word 公式退回文字（%2$s）`）；新增双语 `strings_fix257_math.xml`。
- 顺带修复 `WordDocumentParser.replaceMath` 的重复转换：原实现每个正文块都遍历全部公式并调用 `formulaToBraille`，有 B 个块、F 条公式就转换 B×F 次，退回原因也被重复计数。现改为每条公式只转换一次，再按标记替换。

## 四、翻译缓存键纳入排版宽度（02-03 遗留，确认必要后实现）

- 确认必要：结构化文档（`mDocumentLayout != null`）翻译时按当前 `mDisplayCells` 对标题做 `HeadingLayout.layout`，左空方已写入缓存译文；旧键不含宽度，换方数设备重开旧缓存会拿到旧宽度版面。
- `ReaderTranslationCache.kt`：
  - `PIPELINE_VERSION` 升到 `extract-5`；
  - `TranslationCacheKey.build(uri, table, fingerprint, layoutWidth = 0)`，宽度 > 0 追加 `|w=<宽度>`，0 不追加（纯文本/扫描件沿用旧口径）；
  - 读写、完成标记、扫描前缀、清除等对象方法加 `layoutWidth = 0` 尾参；`clear` 按 `0..MAX_LAYOUT_WIDTH` 遍历删除所有宽度变体；新增 `readAnyWidth` 供批量导出查找任意宽度完整缓存。
- `BrailleReaderActivity.kt` 新增 `translationLayoutWidth()`（有结构化文档取 `mDisplayCells`，否则 0）及 `mTranslationLayoutWidth`，翻译菜单判定、读取、写入、扫描完成标记均用当前/本轮固定宽度；`ScannedTranslation.kt` 扫描续翻固定宽度 0；`batch/BatchExportRunner.kt` 改用 `readAnyWidth`。
- 注意：升级 `extract-5` 后旧缓存首次失效，需要重翻一次。

## 五、pdf-ocr 中间 txt 回收（04-06 遗留）

- 新增 `ocr/PdfOcrTempStore.kt`：统一 `cacheDir/ocr/pdf-ocr-<时间戳>.txt` 命名，`prepare` 建目录、撞名顺延、写新件前清掉同目录旧交接件；`cleanup` 只删同前缀/后缀普通文件且不碰 `keepName` 与其他文件，目录不存在返回 0。
- `PdfOcrActivity.openInReader` 改走 `PdfOcrTempStore.prepare`，两个失败 catch 分支先删除刚写的临时 txt 再走原有日志/提示。
- 口径：同一时间只保留当前交接的一份；保留当前件是因为阅读器重试/重读还要按 uri 取它。旧阅读器仍打开时新交接清理旧件的极端并发场景未在真机验证。

## 六、07-07

- 输入法形态设置 UI 按约定继续暂缓，未扩范围。

## 七、测试与检查

新增测试（17 项）：
- `TranslationCacheWidthKeyTest`（3）：宽度键稳定性/区分、`extract-5`、阅读器按宽度读写、清缓存遍历宽度与批量导出 `readAnyWidth` 契约。
- `PdfOcrTempStoreTest`（4）：`prepare` 清旧件保留无关文件与目录、撞名顺延、`cleanup` 保留/全清/目录缺失、`PdfOcrActivity` 接线与失败删件。
- `OmmlFormulaFallbackTest`（7）：正常公式无退回；解析失败有/无可见文字；空公式；编码失败；DOCX 抽取原因列表且按「每条公式一次」计数；阅读器提示接线。
- `ReaderEmbeddedOcrCancelContractTest`（3）：弹窗类型/取消按钮/回调接线、取消判定与异常收尾、双语文案。

验证结果（2026-12-20）：
- 编译：`gradle :brailleback:compileDebugKotlin :client:compileDebugKotlin :service:compileDebugKotlin :brailleback:compileDebugAndroidTestKotlin --console=plain -x verifyNativeLibs` 通过。
- 单元测试：`:brailleback:testDebugUnitTest :service:testDebugUnitTest :addon:braillecommon:testDebugUnitTest :addon:brailleime:testDebugUnitTest` 通过，合计 **2601 项，0 失败 0 错误 1 跳过**（brailleback 2221、service 276、braillecommon 88、brailleime 16；较上一轮 2584 增加 17 项）。
- `detektCheck` 通过（0 问题）。
- `:brailleback:lintDebug` 通过。
- 按约定未跑模拟器/真机，未提交 git。

## 八、仍需真机验证

- 内嵌图 OCR 取消弹窗读屏播报、点取消后当前图识别结束的响应延迟、取消后回到空白状态/重新打开行为。
- 真实 SAF provider 文件持久读权限、导出实际排版与方数切换后的翻译缓存重翻体验。
- 真实 Word 公式样本的退回原因提示、汉字公式无中文服务时的回退文字。
- pdf-ocr 交接件在续认批次与旧阅读器并发打开场景下的实际回收。
- 07-07 输入法形态设置 UI 仍暂缓，待后续排期。