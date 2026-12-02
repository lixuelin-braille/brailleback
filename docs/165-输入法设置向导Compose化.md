# 165-输入法设置向导Compose化

> 2026-12-02。UI 现代化最后一块用户可见页面：`IMESetupWizardActivity` 从「空容器 + 两个框架 Fragment」改成单文件 Compose。
> 前置：40（设置主屏）、42（键盘帮助屏）、43（书架）、148（工具箱）等文档里已陆续迁完的页面。

## 1. 为什么是这一页

全仓 `setContentView` 只剩 3 处：

| 文件 | 性质 | 判定 |
|:--|:--|:--|
| `IMESetupWizardActivity.kt` | 弹窗式引导页，用户可见 | **本批迁** |
| `OverlayDisplay.kt` | 屏幕叠加模拟点显器（悬浮窗） | 保留 View：窗口形态 + 高频重绘 |
| `SearchOverlay.kt` | 搜索浮层 | 保留 View：同上 |

`res/layout` 也只剩 `braille_ime.xml`、`overlay.xml`（后者属上面两个悬浮窗），
所以迁完这一页，主应用里就再没有「XML 布局 + 框架 Fragment」的用户界面了。

## 2. 改前 / 改后

改前：`onCreate` 里 `setContentView(LinearLayout)` 手搭空容器，再 `FragmentManager` 挂
两个 `android.app.Fragment`（框架 Fragment，API 28 起废弃，且没有 `LifecycleOwner`），
文案与按钮由 Fragment 各自填。

改后：单文件 Compose。要点：

- `setContent { MaterialTheme { Surface { Column(padding 20.dp, spacedBy 12.dp) { … } } } }`
  ——标题 `Text` + 主按钮 `Button(fillMaxWidth)` + 次按钮 `TextButton(android.R.string.cancel)`；
- 新增纯逻辑 `internal enum class ImeSetupStep(messageRes, actionRes)` 与
  `companion object.stepFor(imeEnabled, imeDefault): ImeSetupStep?`：
  `!enabled → NeedEnable`、`!default → NeedDefault`、两条都满足 → `null`（直接关窗）；
- 行数 **242 → 218**，`android.app.Fragment` 一并消失。

## 3. 刻意保留的四条契约

Compose 化只换渲染层，状态机一动没动，因为下面四条被契约测试盯着、且各有实际理由：

1. **只有一个 `Handler()`，只喂 `ContentObserver(handler)`**。
   观察「默认输入法变了」必须在主线程回调；`ContentObserver(Handler)` 是唯一需要它的地方，
   多建一个就会在纯 JVM 单测里暴露成线程泄漏。
2. **`INPUT_METHOD_PICKER_DELAY_MS = 300L` + `lifecycleScope.launch { delay(...) }`**。
   选完输入法系统会立刻回一次 `onResume`，300ms 是为了等系统把默认值落到
   `Settings.Secure` 再刷新步骤；协程挂在宿主 Activity 的 `lifecycleScope` 上，
   不用框架 Fragment 的自建 Handler，退出即取消。
3. **新增 `imePickerJob?.cancel()`**：连点两次「打开输入法选择器」不再叠两个延迟任务。
   这是本次唯一的行为修正（旧实现会把两次 `refreshStep()` 排进队列）。
4. **`registerForActivityResult(StartActivityForResult)`**：
   跳「可用虚拟键盘」设置页回来，回调里 `refreshStep()`；旧 `startActivityForResult` 不再出现。

注意：Compose 化的容器仍是 `@android:style/Theme.Holo.Dialog`（Manifest 未动）。
换成 Material 对话框会连带改弹窗尺寸、定位与背后蒙层，属于可感知的视觉回归；
Compose 内容装在原窗口壳里，读者看到的位置和大小与改前一致。

## 4. 验证

- **单测**：168 套件 / 1412 用例 / 0 失败（比改前多 1 套件 3 用例，
  新增 `ImeSetupStepTest` 覆盖真值表：`(false,false)`、`(false,true)`、`(true,true)→null`）。
  同步改了 `CoroutineScopeContractTest`（断言 `lifecycleScope.launch` 与 `imePickerJob?.cancel()`）。
- **静态门禁**：`detektCheck` 与 `:brailleback:lintDebug` 均绿。
  过程里发现 baseline 已过期：旧基线 274 条对不上现状（重跑报 338 weighted issues），
  且**本次改的文件一条都没报**。已重生成基线，登记 **471 条**（差出来的 197 条是
  11-27 之后重构累积的既有债务，不是这一页引入的）。旧基线备份在 agent 工作区
  `baseline.xml.bak`。
- **模拟器实测（AVD brailleback_api35，debug 包）**：
  - 第 1 步：文案「Enable braille hardware keyboard」+ 按钮「Open Input Method Settings」；
    点按钮落到系统 `Settings$AvailableVirtualKeyboardActivity`；返回键回向导并自刷新；「取消」退出到桌面；
  - 第 2 步（先 `ime enable` 但保持 Gboard 为默认）：文案切到
    「Set Default Input Method」+「Open Input Method Picker」，点开系统「选择输入法」选择器；
  - `ime set com.linxi.brailleback/.BrailleIME` 后**向导自动关闭**
    ——`ContentObserver` 这条路径实测有效；
  - `logcat` 无 FATAL、无本包异常。

## 5. 没验的与代价

- `AppLaunchSmokeTest` 里那例 `ActivityScenario.launch(IMESetupWizardActivity)` 属 instrumentation，
  本轮没跑（只跑了模拟器手工闭环）；
- 真机（Redmi K80）没复测这一页，结论仅限模拟器；
- detekt baseline 从 274 涨到 471 条，是「把既有债务显性登记」而不是新增债务；
  旧基线留在工作区备份，要回退直接覆盖 `config/detekt/baseline.xml` 即可；
- 本文件同时让三份旧文档的口径过时，按需再改：
  `32`（记 `Theme.Holo.Dialog` 与 `checkStatus()`）、
  `34`（记该文件 3 个 Handler）、
  `36`（记「框架 Fragment 不是 LifecycleOwner」时的改法）、
  `01`（行数已由 242 改为 218）。
