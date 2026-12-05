# 拉取拍照识字（OCR）模型到 assets。
#
# 模型是百度 PP-OCRv6 官方 ONNX 推理模型（Apache-2.0），单个文件 9–21 MB，
# 超过仓库提交守卫的 8 MiB 阈值，所以不打进 git，用这个脚本按需拉取。
#
# 用法：
#   powershell -ExecutionPolicy Bypass -File tools\fetch-ocr-models.ps1            # 默认 small（中间档）
#   powershell -ExecutionPolicy Bypass -File tools\fetch-ocr-models.ps1 -Tier tiny  # 最低档，省 24 MB
#
# 落点（与 OcrModels.kt 里的常量一致）：
#   brailleback/src/main/assets/ocr/det/inference.onnx     检测
#   brailleback/src/main/assets/ocr/rec/inference.onnx     识别
#   brailleback/src/main/assets/ocr/rec/inference.yml      字符表（tiny 6904 条 / small 18708 条）
param(
    [ValidateSet('tiny', 'small')]
    [string]$Tier = 'small'
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$assets = Join-Path $repo 'brailleback\src\main\assets\ocr'
$base = 'https://paddle-model-ecology.bj.bcebos.com/paddlex/official_inference_model/paddle3.0.0/'
$tmp = Join-Path $env:TEMP "ocrv6-$Tier"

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
    $dir = Join-Path $tmp $name
    if (-not (Test-Path $dir)) {
        New-Item -ItemType Directory -Force -Path $dir | Out-Null
        tar -xf $tar -C $dir
    }
    return $dir
}

$det = Get-Model "PP-OCRv6_${Tier}_det_onnx_infer"
Copy-Item (Join-Path $det 'inference.onnx') (Join-Path $assets 'det\inference.onnx') -Force

$rec = Get-Model "PP-OCRv6_${Tier}_rec_onnx_infer"
Copy-Item (Join-Path $rec 'inference.onnx') (Join-Path $assets 'rec\inference.onnx') -Force
Copy-Item (Join-Path $rec 'inference.yml') (Join-Path $assets 'rec\inference.yml') -Force

Write-Host ""
Write-Host "已装入 $Tier 档："
Get-ChildItem -Recurse -File $assets |
    ForEach-Object { "  {0,-28} {1,10:N0} B" -f $_.FullName.Replace($assets + '\', ''), $_.Length }
Write-Host "提示：换档后先跑一遍 :brailleback:testDebugUnitTest 与 assembleDebug，体积账记 docs/183 §9。"
