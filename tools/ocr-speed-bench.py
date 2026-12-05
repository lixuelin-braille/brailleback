# -*- coding: utf-8 -*-
"""OCR 速度基准：模拟 A4 扫描页（1600×2263，40 行正文），det 单页 + rec 逐行。

口径与 App 一致：det 长边 960、32 对齐、归一化 0.5/0.5；rec 高 48、宽上限 320。
"""

import time
import numpy as np
import onnxruntime as ort
from PIL import Image, ImageDraw, ImageFont

ROOT = r"C:\Users\UserName\AppData\Local\Temp\ocrv6small"
FONT = r"C:\Windows\Fonts\msyh.ttc"


def make_page(path):
    img = Image.new("RGB", (1600, 2263), "white")
    d = ImageDraw.Draw(img)
    font = ImageFont.truetype(FONT, 34)
    line = "盲文阅读器把扫描件逐页识别成文字，读屏和点显器都能跟着翻页。"
    for i in range(40):
        d.text((90, 70 + i * 53), line, font=font, fill="black")
    img.save(path)
    return img


def norm(arr):
    return (arr.astype(np.float32) / 255.0 - 0.5) / 0.5


def det_input(img):
    w, h = img.size
    scale = min(960 / max(w, h), 1.0)
    nw, nh = max(64, int(round(w * scale))), max(64, int(round(h * scale)))
    nw, nh = int(np.ceil(nw / 32) * 32), int(np.ceil(nh / 32) * 32)
    small = img.resize((nw, nh), Image.BILINEAR)
    return norm(np.asarray(small)).transpose(2, 0, 1)[None], (nw, nh)


def rec_input(crop):
    w, h = crop.size
    nw = max(1, min(int(round(w * 48 / h)), 320))
    im = crop.resize((nw, 48), Image.BILINEAR)
    return norm(np.asarray(im)).transpose(2, 0, 1)[None]


def load(tag, det_p, rec_p):
    t0 = time.perf_counter()
    det = ort.InferenceSession(det_p, providers=["CPUExecutionProvider"])
    t1 = time.perf_counter()
    rec = ort.InferenceSession(rec_p, providers=["CPUExecutionProvider"])
    t2 = time.perf_counter()
    print("%-5s 建会话 det %.0f ms  rec %.0f ms" % (tag, (t1 - t0) * 1000, (t2 - t1) * 1000))
    return det, rec


def bench(tag, det_path, rec_path, page, crops, runs=5):
    det, rec = load(tag, det_path, rec_path)
    x, size = det_input(page)
    det.run(None, {"x": x})  # 预热
    t0 = time.perf_counter()
    for _ in range(runs):
        det.run(None, {"x": x})
    det_ms = (time.perf_counter() - t0) / runs * 1000

    xr = [rec_input(c) for c in crops]
    rec.run(None, {"x": xr[0]})
    t0 = time.perf_counter()
    for _ in range(runs):
        for x1 in xr:
            rec.run(None, {"x": x1})
    rec_ms = (time.perf_counter() - t0) / runs * 1000
    line_ms = rec_ms / len(xr)
    print("%-5s det %dx%d  %.1f ms/页 | rec %d 行  %.1f ms/行 (共 %.0f ms) | 单页 %.0f ms"
          % (tag, size[0], size[1], det_ms, len(xr), line_ms, rec_ms, det_ms + rec_ms))
    return det_ms, line_ms


def main():
    page = make_page(ROOT + r"\bench_page.png")
    # 版面已知：把 40 行按行距切出来（模拟 det 之后的行框）
    crops = [page.crop((80, 60 + i * 53, 1520, 60 + i * 53 + 46)) for i in range(40)]

    small = bench("small",
                  ROOT + r"\PP-OCRv6_small_det_onnx_infer\inference.onnx",
                  ROOT + r"\PP-OCRv6_small_rec_onnx_infer\inference.onnx",
                  page, crops)
    tiny = bench("tiny",
                 ROOT + r"\tiny-backup\det\inference.onnx",
                 ROOT + r"\tiny-backup\rec\inference.onnx",
                 page, crops)

    print()
    for tag, (d, r) in (("small", small), ("tiny", tiny)):
        print("%-5s A4 单页 %.1f s；一批 6 页 %.1f s；600 页整本 %.0f 分钟（纯 CPU 本机）"
              % (tag, (d + r * 40) / 1000, (d + r * 40) * 6 / 1000,
                 (d + r * 40) * 600 / 1000 / 60))


if __name__ == "__main__":
    main()
