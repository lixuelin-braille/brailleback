# 181-通用盲文扩展表 zhcn-cbs-ext（全表标调）

## 为什么是新表，不是改原表

`zhcn-cbs.ctb` 是**与 Google 读屏 Chinese Common Braille 对齐**的那张表，字与点位必须一一对应，不能改。扩展单独成表，而且是**独立完整表**：

```
zhcn-cbs-ext.ctb
  ├─ 原表全部内容（点位、简写、always 多字词规则、标点/数字/公式定义）
  ├─ 7283 个 sign：原样保留点位，每个字补上声调方
  └─ 1010 个新 sign：原表没有的规范字
```

**为什么不用 `include zhcn-cbs.ctb` 再覆盖**：liblouis 里重复定义的 `sign` 是**先定义的赢**（`compileTranslationTable.c` 第 833 行起，遇到已有 definitionRule 只记 debug 日志、不替换），所以 include + 覆盖行做不到覆盖，只会被原表压住。要让每个字都带调，只能把原表内容整段拿过来重写，standalone。

## 全表标调

- 原表 7283 个汉字里，**2590 个原本是省调**，本次补上声调方（阴平 `1`、阳平 `2`、上声 `3`、去声 `23`）。
- **112 个轻声字不标调**（的、了、们、着 这类，Unihan 音无调号），符合「轻声不标」的规则。
- 补的 1010 个新字全部带调。
- 点位本身（声母方 + 韵母方）一个字没动，所以同一个字和原表比对只差最后一方声调。

## 补字的原理

《国家通用盲文方案》是**拼音制**：字 → 读音 → 声母方 + 韵母方 + 声调方。补字不需要新的逐字表，只需要读音。

- 读音来源：Unicode Unihan `kMandarin`（逐字带调拼音），**1206 个缺字 100% 有读音**，其中 20 个多音字取第一读音。
- 声调：一律显式标注，不做省调。

## 结果

| 指标 | 原表 zhcn-cbs | 扩展表 zhcn-cbs-ext |
|---|---|---|
| 汉字数 | 7283 | 8293 |
| 覆盖通用规范汉字表 8105 | 6899（85.1%） | **7909（97.6%）** |
| 缺口 | 1206 | **196** |
| 带调字 | 4729（64.9%） | 8181（98.6%），其余 112 为轻声 |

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

生成物约 32.5k 行，两份表包各 +235 KB。改动 `zhcn-cbs.ctb` 后必须重跑，`--check` 会报「与现有文件不一致」。

`tablelist.xml` 里那条：

```xml
<table id="zhcn-cbs-ext" locale="zh_CN" dots="6" grade="1" fileName="zhcn-cbs-ext.ctb" />
```

显示名来自表头 `#-display-name`（Chinese common braille, 8105 characters, every character toned），与 Google 那条并列；原 `zhcn-cbs` 仍是默认表。

## 验证

- **规则自洽**：拿原表 7283 个已有字回算（字 → 拼音 → 声母韵母），6642 个与表内点位逐方一致（91.2%）；不一致的 486 个基本是**简写**（的=145、你=1345、他=2345、是=156）或 Unihan 首读音与原表取音不同（还 hái/huán、长 zhǎng/cháng、乐 lè/yuè），不是规则错。
- **表包**：`add-tables.ps1 -Mode sync-copies` 502 条目，5,770,250 字节；`-Mode verify` 校验 191 条、缺失 0。
- **单测**：`:service:testDebugUnitTest` 通过。
- `add-tables.ps1 -Mode guard-raw` 仍会报 `temp\tactile-acceptance\walkthrough\apk-inspect\translationtables.zip` 是旧包——历史验收产物，不在 `src/main/res/raw` 里，与本次改动无关。

## 未做

- 没上真机验证点显效果（本机没有能校验表的 liblouis 二进制）。
- 20 个多音字只取首读音，词级消歧还没接（如 剋 kēi/kè、瞭 liào/liǎo）。
- 原表的 `always` 多字词规则原样保留，所以**词**仍然按原表的省调写法输出；变的是单字这一层。
- 逐字带调会让每个字多 0~1 方，长文阅读的方数会比原表略多，是否可接受要真机读一段才知道。
