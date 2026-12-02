#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""生成 service/src/main/assets/idioms.txt —— 成语连写表（3 字与 4~9 字）。

为什么需要这张表：捷巴（jieba）词典的 i（成语）标签有 22,192 条四字条目，
其中混着「一切顺利」「继续发扬」「始终认为」这类短语——它们的两半都是常用
双字词，按 GF 0019 12.2.3 该 2+2 分写。靠标签会把它们一并连写，等于用一个
新错误换掉旧错误。所以成语判断改成查真正的成语词典。

用法：
    python tools/gen_idioms.py <idiom.json> <输出路径>

idiom.json 来源（MIT）：https://github.com/pwxcoo/chinese-xinhua
    https://fastly.jsdelivr.net/gh/pwxcoo/chinese-xinhua@master/data/idiom.json

只收「纯汉字 + 4~9 字」：4 字是主体（29,502 条）；5~9 字（717 条）按
「成语整体连写」同一口径收入。3 字条目不收：其中混着「七菜倒」「风雨亿」
这类词典残条，且三音节词本就按词连写，不需要成语表兜底。匹配端按最长
命中优先，长块折行由导出层处理（见 docs/168）。
"""

import json
import sys

CJK_LO, CJK_HI = "\u4e00", "\u9fff"

# 这些是短语不是成语：一旦出现在表里说明筛选出了问题，生成直接失败。
NOISE = [
    "一切顺利", "一再声明", "继续发扬", "始终认为",
    "一元方程", "生产关系", "环境保护", "劳动模范",
]

HEADER = """\
# 成语表（国家通用盲文：成语一律整体连写）
#
# 来源：chinese-xinhua/data/idiom.json（https://github.com/pwxcoo/chinese-xinhua，MIT）
# 生成：python tools/gen_idioms.py <idiom.json> service/src/main/assets/idioms.txt
# 筛选：纯汉字 + 4~9 字；去重后按码位排序
# 规模：{count} 条（源文件 {total} 条，最长 {maxlen} 字）
#
# 命中即整体连写，优先级高于 sunshine_split.txt（阳光强制分写词库）与四字 2+2。
# 与 segment_connect.txt 的分工：那张表是「词/固定说法」，这张表是「成语」，两者取并集。
"""


def is_pure_hanzi(word):
    return bool(word) and all(CJK_LO <= c <= CJK_HI for c in word)


def main():
    if len(sys.argv) != 3:
        sys.exit("用法: python tools/gen_idioms.py <idiom.json> <输出路径>")
    src, dst = sys.argv[1], sys.argv[2]

    with open(src, encoding="utf-8") as f:
        entries = json.load(f)

    pure = []
    other = 0
    for e in entries:
        w = (e.get("word") or "").strip()
        if not is_pure_hanzi(w):
            continue
        if 4 <= len(w) <= 9:
            pure.append(w)
        else:
            other += 1

    words = sorted(set(pure))
    if len(words) < 30000:
        sys.exit(f"条目数异常偏少: {len(words)}")
    hit = [n for n in NOISE if n in set(words)]
    if hit:
        sys.exit(f"噪声词混入，筛选规则失效: {hit}")

    with open(dst, "w", encoding="utf-8", newline="\n") as f:
        f.write(HEADER.format(
            count=len(words), total=len(entries), maxlen=max(len(w) for w in words)))
        for w in words:
            f.write(w + "\n")
    print(f"写入 {dst}: {len(words)} 条（源 {len(entries)} 条，超长/非纯汉字 {other} 条跳过）")


if __name__ == "__main__":
    main()
