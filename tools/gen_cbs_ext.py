#!/usr/bin/env python3
"""生成 zhcn-cbs-ext.ctb：通用盲文全表（8105 · 全标调）。

与 zhcn-cbs.ctb 的关系
----------------------
点位体系、声母/韵母、简写与多音节词规则（always）全部沿用原表，一个不改；唯一区别是
**每个汉字都显式带声调**（阴平 1、阳平 2、上声 3、去声 23，轻声不标），不再做原表那种
"常用音节省调"。因此本表是独立完整表，不 include 原表（liblouis 里重复 sign 是前者优先，
include + 覆盖行做不到覆盖，只会被原表压住）。

补齐范围
--------
《通用规范汉字表》8105 中 BMP 内的全部汉字：原表 7191 + 补 1010。
读音取 Unicode Unihan `kMandarin`（逐字带调拼音），多音字取第一读音。
扩展 B 区及以后（U+10000 以上）的 196 个规范字写不进：本仓 liblouis 是 16 位 widechar
（WIDECHARS_ARE_UCS4 未开），`\\x` 只吃 4 位十六进制，`\\y` 会直接编译报错。

用法
----
    python tools/gen_cbs_ext.py            # 生成并写回 tables 目录
    python tools/gen_cbs_ext.py --check    # 只校验现有文件是否与规则一致，不写文件
"""

import argparse
import os
import re
import sys
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TABLES = os.path.join(ROOT, 'service', 'jni', 'liblouiswrapper', 'liblouis', 'tables')
CBS = os.path.join(TABLES, 'zhcn-cbs.ctb')
EXT = os.path.join(TABLES, 'zhcn-cbs-ext.ctb')
UNIHAN_URL = 'https://www.unicode.org/Public/UCD/latest/ucd/Unihan.zip'
UNIHAN_CACHE = os.path.join(os.environ.get('TEMP') or '/tmp', 'Unihan.zip')

ORD_LIMIT = 0xFFFF  # 16 位 widechar 上限

INIT = {'b': '12', 'p': '1234', 'm': '134', 'f': '124', 'd': '145', 't': '2345', 'n': '1345',
        'l': '123', 'g': '1245', 'j': '1245', 'k': '13', 'q': '13', 'h': '125', 'x': '125',
        'zh': '34', 'ch': '12345', 'sh': '156', 'r': '245', 'z': '1356', 'c': '14', 's': '234'}
FIN = {'a': '35', 'o': '26', 'e': '26', 'i': '24', 'u': '136', 'v': '346', 'er': '1235',
       'ai': '246', 'ei': '2346', 'ao': '235', 'ou': '12356', 'ia': '1246', 'ie': '15',
       'iao': '345', 'iou': '1256', 'ua': '123456', 'uai': '13456', 'uei': '2456', 'uo': '135',
       've': '23456', 'an': '1236', 'ang': '236', 'en': '356', 'eng': '3456', 'ian': '146',
       'iang': '1346', 'in': '126', 'ing': '16', 'iong': '1456', 'uan': '12456', 'uang': '2356',
       'un': '25', 'ong': '256', 'vn': '456', 'van': '12346'}
ZERO = {'a': 'a', 'o': 'o', 'e': 'e', 'ai': 'ai', 'ei': 'ei', 'ao': 'ao', 'ou': 'ou', 'an': 'an',
        'en': 'en', 'ang': 'ang', 'eng': 'eng', 'er': 'er', 'yi': 'i', 'ya': 'ia', 'ye': 'ie',
        'yao': 'iao', 'you': 'iou', 'yan': 'ian', 'yin': 'in', 'yang': 'iang', 'ying': 'ing',
        'yong': 'iong', 'wu': 'u', 'wa': 'ua', 'wo': 'uo', 'wai': 'uai', 'wei': 'uei',
        'wan': 'uan', 'wen': 'un', 'wang': 'uang', 'weng': 'ong', 'yu': 'v', 'yue': 've',
        'yuan': 'van', 'yun': 'vn'}
