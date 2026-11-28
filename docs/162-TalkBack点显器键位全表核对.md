# 162-TalkBack 点显器键位全表核对

日期：2026-11-28

## 起因

用户贴出 TalkBack 中文版点显器键位全表（切换键盘 / 移动光标 / 选择 / 编辑 / 基本 /
自动滚动 / 窗口 / 页面上的位置 / 朗读控件，共 35 条），问「这些功能有没有」。

上一轮（160 号）只核了 7 条，判断方式有错，所以这一轮先把**链路**摸清，再逐条对。

## 一、三层链路（实测）

```
设备按键
  → brltty 键表（service/tables/keytables/）
  → BrlttyWrapper.c 的 unifiedCommands（CUSTOM_KEY + n）
  → Java 侧 BrailleInputEvent.CMD_*（135 等常量）
  → brailleback / service 里的消费者
```

**关键事实：键表不用命令名绑定，用数字索引。**

`android-chords.kti` 里：

```
assignDefault chord Space     # {chord} 就是空格条
assign chord1 Dot1 … chord8 Dot8
include android-chords-google.kti
```

`android-chords-google.kti`（271 行）里：

```
# Next item
bind \{chord4}+\{chord8} KEY_FUNCTION+100
# Previous character
bind \{chord}+\{chord3} KEY_FUNCTION+132
# Copy
bind \{chord}+\{chord1}+\{chord4}+\{chord8} KEY_FUNCTION+148
```

`KEY_FUNCTION+100` 就是 `CUSTOM_KEY+0`，经 `unifiedCommands` 变成 `CMD_NAV_ITEM_NEXT`。

实测解析结果：**键位 122 条，全部能在 `unifiedCommands`（123 条）里找到映射**，
没有一条悬空。

**只有 4 张设备表 include 这张键位**：`hid/HID.ktb`、`bm/rb.ktb`、`sk/ntk.ktb`、
`sk/ntk-upstream.ktb.txt`（全库 136 张设备表）。HID 表覆盖蓝牙 HID 接法的多数设备；
其他设备各有自己的键位，同一组合在不同设备上可能是别的意思。

`keytables.zip` 已打包 `android-chords.kti` / `android-chords-google.kti` / `hid/HID.ktb`，
所以运行时是能加载到的。

## 二、另一半：Java 侧有没有人接

`BrailleInputEvent` 里有 **140 个 `CMD_*` 常量**（从 TalkBack 移植），实测：

| | 数量 |
|---|---|
| 有消费者（`brailleback` 或 `service` 主源码里有分支） | **33** |
| 零消费者（只有定义，按下去落到「未知命令」） | **107** |

所以「键表绑了」不等于「功能能用」。缺消费者时用户听到的是一声耳标，什么也不会发生。

## 三、35 条逐项对照

「键表」= `android-chords-google.kti` 有没有这条绑定；「消费者」= Java 侧有没有人接。

### 切换键盘（1/1 缺）

| 功能 | 键位 | 键表 | 消费者 |
|---|---|---|---|
| 切换到下一个键盘 | space+1,3,8 | ✅ `+158` → `CMD_NEXT_INPUT_METHOD` | ❌ |

注：`BrailleIME.switchAwayFromThisIme()` 本身是实现的，但只由**触屏点击**触发
（`BrailleIME.kt:339/341`），没接到这条命令上。

### 移动光标（2/6 可用）

| 功能 | 键位 | 键表 | 消费者 |
|---|---|---|---|
| 移到上一行 | space+1+7+8 | ✅ `+103` → `CMD_NAV_LINE_PREVIOUS` | ✅ |
| 移到下一行 | space+4+7+8 | ✅ `+102` → `CMD_NAV_LINE_NEXT` | ✅ |
| 移到上一个字符 | space+3 | ✅ `+132` → `CMD_NAV_CHARACTER_PREVIOUS` | ❌ |
| 移到下一个字符 | space+6 | ✅ `+133` → `CMD_NAV_CHARACTER_NEXT` | ❌ |
| 移到上一个字词 | space+2 | ✅ `+134` → `CMD_NAV_WORD_PREVIOUS` | ❌ |
| 移到下一个字词 | space+5 | ✅ `+135` → `CMD_NAV_WORD_NEXT` | ❌ |

两处口径差异：

1. **行键位与用户清单不同**：清单写「上一行 space+1 / 下一行 space+4」，键表是
   `space+1+7+8` / `space+4+7+8`。`space+1`、`space+4` 单独按没有绑定。
