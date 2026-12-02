# TTS Bridge Verification Script
$ErrorActionPreference = "Stop"

Write-Host ""
Write-Host "TTS Bridge Verification" -ForegroundColor Cyan
Write-Host "======================" -ForegroundColor Cyan
Write-Host ""

$pass = 0
$fail = 0

# Check files
$files = @(
    "docs/tts_shim.js",
    "docs/android-tts-bridge.js",
    "docs/index.html",
    "docs/test-tts.html",
    "docs/index.html.backup"
)

Write-Host "File Check:" -ForegroundColor Yellow
foreach ($file in $files) {
    if (Test-Path $file) {
        Write-Host "  OK: $file" -ForegroundColor Green
        $pass++
    } else {
        Write-Host "  FAIL: $file" -ForegroundColor Red
        $fail++
    }
}

Write-Host ""

# Check index.html content
Write-Host "Content Check:" -ForegroundColor Yellow
$html = Get-Content "docs/index.html" -Raw -Encoding UTF8

if ($html -match 'tts_shim\.js') {
    Write-Host "  OK: tts_shim.js found in index.html" -ForegroundColor Green
    $pass++
} else {
    Write-Host "  FAIL: tts_shim.js NOT found in index.html" -ForegroundColor Red
    $fail++
}

if ($html -match 'android-tts-bridge\.js') {
    Write-Host "  OK: android-tts-bridge.js found in index.html" -ForegroundColor Green
    $pass++
} else {
    Write-Host "  FAIL: android-tts-bridge.js NOT found in index.html" -ForegroundColor Red
    $fail++
}

Write-Host ""
Write-Host "==================" -ForegroundColor Cyan
Write-Host "Results:" -ForegroundColor Cyan
Write-Host "  Passed: $pass" -ForegroundColor Green
Write-Host "  Failed: $fail" -ForegroundColor $(if ($fail -eq 0) { "Gray" } else { "Red" })
Write-Host ""

if ($fail -eq 0) {
    Write-Host "SUCCESS! TTS Bridge is properly installed." -ForegroundColor Green
    Write-Host ""
    Write-Host "Next steps:" -ForegroundColor Cyan
    Write-Host "  1. Build APK" -ForegroundColor Gray
    Write-Host "  2. Test on Android device" -ForegroundColor Gray
    Write-Host "  3. Open Chrome DevTools (chrome://inspect)" -ForegroundColor Gray
    Write-Host "  4. Run: testAndroidTTS('hello')" -ForegroundColor Gray
    Write-Host ""
    exit 0
} else {
    Write-Host "FAILED! Some checks did not pass." -ForegroundColor Red
    Write-Host "Run: powershell -File docs/inject-tts-simple.ps1" -ForegroundColor Yellow
    Write-Host ""
    exit 1
}
