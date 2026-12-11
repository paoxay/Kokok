param(
    [string]$ProjectRoot = "D:\api\kokok\taxsee-analysis"
)

$ErrorActionPreference = "Stop"

$source = Join-Path $PSScriptRoot "decoded\smali_classes2\om\j.smali"
$target = Join-Path $ProjectRoot "decoded\smali_classes2\om\j.smali"
$backup = "$target.before-local-rating-test.bak"

if (!(Test-Path $source)) { throw "Patched source not found: $source" }
if (!(Test-Path $target)) { throw "Target file not found: $target" }

if (!(Test-Path $backup)) {
    Copy-Item $target $backup
    Write-Host "Backup created: $backup"
}

Copy-Item $source $target -Force
Write-Host "Patched: $target"
Write-Host "LOCAL TEST: DriverRating TOTAL_RANG -> 0.99 after real response, before JSON parsing."
Write-Host "Description is marked [LOCAL TEST]. No server-side value is written."
