# Draws the X Omnicron app icon (the BrandMark from the apps: the X with two orbit arcs, white on
# the Ion accent, in a rounded square) and writes desktop/icons/icon.png, icon.ico and icon.icns.
#   powershell -ExecutionPolicy Bypass -File tools\make-icons.ps1
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$root = Split-Path $PSScriptRoot -Parent
$out = Join-Path $root 'desktop\icons'
New-Item -ItemType Directory -Force $out | Out-Null

function New-Icon([int]$size) {
    $bmp = New-Object System.Drawing.Bitmap $size, $size, ([System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'; $g.PixelOffsetMode = 'HighQuality'
    $g.Clear([System.Drawing.Color]::Transparent)
    # Rounded square, corner radius 30% of the side (as BrandMark), with a small margin like other app icons.
    $m = $size * 0.06; $s = $size - 2 * $m; $r = $s * 0.3
    $p = New-Object System.Drawing.Drawing2D.GraphicsPath
    $p.AddArc($m, $m, 2 * $r, 2 * $r, 180, 90)
    $p.AddArc($m + $s - 2 * $r, $m, 2 * $r, 2 * $r, 270, 90)
    $p.AddArc($m + $s - 2 * $r, $m + $s - 2 * $r, 2 * $r, 2 * $r, 0, 90)
    $p.AddArc($m, $m + $s - 2 * $r, 2 * $r, 2 * $r, 90, 90)
    $p.CloseFigure()
    $g.FillPath((New-Object System.Drawing.SolidBrush ([System.Drawing.Color]::FromArgb(255, 0x4F, 0x5B, 0xEA))), $p)
    # The mark: a 24-unit viewport drawn at 66% of the square, centred.
    $k = $s * 0.66 / 24; $o = $m + ($s - 24 * $k) / 2
    $pen = New-Object System.Drawing.Pen ([System.Drawing.Color]::White), ([single](2.2 * $k))
    $pen.StartCap = 'Round'; $pen.EndCap = 'Round'; $pen.LineJoin = 'Round'
    function P($x, $y) { New-Object System.Drawing.PointF ([single]($o + $x * $k)), ([single]($o + $y * $k)) }
    $g.DrawLine($pen, (P 6 6), (P 18 18))
    $g.DrawLine($pen, (P 18 6), (P 6 18))
    $g.DrawBezier($pen, (P 3.2 14.6), (P 1.6 11), (P 6 6.6), (P 12.8 4.2))
    $g.DrawBezier($pen, (P 20.8 9.4), (P 22.4 13), (P 18 17.4), (P 11.2 19.8))
    $g.Dispose()
    $bmp
}

function Get-PngBytes([int]$size) {
    $b = New-Icon $size
    $ms = New-Object System.IO.MemoryStream
    $b.Save($ms, [System.Drawing.Imaging.ImageFormat]::Png); $b.Dispose()
    , $ms.ToArray()
}

[IO.File]::WriteAllBytes((Join-Path $out 'icon.png'), (Get-PngBytes 512))

# ICO with PNG-compressed entries (Windows Vista and later).
$sizes = 16, 24, 32, 48, 64, 128, 256
$pngs = $sizes | ForEach-Object { , (Get-PngBytes $_) }
$ms = New-Object System.IO.MemoryStream; $w = New-Object System.IO.BinaryWriter $ms
$w.Write([uint16]0); $w.Write([uint16]1); $w.Write([uint16]$sizes.Count)
$offset = 6 + 16 * $sizes.Count
for ($i = 0; $i -lt $sizes.Count; $i++) {
    $d = if ($sizes[$i] -ge 256) { 0 } else { $sizes[$i] }
    $w.Write([byte]$d); $w.Write([byte]$d); $w.Write([byte]0); $w.Write([byte]0)
    $w.Write([uint16]1); $w.Write([uint16]32); $w.Write([uint32]$pngs[$i].Length); $w.Write([uint32]$offset)
    $offset += $pngs[$i].Length
}
$pngs | ForEach-Object { $w.Write($_) }
$w.Flush(); [IO.File]::WriteAllBytes((Join-Path $out 'icon.ico'), $ms.ToArray())

# ICNS with PNG entries: ic07 128, ic08 256, ic09 512, ic10 1024 (big-endian lengths).
function BE([uint32]$v) { $b = [BitConverter]::GetBytes($v); [Array]::Reverse($b); , $b }
$entries = @(@('ic07', 128), @('ic08', 256), @('ic09', 512), @('ic10', 1024))
$body = New-Object System.IO.MemoryStream
foreach ($e in $entries) {
    $png = Get-PngBytes $e[1]
    $body.Write([Text.Encoding]::ASCII.GetBytes($e[0]), 0, 4)
    $len = BE ($png.Length + 8); $body.Write($len, 0, 4)
    $body.Write($png, 0, $png.Length)
}
$icns = New-Object System.IO.MemoryStream
$icns.Write([Text.Encoding]::ASCII.GetBytes('icns'), 0, 4)
$total = BE ($body.Length + 8); $icns.Write($total, 0, 4)
$body.WriteTo($icns)
[IO.File]::WriteAllBytes((Join-Path $out 'icon.icns'), $icns.ToArray())
Get-ChildItem $out | Select-Object Name, Length
