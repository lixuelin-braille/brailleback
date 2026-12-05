# 拉取拍照识字（OCR）模型到 assets。
#
# 模型是百度 PP-OCRv6 官方 ONNX 推理模型（Apache-2.0），单个文件 9–21 MB，
# 超过仓库提交守卫的 8 MiB 阈值，所以不打进 git，用这个脚本按需拉取。
#
# 固定 small 档（检测 9.88 MB、识别 21.16 MB、字符表 18708 条），不再提供 tiny：
# 2026-12-05 拍板只保留这一档，精度优先，回退通道取消（见 docs/195）。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File tools\fetch-ocr-models.ps1
#
# 落点（与 OcrModels.kt 里的常量一致）：
#   brailleback/src/main/assets/ocr/det/inference.onnx     检测
#   brailleback/src/main/assets/ocr/rec/inference.onnx     识别
#   brailleback/src/main/assets/ocr/rec/inference.yml      字符表
param()

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$assets = Join-Path $repo 'brailleback\src\main\assets\ocr'
$base = 'https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/'
$tmp = Join-Path $env:TEMP 'ocrv6-small'

New-Item -ItemType Directory -Force -Path $tmp | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $assets 'det') | Out-Null
New-Item -ItemType Directory -Force -Path (Join-Path $assets 'rec') | Out-Null

function Get-Model([string]$name) {
    $tar = Join-Path $tmp "$name.tar"
    if (-not (Test-Path $tar)) {
        $url = $base + $name + '.tar'
        Write-Host "下载 $name.tar ..."
        Invoke-WebRequest -Uri $url -OutFile $tar -TimeoutSec 300
    }
    # tar 内自带一层同名目录，直接解到 $tmp，不预先建子目录，避免套成两层。
    if (-not (Test-Path (Join-Path $tmp $name))) {
        tar -xf $tar -C $tmp
    }
    return (Join-Path $tmp $name)
}

$det = Get-Model 'PP-OCRv6_small_det_onnx_infer'
Copy-Item (Join-Path $det 'inference.onnx') (Join-Path $assets 'det\inference.onnx') -Force

$rec = Get-Model 'PP-OCRv6_small_rec_onnx_infer'
Copy-Item (Join-Path $rec 'inference.onnx') (Join-Path $assets 'rec\inference.onnx') -Force
Copy-Item (Join-Path $rec 'inference.yml') (Join-Path $assets 'rec\inference.yml') -Force

Write-Host ""
Write-Host "已装入 small 档（唯一档位）："
Get-ChildItem -Recurse -File $assets |
    ForEach-Object { "  {0,-28} {1,10:N0} B" -f $_.FullName.Replace($assets + '\', ''), $_.Length }
Write-Host "提示：换模型后先跑一遍 :brailleback:testDebugUnitTest 与 assembleDebug，体积账记 docs/183 §9。"