2. **编辑框里「行」实际是「段」**：`IMENavigationMode` 把 `CMD_NAV_LINE_PREVIOUS`
   映射为 `MOVEMENT_GRANULARITY_PARAGRAPH`（源码注释写明「无法得知行范围」）。
   而 `CMD_NAV_ITEM_PREVIOUS/NEXT`（点 1+7 / 点 4+8）在编辑框里是**字符**粒度——
   所以「按点 1、7 移一个字符」这个效果反而已经在。

### 选择（0/7 可用）

| 功能 | 键位 | 键表 | 消费者 |
|---|---|---|---|
| 全选 | space+1,2,3,4,5,6,8 | ✅ `+150` → `CMD_SELECTION_SELECT_ALL` | ❌ |
| 选到开头 | space+1,2,3,7,8 | ✅ `+159` → `CMD_SELECTION_SELECT_CURRENT_TO_START` | ❌ |
| 选到末尾 | space+4,5,6,7,8 | ✅ `+160` → `..._TO_END` | ❌ |
| 选择上一个字符 | space+3,8 | ✅ `+151` → `CMD_SELECT_PREVIOUS_CHARACTER` | ❌ |
| 选择下一个字符 | space+6,8 | ✅ `+152` → `CMD_SELECT_NEXT_CHARACTER` | ❌ |
| 选择上一个字词 | space+2,8 | ✅ `+153` → `CMD_SELECT_PREVIOUS_WORD` | ❌ |
| 选择下一个字词 | space+5,8 | ✅ `+154` → `CMD_SELECT_NEXT_WORD` | ❌ |

### 编辑（2/6 可用）

| 功能 | 键位 | 键表 | 消费者 |
|---|---|---|---|
| 删除 | 点 7 | ✅ `+129` → `CMD_KEY_DEL` | ✅（六点表 DOT7 → DELETE） |
| 编辑时回车 | 点 8 | ✅ `+130` → `CMD_KEY_ENTER` | ✅（语义是「上屏并回车」） |
| 复制文本 | space+1,4,8 | ✅ `+148` → `CMD_SELECTION_COPY` | ❌ |
| 剪切文本 | space+1,3,4,6,8 | ✅ `+147` → `CMD_SELECTION_CUT` | ❌ |
| 粘贴 | space+1,2,3,6,8 | ✅ `+149` → `CMD_SELECTION_PASTE` | ❌ |
| 删除一个字词 | space+2,7 | ✅ `+138` → `CMD_DEL_WORD` | ❌ |

注：清单标「点 8 已停用」，本项目**没有停用**——点 8 是上屏并回车（160 号刚给阅读态
补了「无输入框时激活当前项」的兜底）。

### 基本（4/6 可用）

| 功能 | 键位 | 键表 | 消费者 |
|---|---|---|---|
| 上一项 | 点 1,7 | ✅ `+101` → `CMD_NAV_ITEM_PREVIOUS` | ✅ |
| 下一项 | 点 4,8 | ✅ `+100` → `CMD_NAV_ITEM_NEXT` | ✅ |
| 向后滚动 | 点 2,4,6,7 | ✅ `+105` → `CMD_SCROLL_BACKWARD` | ✅ |
| 向前滚动 | 点 1,3,5,8 | ✅ `+104` → `CMD_SCROLL_FORWARD` | ✅ |
| 导航焦点后移/调节控件 | 点 3,7 | ✅ `+142` → `..._BACKWARD` | ❌ |
| 导航焦点前移/调节控件 | 点 6,8 | ✅ `+143` → `..._FORWARD` | ❌ |

### 自动滚动（0/3）

| 功能 | 键位 | 键表 | 消费者 |
|---|---|---|---|
| 开关自动滚动 | space+1,2,4,5,6 | ✅ `+156` → `CMD_TOGGLE_AUTO_SCROLL` | ❌ |
| 增加显示时长 | 点 4 | ❌ **无绑定** | ❌ |
| 减少显示时长 | 点 1 | ❌ **无绑定** | ❌ |

注：项目里的 `autoScrollItem()` 是**滚动跟随焦点**（被动），不是 TalkBack 的
「自动滚动播报 + 可调停留时长」，两者不是同一件事。

### 窗口 / 页面位置 / 朗读控件（2/6）