TONES = {'ā': 1, 'á': 2, 'ǎ': 3, 'à': 4, 'ē': 1, 'é': 2, 'ě': 3, 'è': 4, 'ī': 1, 'í': 2,
         'ǐ': 3, 'ì': 4, 'ō': 1, 'ó': 2, 'ǒ': 3, 'ò': 4, 'ū': 1, 'ú': 2, 'ǔ': 3, 'ù': 4,
         'ǖ': 1, 'ǘ': 2, 'ǚ': 3, 'ǜ': 4, 'ń': 2, 'ň': 3, 'ǹ': 4, 'ḿ': 2}
BASEMAP = {'ā': 'a', 'á': 'a', 'ǎ': 'a', 'à': 'a', 'ē': 'e', 'é': 'e', 'ě': 'e', 'è': 'e',
           'ī': 'i', 'í': 'i', 'ǐ': 'i', 'ì': 'i', 'ō': 'o', 'ó': 'o', 'ǒ': 'o', 'ò': 'o',
           'ū': 'u', 'ú': 'u', 'ǔ': 'u', 'ù': 'u', 'ǖ': 'v', 'ǘ': 'v', 'ǚ': 'v', 'ǜ': 'v',
           'ń': 'n', 'ň': 'n', 'ǹ': 'n', 'ḿ': 'm'}
TONE_DOT = {1: '1', 2: '2', 3: '3', 4: '23'}


def unihan_text():
    if not os.path.exists(UNIHAN_CACHE) or os.path.getsize(UNIHAN_CACHE) < 7000000:
        print('下载 Unihan.zip ...')
        urllib.request.urlretrieve(UNIHAN_URL, UNIHAN_CACHE)
    return zipfile.ZipFile(UNIHAN_CACHE).read('Unihan_Readings.txt').decode('utf-8', 'ignore')


def load_unihan():
    tghz, mandarin = set(), {}
    for line in unihan_text().splitlines():
        if line.startswith('#'):
            continue
        f = line.split('\t')
        if len(f) < 3:
            continue
        ch = chr(int(f[0][2:], 16))
        if f[1] == 'kTGHZ2013':
            tghz.add(ch)
        elif f[1] == 'kMandarin':
            mandarin[ch] = f[2]
    return tghz, mandarin


def parse_pinyin(py):
    py = py.strip().split()[0]
    tone, base = 0, []
    for c in py:
        if c in TONES:
            tone = TONES[c]
            base.append(BASEMAP[c])
        else:
            base.append(c)
    return ''.join(base).replace('ü', 'v'), tone


def tone_of(ch, mandarin):
    py = mandarin.get(ch)
    if not py:
        return 0
    return parse_pinyin(py)[1]


def syllable_dots(s):
    if s in ZERO:
        return FIN[ZERO[s]]
    for ini in ('zh', 'ch', 'sh'):
        if s.startswith(ini):
            fin = s[len(ini):]
            if fin == 'iu':
                fin = 'iou'
            elif fin == 'ui':
                fin = 'uei'
            return INIT[ini] + '-' + FIN[fin]
    if s[0] in INIT:
        fin = s[1:]
        if fin == 'iu':
            fin = 'iou'
        elif fin == 'ui':
            fin = 'uei'
        if s[0] in 'jqx' and fin.startswith('u'):
            fin = 'v' + fin[1:]
        return INIT[s[0]] + '-' + FIN[fin]
    raise KeyError(s)


