# Android TTS Bridge Injector - Simple Version
$ErrorActionPreference = "Stop"

Write-Host ""
Write-Host "Android TTS Bridge Injector" -ForegroundColor Cyan
Write-Host "===========================" -ForegroundColor Cyan
Write-Host ""

# File paths
$indexPath = "docs/index.html"
$backupPath = "docs/index.html.backup"

# Check if files exist
if (-not (Test-Path $indexPath)) {
    Write-Host "ERROR: $indexPath not found!" -ForegroundColor Red
    exit 1
}

if (-not (Test-Path "docs/tts_shim.js")) {
    Write-Host "ERROR: docs/tts_shim.js not found!" -ForegroundColor Red
    exit 1
}

if (-not (Test-Path "docs/android-tts-bridge.js")) {
    Write-Host "ERROR: docs/android-tts-bridge.js not found!" -ForegroundColor Red
    exit 1
}

Write-Host "Required files found" -ForegroundColor Green
Write-Host ""

# Read index.html
Write-Host "Reading $indexPath..." -ForegroundColor Cyan
$content = [System.IO.File]::ReadAllText($indexPath, [System.Text.Encoding]::UTF8)

# Check if already injected
if ($content -match 'tts_shim\.js') {
    Write-Host "TTS shim already injected! Skipping." -ForegroundColor Yellow
    exit 0
}

# Backup
Write-Host "Creating backup: $backupPath" -ForegroundColor Cyan
Copy-Item $indexPath $backupPath -Force
Write-Host "Backup created" -ForegroundColor Green
Write-Host ""

# Inject TTS scripts
Write-Host "Injecting TTS bridge..." -ForegroundColor Cyan

$injection = @"
<!-- Android TTS Bridge -->
<script src="tts_shim.js"></script>
<script src="android-tts-bridge.js"></script>
<!-- /TTS Bridge -->

"@

# Replace after <head> tag
$newContent = $content -replace '(<head[^>]*>)', "`$1`n$injection"

# Check if replacement worked
if ($newContent -eq $content) {
    Write-Host "ERROR: <head> tag not found!" -ForegroundColor Red
    exit 1
}

# Save
Write-Host "Saving changes..." -ForegroundColor Cyan
[System.IO.File]::WriteAllText($indexPath, $newContent, [System.Text.Encoding]::UTF8)
Write-Host "Changes saved" -ForegroundColor Green
Write-Host ""

Write-Host "=============================" -ForegroundColor Green
Write-Host "TTS BRIDGE SUCCESSFULLY ADDED!" -ForegroundColor Green
Write-Host "=============================" -ForegroundColor Green
Write-Host ""
Write-Host "Test:" -ForegroundColor Cyan
Write-Host "  1. Run app on Android" -ForegroundColor Gray
Write-Host "  2. Open Chrome DevTools console" -ForegroundColor Gray
Write-Host "  3. Run: testAndroidTTS('hello')" -ForegroundColor Gray
Write-Host ""
Write-Host "Rollback:" -ForegroundColor Yellow
Write-Host "  Copy-Item $backupPath $indexPath" -ForegroundColor Gray
Write-Host ""
