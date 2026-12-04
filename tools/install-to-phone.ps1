# 一键把 BrailleBack 装到手机/模拟器
#
# 用法：
#   .\tools\install-to-phone.ps1                      # USB 真机（只连一台时）
#   .\tools\install-to-phone.ps1 -Build               # 先编再装
#   .\tools\install-to-phone.ps1 -Serial <序列号>      # 多台设备时指定
#   .\tools\install-to-phone.ps1 -Pair 192.168.1.5:37xxx -Code 123456   # 无线配对（手机「无线调试」里的配对码）
#   .\tools\install-to-phone.ps1 -Connect 192.168.1.5:5555             # 已配对过，直接连
#   .\tools\install-to-phone.ps1 -Emulator            # 只装模拟器
#   .\tools\install-to-phone.ps1 -EnableService       # 装完顺手打开无障碍服务（仅测试机用）
#
# 退出码：0 成功，1 失败。

[CmdletBinding()]
param(
    [switch]$Build,
    [string]$Serial,
    [switch]$Emulator,
    [string]$Connect,
    [string]$Pair,
    [string]$Code,
    [switch]$EnableService,
    [string]$Apk
)

$ErrorActionPreference = 'Stop'
$RepoRoot = Split-Path -Parent $PSScriptRoot
$Package = 'com.linxi.brailleback'
$Activity = "$Package/.HomeContainerActivity"

function Find-Adb {
    $candidates = @(
        "$env:ANDROID_HOME\platform-tools\adb.exe",
        "$env:ANDROID_SDK_ROOT\platform-tools\adb.exe",
        'C:/tools/android-sdk/platform-tools/adb.exe'
    )
    foreach ($c in $candidates) { if ($c -and (Test-Path $c)) { return $c } }
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    throw '找不到 adb.exe（设置 ANDROID_HOME，或把 platform-tools 放到 C:\tools\android-sdk）'
}

$Adb = Find-Adb
Write-Host "adb: $Adb"

function Invoke-Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Args)
    & $Adb @Args
}

if ($Build) {
    Write-Host '构建 :brailleback:assembleDebug ...'
    Push-Location $RepoRoot
    & .\gradlew.bat :brailleback:assembleDebug --offline --console=plain
    $code = $LASTEXITCODE
    Pop-Location
    if ($code -ne 0) { throw "构建失败（exit=$code）" }
}

if (-not $Apk) {
    $list = Get-ChildItem -Path "$RepoRoot\brailleback\build\outputs\apk" -Recurse -Filter '*.apk' -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending
    if (-not $list) { throw '没找到 APK，先加 -Build 或先跑 :brailleback:assembleDebug' }
    $Apk = $list[0].FullName
}
if (-not (Test-Path $Apk)) { throw "APK 不存在：$Apk" }
Write-Host "APK: $Apk（$([math]::Round((Get-Item $Apk).Length/1MB,1)) MB）"

if ($Pair) {
    if (-not $Code) { throw '无线配对需要 -Code（手机上「使用配对码配对设备」显示的 6 位码）' }
    Write-Host "配对 $Pair ..."
    $pairOut = ($Code | & $Adb pair $Pair) 2>&1 | Out-String
    Write-Host $pairOut.Trim()
    if ($pairOut -notmatch 'Successfully paired|成功') { throw "配对失败：$pairOut" }
}

if ($Connect) {
    Write-Host "连接 $Connect ..."
    Invoke-Adb connect $Connect | Out-String | Write-Host
}

$deviceArgs = @()
if ($Serial) { $deviceArgs = @('-s', $Serial) }
elseif (-not $Emulator) {
    $lines = (& $Adb devices) | Out-String
    $online = @($lines -split "`n" | Where-Object { $_ -match "`tdevice" })
    if ($online.Count -eq 0) { throw '没有在线设备：手机请开 USB 调试并允许本机授权，或用 -Pair/-Connect 无线连接' }
    if ($online.Count -gt 1) {
        Write-Host $lines
        throw '有多台设备，请用 -Serial 指定（模拟器一般是 emulator-5554）'
    }
    $Serial = ($online[0] -split "`t")[0].Trim()
}

Write-Host "目标设备: $(if ($Serial) { $Serial } else { '（唯一在线设备）' })"
$ver = (Invoke-Adb @deviceArgs shell getprop ro.product.model) | Out-String
Write-Host "机型: $($ver.Trim())"

Write-Host '安装（-r 覆盖、-d 允许降级）...'
Invoke-Adb @deviceArgs install -r -d $Apk | Out-String | Write-Host
if ($LASTEXITCODE -ne 0) { throw '安装失败' }

if ($EnableService) {
    $existing = (Invoke-Adb @deviceArgs shell settings get secure enabled_accessibility_services) | Out-String
    $existing = $existing.Trim()
    $svc = "$Package/$Package.BrailleBackService"
    $new = if ($existing -and $existing -ne 'null') {
        if ($existing -match [regex]::Escape($svc)) { $existing } else { "$existing`:$svc" }
    } else { $svc }
    Invoke-Adb @deviceArgs shell settings put secure enabled_accessibility_services $new | Out-Null
    Invoke-Adb @deviceArgs shell settings put secure accessibility_enabled 1 | Out-Null
    Write-Host "无障碍服务已开启: $new"
}

Invoke-Adb @deviceArgs shell am force-stop $Package | Out-Null
Invoke-Adb @deviceArgs shell am start -n $Activity | Out-String | Write-Host
Write-Host '完成。'