HEADER = """# liblouis: Chinese Common Braille Scheme - 通用盲文全表（8105 · 全标调）
#
#-index-name: Mandarin, mainland China, common braille scheme, fully toned
#-display-name: Chinese common braille, 8105 characters, every character toned
#+language:cmn-Hans
#+region:cmn-CN
#+type:literary
#+system:cmn-traditional
#+variant:chinese-common-braille-scheme
#+direction:forward
#
# 本文件由 tools/gen_cbs_ext.py 生成，请勿手改。
#
# 与 zhcn-cbs.ctb 的关系：
#   点位体系、声母/韵母写法、简写与多音节词规则（always）全部沿用原表，一个不变；
#   区别只有一处 —— 每个汉字都显式带声调（阴平 1 阳平 2 上声 3 去声 23，轻声不标），
#   不再做原表那种「常用音节省调」。同一个字读起来会比原表多 0~1 方。
#   因此本表是独立完整表，不 include 原表：liblouis 里重复 sign 是「先定义的赢」，
#   include + 覆盖行做不到覆盖，只会被原表压住。
#
# 覆盖：《通用规范汉字表》8105 中 BMP 内的全部汉字（原表 7191 + 补 1010）。
# 未纳入：扩展 B 区及以后（U+10000 以上）的 %d 个规范字 —— 本仓 liblouis 为 16 位 widechar
# （WIDECHARS_ARE_UCS4 未开），`\\x` 只能写 4 位十六进制，`\\y` 会编译报错。
#

"""

BODY_SKIP = ('#-', '#+')


def build():
    tghz, mandarin = load_unihan()
    base_lines = open(CBS, encoding='utf-8', errors='ignore').read().splitlines()

    body, signs, retoned, no_tone = [], {}, 0, 0
    for line in base_lines:
        s = line.strip()
        if s.startswith(BODY_SKIP):
            continue
        m = re.match(r'^sign\s+\\x([0-9A-Fa-f]+)\s+([0-9]+(?:-[0-9]+)*)$', s)
        if m:
            ch = chr(int(m.group(1), 16))
            dots = m.group(2)
            signs[ch] = dots
            tone = tone_of(ch, mandarin)
            if tone and not dots.endswith('-' + TONE_DOT[tone]):
                dots = dots + '-' + TONE_DOT[tone]
                retoned += 1
            elif not tone:
                no_tone += 1
            body.append('sign \\x%04X %s' % (ord(ch), dots))
        else:
            body.append(line)

    missing = sorted(tghz - set(signs))
    rows, skipped, failed = [], [], []
    for ch in missing:
        if ord(ch) > ORD_LIMIT:
            skipped.append(ch)
            continue
        py = mandarin.get(ch)
        if not py:
            failed.append((ch, 'no-pinyin'))
            continue
        try:
            base, tone = parse_pinyin(py)
            dots = syllable_dots(base)
        except Exception as exc:  # noqa: BLE001 - 记录后继续
            failed.append((ch, str(exc)))
            continue
        if tone:
            dots += '-' + TONE_DOT[tone]
        rows.append((ch, dots))

    text = (HEADER % len(skipped)
            + '\n'.join(body).rstrip() + '\n\n'
            + ''.join('sign \\x%04X %s\n' % (ord(ch), dots) for ch, dots in rows))
    return text, len(missing), len(rows), skipped, failed, retoned, no_tone, len(signs)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--check', action='store_true', help='只比对现有文件，不写盘')
    args = ap.parse_args()

    text, total_missing, generated, skipped, failed, retoned, no_tone, base_chars = build()
    print('原表汉字 %d，补字 %d（规范表缺口 %d，扩展区跳过 %d，失败 %d），新加声调 %d，轻声不标 %d'
          % (base_chars, generated, total_missing, len(skipped), len(failed), retoned, no_tone))
    if failed:
        print('失败样本：', failed[:10])

    if args.check:
        current = open(EXT, encoding='utf-8').read() if os.path.exists(EXT) else ''
        print('与现有文件一致' if current == text else '与现有文件不一致')
        return 0 if current == text else 1

    with open(EXT, 'w', encoding='utf-8', newline='\n') as f:
        f.write(text)
    print('写入', EXT)
    print('下一步：tools\\table-list\\add-tables.ps1 -Mode sync-copies，然后 -Mode guard-raw / verify')
    return 0


if __name__ == '__main__':
    sys.exit(main())
