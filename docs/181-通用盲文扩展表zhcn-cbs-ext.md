# 181-通用盲文扩展表 zhcn-cbs-ext

## 为什么是新表，不是改原表

`zhcn-cbs.ctb` 是**与 Google 读屏 Chinese Common Braille 对齐**的那张表，字与点位必须一一对应，不能往里塞字。扩展单独成表：

```
zhcn-cbs-ext.ctb
  └─ include zhcn-cbs.ctb        # 原表全部字 + 简写 + 多音节词规则原样继承
  └─ sign \xXXXX ...             # 只追加原表没有的字
```

好处是同一个字在两表里点位天然一致（都来自同一套声母/韵母/声调规则），不会出现「A 表这么打、B 表那么打」的分叉。

## 补字的原理

《国家通用盲文方案》是**拼音制**：字 → 读音 → 声母方 + 韵母方 + 声调方。所以补 1206 个缺字不需要新的逐字表，只需要读音。

- 读音来源：Unicode Unihan `kMandarin`（逐字带调拼音），**1206 个缺字 100% 有读音**，其中 20 个是多音字，取第一读音。
- 声调：一律显式标注，阴平 `1`、阳平 `2`、上声 `3`、去声 `23`，轻声不标。原表对常用字有省调（64.9% 带调），新补的字全是生僻字，不做省调更稳。

## 结果

| 指标 | 原表 zhcn-cbs | 扩展表 zhcn-cbs-ext |
|---|---|---|
| 汉字数 | 7191 | 8201 |
| 覆盖通用规范汉字表 8105 | 6899（85.1%） | **7909（97.6%）** |
| 缺口 | 1206 | **196** |

剩的 196 个全是扩展 B 区及以后（U+10000 以上），例如 𫶇、𬇕、𬘫、𬭚。

## 为什么这 196 个没写进去

本仓 liblouis 是 **16 位 widechar** 构建（`config.h` 里 `WIDECHARS_ARE_UCS4` 未开）：

- `sign \xXXXX` 的 `\x` 在 `compileTranslationTable.c` 里**只吃 4 位十六进制**（`hexValue(file, &token->chars[in + 1], 4)`）；
- 5 位的 `\yhhhhh` 会直接 `compileError("liblouis has not been compiled for 32-bit Unicode")`。

也就是说这批字当前引擎根本表示不了，写进表也是编译失败。要覆盖它们，得先把 liblouis 改成 UCS4 构建，再放开 `tools/gen_cbs_ext.py` 里的 `ORD_LIMIT`。

## 生成与维护

```powershell
python tools\gen_cbs_ext.py            # 生成（首次会下载 Unihan.zip 到 TEMP）
python tools\gen_cbs_ext.py --check    # 只比对，不写盘；CI 可用
.\tools\table-list\add-tables.ps1 -Mode sync-copies    # 重打包两份 translationtables.zip
```

`tablelist.xml` 新增一条：

```xml
<table id="zhcn-cbs-ext" locale="zh_CN" dots="6" grade="1" fileName="zhcn-cbs-ext.ctb" />
```

显示名来自表头 `#-display-name`，与 Google 那条并列，原 `zhcn-cbs` 仍是默认表。

## 验证

- **规则自洽**：拿原表 7191 个已有字回算（字 → 拼音 → 声母韵母），6642 个与表内点位逐方一致（91.2%）；不一致的 486 个基本是**简写**（的=145、你=1345、他=2345、是=156）或 Unihan 首读音与原表取音不同（还 hái/huán、长 zhǎng/cháng、乐 lè/yuè），不是规则错。
- **表包**：`add-tables.ps1 -Mode sync-copies` 打包 502 条目（+1），`-Mode verify` 校验 191 条、缺失 0。
- **单测**：`:service:testDebugUnitTest` 通过。
- `add-tables.ps1 -Mode guard-raw` 会报 `temp\tactile-acceptance\walkthrough\apk-inspect\translationtables.zip` 是旧包——那是历史验收产物，不在 `src/main/res/raw` 里，与本次改动无关。

## 未做

- 没上真机验证点显效果（本机无 16 位以上支持的表，也没有 lou_checktable）。
- 20 个多音字只取首读音，词级消歧还没接（如 剋 kēi/kè、瞭 liào/liǎo）。
- 没做省调策略：新补字一律带调，与常用字的省调风格不同，读起来会多 1~2 方。
