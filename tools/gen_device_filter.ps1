<#
.SYNOPSIS
    从 BRLTTY 源码的 usb_devices.c 生成 Android 的 res/xml/device_filter.xml。

.DESCRIPTION
    brltty 把「哪些 USB 设备归哪个点显器驱动」写在
    service/jni/brlttywrapper/third_party/brltty/Programs/usb_devices.c 里，
    每条形如 USB_DEVICE_ENTRY(0X0403, 0X6001, "at", "ce", ...)。

    Android 的 device_filter 是另一套东西：它只认十进制 vendor-id / product-id，
    命中后系统在插入设备时把「默认用本应用打开」作为选项给出，用户勾选「始终」
    之后系统直接授权，不再每次弹 USB 权限框。

    本脚本把 brltty 表转成 device_filter，外加几个 brltty 未列但市面上常见的
    桥接芯片兜底项。BRLTTY 升级后重跑一次即可。

.EXAMPLE
    pwsh -File tools/gen_device_filter.ps1
#>

$ErrorActionPreference = 'Stop'

$repo = Split-Path -Parent $PSScriptRoot
$src = Join-Path $repo 'service/jni/brlttywrapper/third_party/brltty/Programs/usb_devices.c'
$out = Join-Path $repo 'brailleback/src/main/res/xml/device_filter.xml'

if (-not (Test-Path $src)) { throw "找不到 brltty USB 表：$src" }

$text = ([IO.File]::ReadAllText($src)) -replace "`r`n", "`n"

# 每组：vendor、product 十六进制，以及驱动代码列表（"sk", "mm" ...）
$rx = [regex]'USB_DEVICE_ENTRY\(0X([0-9A-Fa-f]{4}),\s*0X([0-9A-Fa-f]{4}),([^)]*)\)'
$rows = New-Object System.Collections.ArrayList
foreach ($m in $rx.Matches($text)) {
    $vendor = [Convert]::ToInt32($m.Groups[1].Value, 16)
    $product = [Convert]::ToInt32($m.Groups[2].Value, 16)
    $codes = ([regex]::Matches($m.Groups[3].Value, '"([a-z0-9]+)"') |
        ForEach-Object { $_.Groups[1].Value }) -join ','
    [void]$rows.Add([pscustomobject]@{
            Vendor   = $vendor
            Product  = $product
            Hex      = ('{0:X4}:{1:X4}' -f $vendor, $product)
            DriverCodes = $codes
        })
}
if ($rows.Count -eq 0) { throw '没从 brltty 表里解析出任何条目，检查源码格式是否变化' }

# brltty 未列、但点显器上常见的桥接芯片：列进去只是让系统多给一次
# 「默认用本应用打开」的机会，列错不会影响正常设备。
$fallback = @(
    @{ Vendor = 0x10C4; Product = 0xEA61; Note = 'CP210x EA61' }   # CP2102N 变体
    @{ Vendor = 0x10C4; Product = 0xEA70; Note = 'CP2105 dual UART' }
    @{ Vendor = 0x0403; Product = 0x6011; Note = 'FT4232 quad UART' }
    @{ Vendor = 0x0403; Product = 0x6014; Note = 'FT232H' }
    @{ Vendor = 0x0403; Product = 0x6015; Note = 'FT231X' }
    @{ Vendor = 0x067B; Product = 0x2303; Note = 'PL2303' }
    @{ Vendor = 0x1A86; Product = 0x5523; Note = 'CH341 variant' }
    @{ Vendor = 0x0483; Product = 0x5740; Note = 'STM32 virtual COM' }
)
$known = @{}
foreach ($r in $rows) { $known[$r.Hex] = $true }
$extra = @()
foreach ($f in $fallback) {
    $hex = '{0:X4}:{1:X4}' -f $f.Vendor, $f.Product
    if (-not $known.ContainsKey($hex)) {
        $extra += [pscustomobject]@{
            Vendor = $f.Vendor; Product = $f.Product; Hex = $hex; Note = $f.Note
        }
    }
}

$vendors = ($rows | Select-Object -ExpandProperty Vendor -Unique).Count

$sb = New-Object System.Text.StringBuilder
[void]$sb.AppendLine('<?xml version="1.0" encoding="utf-8"?>')
[void]$sb.AppendLine('<!--')
[void]$sb.AppendLine('  USB 设备过滤器（由 tools/gen_device_filter.ps1 自动生成，勿手改）。')
[void]$sb.AppendLine('')
[void]$sb.AppendLine('  作用：命中本表的设备插入时，系统会把「默认用 brailleback 打开」作为一个选项；')
[void]$sb.AppendLine('  用户勾选「始终」后，系统直接把该设备授权给本应用，不再每次弹 USB 权限框。')
[void]$sb.AppendLine('')
[void]$sb.AppendLine('  来源：service/jni/brlttywrapper/third_party/brltty/Programs/usb_devices.c')
[void]$sb.AppendLine('  ID 必须写十进制：Android 的 device_filter 不解析 0x 前缀。')
[void]$sb.AppendLine('  注释里的驱动代码是该设备会尝试的 brltty 驱动，按顺序试。')
[void]$sb.AppendLine('-->')
[void]$sb.AppendLine('<resources>')
[void]$sb.AppendLine('')
[void]$sb.AppendLine("    <!-- ===== 一、BRLTTY 点显器表：$($rows.Count) 项 / $vendors 个厂商 ===== -->")

foreach ($group in ($rows | Group-Object Vendor | Sort-Object Name)) {
    [void]$sb.AppendLine('')
    [void]$sb.AppendLine('    <!-- 厂商 ' + ('{0:X4}' -f [int]$group.Name) + ' -->')
    foreach ($r in ($group.Group | Sort-Object Product)) {
        [void]$sb.AppendLine(('    <usb-device vendor-id="{0}" product-id="{1}" />  <!-- {2}  {3} -->' -f
                $r.Vendor, $r.Product, $r.Hex, $r.DriverCodes))
    }
}

[void]$sb.AppendLine('')
[void]$sb.AppendLine('    <!-- ===== 二、桥接芯片兜底：brltty 表未列、市面上常见的 USB 转串口 ===== -->')
foreach ($r in $extra) {
    [void]$sb.AppendLine(('    <usb-device vendor-id="{0}" product-id="{1}" />  <!-- {2}  {3} -->' -f
            $r.Vendor, $r.Product, $r.Hex, $r.Note))
}
[void]$sb.AppendLine('')
[void]$sb.AppendLine('</resources>')

[IO.File]::WriteAllText($out, $sb.ToString(), (New-Object System.Text.UTF8Encoding($false)))
Write-Output ("已生成 {0}：表内 {1} 项（{2} 个厂商）+ 兜底 {3} 项" -f $out, $rows.Count, $vendors, $extra.Count)