| 功能 | 键位 | 键表 | 消费者 |
|---|---|---|---|
| 上一个窗口 | 点 2,4,5,6,7 | ✅ `+136` → `CMD_NAV_WINDOW_PREVIOUS` | ❌ |
| 下一个窗口 | 点 2,4,5,6,8 | ✅ `+137` → `CMD_NAV_WINDOW_NEXT` | ❌ |
| 页面顶部/文本开头 | space+1,2,3 | ✅ `+106` → `CMD_NAV_TOP` | ✅ |
| 页面底部/文本末尾 | space+4,5,6 | ✅ `+107` → `CMD_NAV_BOTTOM` | ✅ |
| 上一个朗读控件 | 点 2,3,7,8 | ✅ `+140` → `CMD_PREVIOUS_READING_CONTROL` | ❌ |
| 下一个朗读控件 | 点 5,6,7,8 | ✅ `+141` → `CMD_NEXT_READING_CONTROL` | ❌ |

## 四、汇总

| | 条数 |
|---|---|
| 键表有绑定 | 33 / 35（「增加/减少显示时长」两条没有） |
| **键表有 + Java 有消费者（真能用）** | **10 / 35** |
| 键表有、Java 零消费者（按下去一声耳标） | 23 / 35 |
| 键表也没有 | 2 / 35 |

真能用的 10 条：上一行、下一行、删除、编辑时回车、上一项、下一项、向后滚动、
向前滚动、页面顶部、页面底部。

再加两条用户上一轮问过、本轮确认可用的：`space+8` 长按当前项（`+145`）、
`space+1,3,4,5,7,8` 消息历史（`+161`，消费者是 411ba0c 刚补的）。

## 五、两条更正（对 160 / 161 号）

| 原结论 | 实际 | 错因 |
|---|---|---|
| 160 号：「space+8 未接线，chord 到不了 `BrailleInputPolicy`」 | 键表 `+145` → `CUSTOM_KEY+45` = `CMD_LONG_PRESS_CURRENT`，**链路完整** | 点位层 `mask > 0xFF` 判 LEGACY 只管「点位当盲文输入」那条路，与 brltty 键绑定无关 |
| 161 号：「键表 0 处 bind，没有任何设备会发出它」 | `+161` → `CUSTOM_KEY+61` = 135，**一直是绑好的**，缺的只是消费者 | 按命令名 grep 键表，而键表写的是 `KEY_FUNCTION+161` 数字 |

**方法论教训**：凡统计「键表覆盖率 / 这个键能不能按出来」，必须解析
`KEY_FUNCTION+n` → `CUSTOM_KEY+n-100` → `CMD_*` 的数字链，不能按命令名搜索。
按名字搜必然得到「一条都没有」的假阴。

## 六、如果要补，优先级建议

按「一条命令 = 一个分支」的成本估，缺的 22 条里价值差别很大：

| 优先级 | 项 | 理由 |
|---|---|---|
| **P0** | 复制 / 剪切 / 粘贴 / 全选（4 条） | 编辑框里的高频操作，现在完全做不了；`AccessibilityNodeInfo` 的 `ACTION_COPY/CUT/PASTE` 都是现成的 |
| **P1** | 字符 / 字词移动（4 条） | 编辑器里逐字定位是刚需；`MOVEMENT_GRANULARITY_WORD` 平台支持 |
| **P1** | 切换到下一个键盘（1 条） | `switchAwayFromThisIme()` 已实现，只差接一条命令 |
| **P2** | 选字 / 选词 / 选到开头末尾（6 条） | 依赖上面两条的粒度能力，宜一起做 |
| **P2** | 朗读控件上/下（2 条） | 只在特定页面有用 |
| **P3** | 窗口上/下、自动滚动开关、显示时长 | 单窗口环境下几乎无用；自动滚动是另一套机制，不是加分支能解决的 |

## 七、补齐后的现状（见 163 号）

本文第三、四节是**核对当时**的快照。随后 163 号把「选择 7 条 + 复制/剪切/粘贴 3 条 +
按字符/字词移动光标 4 条 + 切换键盘 1 条」接上了，共 15 条。

| | 本文核对时 | 163 号之后 |
|---|---|---|
| 真能用 | 10 / 35 | **25 / 35** |
| 键表有绑定但 Java 没人接 | 23 / 35 | 8 / 35 |
| 键表也没绑 | 2 / 35 | 2 / 35 |

仍缺的 10 条：删除一个字词、导航焦点前移 / 后移（调控件）、自动滚动开关、
上 / 下一个窗口、上 / 下一个朗读控件，以及键表就没绑的「增加 / 减少显示时长」。
