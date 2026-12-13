#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
真跑 Brailix music 后端，生成「符号 → 点位」fixture，供 brailleback Kotlin
侧表驱动断言使用。

依赖与运行
----------
- Python 3.10+（仅标准库：sys / pathlib / json / datetime / xml.etree）。
- 参考实现只读源码位于 ``BRAILIX_REPO``（本机离线副本），脚本把该目录加入
  ``sys.path`` 后直接调用 ``brailix.backend.music.translate_tree``；
  不修改参考实现里的任何文件，也不从 resources/music/*.json 抄点位。
- 运行命令（在 brailleback 仓库根目录 ``D:\\软件\\brailleback盲文`` 下）：

      python tools/music/gen-brailix-fixtures.py

产物
----
``brailleback/src/test/resources/music/brailix-music-points.json``（UTF-8，缩进 2）。
每个用例一份最小 MusicXML（``<score-partwise>`` 带 part-list + 一个 part +
一个 measure）；点位输出为点序号字符串，每方一个字符串，空方写 ``""``。

自检：逐条打印用例 id 与 cell 数；cell 数为 0 的用例在末尾集中列出。
后端什么都发不出来的符号仍落一条记录，``note`` 字段写
``"backend emitted no cells"``，作为上游缺口保留。
"""

from __future__ import annotations

import json
import sys
import xml.etree.ElementTree as ET
from datetime import date
from pathlib import Path

# ---------------------------------------------------------------------------
# 路径（参考实现只读，产物落在 brailleback 仓库）
# ---------------------------------------------------------------------------

BRAILIX_REPO = Path(r"D:\软件\brailix-test\brailix-repo-src")
OUT_PATH = Path(
    r"D:\软件\brailleback盲文\brailleback\src\test\resources\music"
    r"\brailix-music-points.json"
)

sys.path.insert(0, str(BRAILIX_REPO))

from brailix.backend.music import translate_tree  # noqa: E402
from brailix.core.config import load_profile  # noqa: E402
from brailix.core.context import BackendContext  # noqa: E402

# ---------------------------------------------------------------------------
# 用例构造
# ---------------------------------------------------------------------------

STEPS = [("C", 1), ("D", 2), ("E", 3), ("F", 4), ("G", 5), ("A", 6), ("B", 7)]
# MusicXML <type> -> 示例 duration（时值类型由 <type> 决定，duration 仅占位）
TYPES = [("whole", 16), ("half", 8), ("quarter", 4), ("eighth", 2)]

# 变音记号：(id 后缀, <alter>, <accidental> 取值, 描述)
ACCIDENTALS = [
    ("sharp", 1, "sharp", "sharp C4"),
    ("flat", -1, "flat", "flat C4"),
    ("natural", 0, "natural", "natural C4"),
    ("double_sharp", 2, "double-sharp", "double-sharp C4"),
    ("double_flat", -2, "double-flat", "double-flat C4"),
]

# 拍号：(id, 标签, measure 内 XML)
METERS = [
    ("meter_4_4", "4/4", "<time><beats>4</beats><beat-type>4</beat-type></time>"),
    ("meter_6_8", "6/8", "<time><beats>6</beats><beat-type>8</beat-type></time>"),
    ("meter_common", "common", '<time symbol="common"></time>'),
    ("meter_cut", "cut", '<time symbol="cut"></time>'),
    ("meter_2_4", "2/4", "<time><beats>2</beats><beat-type>4</beat-type></time>"),
    ("meter_3_4", "3/4", "<time><beats>3</beats><beat-type>4</beat-type></time>"),
]

# 连音符：(id, actual-notes, normal-notes)
TUPLETS = [
    ("tuplet_2", 2, 3),
    ("tuplet_3", 3, 2),
    ("tuplet_5", 5, 4),
    ("tuplet_6", 6, 4),
    ("tuplet_7", 7, 4),
]

# 音程：根音固定 C4，上方音按度数给 (id, 度数, 上方 step, 上方 octave)
INTERVALS = [
    ("interval_2", 2, "D", 4),
    ("interval_3", 3, "E", 4),
    ("interval_4", 4, "F", 4),
    ("interval_5", 5, "G", 4),
    ("interval_6", 6, "A", 4),
    ("interval_7", 7, "B", 4),
    ("interval_8", 8, "C", 5),
]


def wrap(measure_body: str) -> str:
    """包成最小 score-partwise：part-list + 一个 part + 一个 measure。"""
    return (
        '<score-partwise version="4.0">'
        '<part-list><score-part id="P1"><part-name>Voice</part-name>'
        "</score-part></part-list>"
        '<part id="P1"><measure number="1">'
        + measure_body
        + "</measure></part></score-partwise>"
    )


def wrap_two_measures(second_measure_tail: str = "") -> str:
    """包成一个 part 两个 measure：每小节一个 C4 四分音符；
    ``second_measure_tail`` 追加到第二小节末尾（如终止小节线）。"""
    c4 = note_xml("C", 4, "quarter", 4)
    return (
        '<score-partwise version="4.0">'
        '<part-list><score-part id="P1"><part-name>Voice</part-name>'
        "</score-part></part-list>"
        '<part id="P1">'
        '<measure number="1">' + c4 + "</measure>"
        '<measure number="2">' + c4 + second_measure_tail + "</measure>"
        "</part></score-partwise>"
    )


def note_xml(step: str, octave: int, type_name: str, duration: int,
             extra: str = "") -> str:
    return (
        "<note>"
        f"<pitch><step>{step}</step><octave>{octave}</octave></pitch>"
        f"<duration>{duration}</duration>"
        f"<type>{type_name}</type>"
        f"{extra}"
        "</note>"
    )


def rest_xml(type_name: str, duration: int) -> str:
    return (
        "<note><rest/>"
        f"<duration>{duration}</duration>"
        f"<type>{type_name}</type>"
        "</note>"
    )


def build_cases() -> list[dict]:
    cases: list[dict] = []

    # 1) 音符：whole/half/quarter/eighth × C..B（octave 4）= 28 条
    for type_name, dur in TYPES:
        for step, idx in STEPS:
            body = note_xml(step, 4, type_name, dur)
            cases.append({
                "id": f"note_{type_name}_{idx}",
                "kind": "note",
                "xml": wrap(body),
                "note": f"{type_name} {step}4",
            })

    # 2) 休止符：whole/half/quarter/eighth = 4 条
    for type_name, dur in TYPES:
        cases.append({
            "id": f"rest_{type_name}",
            "kind": "rest",
            "xml": wrap(rest_xml(type_name, dur)),
            "note": f"{type_name} rest",
        })

    # 3) 音组号：octave 0..8 各一个单音 = 9 条（首音必带音组号前缀）
    for octave in range(0, 9):
        body = note_xml("C", octave, "quarter", 4)
        cases.append({
            "id": f"octave_sign_{octave}",
            "kind": "octave",
            "xml": wrap(body),
            "note": f"quarter C{octave}",
        })

    # 4) 附点：四分附点 1 条、复附点 1 条
    cases.append({
        "id": "note_dotted_quarter",
        "kind": "dot",
        "xml": wrap(note_xml("C", 4, "quarter", 4, "<dot/>")),
        "note": "dotted quarter C4",
    })
    cases.append({
        "id": "note_double_dotted_quarter",
        "kind": "dot",
        "xml": wrap(note_xml("C", 4, "quarter", 4, "<dot/><dot/>")),
        "note": "double-dotted quarter C4",
    })

    # 5) 变音记号：sharp/flat/natural/double_sharp/double_flat = 5 条
    for suffix, alter, accidental, label in ACCIDENTALS:
        body = (
            "<note>"
            f"<pitch><step>C</step><alter>{alter}</alter><octave>4</octave></pitch>"
            '<duration>4</duration><type>quarter</type>'
            f"<accidental>{accidental}</accidental>"
            "</note>"
        )
        cases.append({
            "id": f"accidental_{suffix}",
            "kind": "accidental",
            "xml": wrap(body),
            "note": label,
        })

    # 6) 拍号 = 6 条
    for case_id, label, body in METERS:
        cases.append({
            "id": case_id,
            "kind": "meter",
            "xml": wrap(body),
            "note": label,
        })

    # 7) 调号：fifths = 1..7 与 -1..-7 = 14 条
    for fifths in list(range(1, 8)) + list(range(-7, 0)):
        sign = f"m{abs(fifths)}" if fifths < 0 else str(fifths)
        cases.append({
            "id": f"key_fifths_{sign}",
            "kind": "key",
            "xml": wrap(f"<key><fifths>{fifths}</fifths></key>"),
            "note": f"fifths {fifths}",
        })

    # 8) 小节线/终止号 = 3 条
    cases.append({
        "id": "barline_regular",
        "kind": "barline",
        "xml": wrap(""),  # 无 barline 元素：普通小节线
        "note": "regular barline (no barline element)",
    })
    cases.append({
        "id": "barline_light_heavy",
        "kind": "barline",
        "xml": wrap(
            '<barline location="right">'
            "<bar-style>light-heavy</bar-style></barline>"
        ),
        "note": "final double bar light-heavy",
    })
    cases.append({
        "id": "barline_light_light",
        "kind": "barline",
        "xml": wrap(
            "<barline><bar-style>light-light</bar-style></barline>"
        ),
        "note": "sectional double bar light-light",
    })

    # 8b) 跨小节：普通小节线 = 下一小节前的一个空方（measure_sep）
    cases.append({
        "id": "barline_two_measures",
        "kind": "barline",
        "xml": wrap_two_measures(),
        "note": "two measures, no barline element",
    })
    cases.append({
        "id": "barline_two_measures_final",
        "kind": "barline",
        "xml": wrap_two_measures(
            '<barline location="right">'
            "<bar-style>light-heavy</bar-style></barline>"
        ),
        "note": "two measures, final light-heavy barline",
    })

    # 9) 连音线：tie start 1 条、slur start 1 条
    cases.append({
        "id": "tie_start",
        "kind": "tie",
        "xml": wrap(note_xml(
            "C", 4, "quarter", 4,
            '<notations><tied type="start"/></notations>',
        )),
        "note": "tie start",
    })
    cases.append({
        "id": "slur_start",
        "kind": "slur",
        "xml": wrap(note_xml(
            "C", 4, "quarter", 4,
            '<notations><slur type="start"/></notations>',
        )),
        "note": "slur start",
    })

    # 10) 连音符：actual-notes 2/3/5/6/7 = 5 条
    for case_id, actual, normal in TUPLETS:
        body = note_xml(
            "C", 4, "quarter", 4,
            "<time-modification>"
            f"<actual-notes>{actual}</actual-notes>"
            f"<normal-notes>{normal}</normal-notes>"
            "</time-modification>"
            '<notations><tuplet type="start"/></notations>',
        )
        cases.append({
            "id": case_id,
            "kind": "tuplet",
            "xml": wrap(body),
            "note": f"{actual}-tuplet",
        })

    # 11) 音程号：和弦 2..8 度 = 7 条（根音 C4）
    for case_id, degree, step, octave in INTERVALS:
        # 根音先出，后续 <note><chord/> 成员按音程号记写
        root = note_xml("C", 4, "quarter", 4)
        member = (
            "<note><chord/>"
            f"<pitch><step>{step}</step><octave>{octave}</octave></pitch>"
            '<duration>4</duration><type>quarter</type>'
            "</note>"
        )
        cases.append({
            "id": case_id,
            "kind": "interval",
            "xml": wrap(root + member),
            "note": f"interval {degree} C4-{step}{octave}",
        })

    return cases


def dots_to_string(dots: tuple[int, ...]) -> str:
    """点序号元组 → 升序拼接的字符串；空元组（空方）→ ""。"""
    return "".join(str(d) for d in sorted(dots))


def main() -> int:
    profile = load_profile("cn_current")
    cases = build_cases()

    zero_cell: list[str] = []
    for case in cases:
        # 每条用例一个全新 BackendContext，警告互不串扰；
        # translate_tree 内部再建全新 MusicBrailleContext，状态不跨用例泄漏。
        ctx = BackendContext(profile="cn_current", block_type="score")
        tree = ET.fromstring(case["xml"])
        cells = translate_tree(tree, ctx, profile)
        case["cells"] = [dots_to_string(c.dots) for c in cells]
        if not case["cells"]:
            case["note"] = "backend emitted no cells"
            zero_cell.append(case["id"])
        print(f"{case['id']:32s} cells={len(case['cells'])}")

    fixture = {
        "source": "brailix backend/music translate_tree (BANA 2015)",
        "brailix_root": str(BRAILIX_REPO),
        "generated_at": date.today().isoformat(),
        "cell_format": "dot-numbers string per cell, blank cell is empty string",
        "cases": cases,
    }

    OUT_PATH.parent.mkdir(parents=True, exist_ok=True)
    with OUT_PATH.open("w", encoding="utf-8", newline="\n") as fh:
        json.dump(fixture, fh, ensure_ascii=False, indent=2)
        fh.write("\n")

    print(f"\n共 {len(cases)} 条用例；产物：{OUT_PATH}")
    if zero_cell:
        print("cell 数为 0 的用例：")
        for case_id in zero_cell:
            print(f"  - {case_id}")
    else:
        print("cell 数为 0 的用例：无")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
