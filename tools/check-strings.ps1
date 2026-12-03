param(
    [switch]$Baseline
)

$ErrorActionPreference = 'Stop'
$root = (Get-Location).Path
$scopes = @('app/src/main', 'web-admin/src', 'design')
$excludeExts = @('.png', '.jpg', '.jpeg', '.webp', '.ico', '.jar')

$files = foreach ($scope in $scopes) {
    $fullScope = Join-Path $root $scope
    if (Test-Path $fullScope) {
        Get-ChildItem -Path $fullScope -Recurse -File | Where-Object {
            $rel = $_.FullName.Substring($root.Length + 1).Replace('\', '/')
            ($excludeExts -notcontains $_.Extension.ToLowerInvariant()) -and
            ($rel -notmatch '(^|/)(build|node_modules|dist)/') -and
            ($rel -notmatch '\.test\.ts$') -and
            ($rel -notmatch '/test/')
        }
    }
}

function Test-Whitelisted {
    param([string]$RelPath, [int]$LineNumber, [string]$LineText)
    if ($Baseline) { return $false }
    if ($RelPath -eq 'design/ui_strings_standard.md') { return $true }
    if ($RelPath -eq 'design/style_guide.md' -and $LineNumber -eq 140) { return $true }
    if ($LineText -match '^\s*(//|/\*|\*)') { return $true }
    if ($LineText -match 'DeckDetailViewModelTest|fixture') { return $true }
    return $false
}

$termPattern = '(?i)("[^"]*(^|[\s“])Tủ([\s”.,!?:;][^"]*)?"|''[^'']*(^|[\s“])Tủ([\s”.,!?:;][^'']*)?''|bộ thẻ|(?<!đồng\s)(?<!toàn\s)bộ từ)'
$tonePattern = 'xoá|Xoá|huỷ|Huỷ|khoá|Khoá|tuỳ|Tuỳ|tỉ lệ|Tỉ lệ|(^|[\s"''(“])(hoá|Hoá|hoà|Hoà)([\s"'')”.,!?:;]|$)'

$termHits = [System.Collections.Generic.List[string]]::new()
$toneHits = [System.Collections.Generic.List[string]]::new()

foreach ($file in $files) {
    $rel = $file.FullName.Substring($root.Length + 1).Replace('\', '/')
    $lines = Get-Content -Path $file.FullName -Encoding UTF8
    for ($i = 0; $i -lt $lines.Count; $i++) {
        $lineNum = $i + 1
        $line = $lines[$i]
        if (Test-Whitelisted -RelPath $rel -LineNumber $lineNum -LineText $line) {
            continue
        }
        if ([regex]::IsMatch($line, $termPattern)) {
            $termHits.Add("${rel}:${lineNum}: $($line.Trim())")
        }
        if ([regex]::IsMatch($line, $tonePattern)) {
            $toneHits.Add("${rel}:${lineNum}: $($line.Trim())")
        }
    }
}

$failed = $false

Write-Output "== Nhóm 1: Thuật ngữ sai (Tủ, bộ thẻ, bộ từ) =="
if ($termHits.Count -gt 0) {
    $termHits | ForEach-Object { Write-Output $_ }
    Write-Output "--> Phát hiện $($termHits.Count) dòng vi phạm nhóm 1."
    $failed = $true
} else {
    Write-Output "OK: 0 dòng"
}

Write-Output ""
Write-Output "== Nhóm 2: Chuẩn dấu không chuẩn (xoá, huỷ, khoá, tuỳ, tỉ lệ, hoá, hoà) =="
if ($toneHits.Count -gt 0) {
    $toneHits | ForEach-Object { Write-Output $_ }
    Write-Output "--> Phát hiện $($toneHits.Count) dòng vi phạm nhóm 2."
    $failed = $true
} else {
    Write-Output "OK: 0 dòng"
}

if ($failed) { exit 1 } else { exit 0 }
