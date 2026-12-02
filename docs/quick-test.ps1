# ===================================================================
# TTS Bridge Quick Test
# ===================================================================
# Bu script TTS bridge'in doğru kurulduğunu test eder
# ===================================================================

$ErrorActionPreference = "Stop"

Write-Host ""
Write-Host "🧪 TTS Bridge Quick Test" -ForegroundColor Cyan
Write-Host "========================" -ForegroundColor Cyan
Write-Host ""

$testsPassed = 0
$testsFailed = 0

function Test-FileExists($path, $description) {
    Write-Host "  Kontrol: $description... " -NoNewline -ForegroundColor Gray
    if (Test-Path $path) {
        Write-Host "✅ OK" -ForegroundColor Green
        return $true
    } else {
        Write-Host "❌ FAIL" -ForegroundColor Red
        return $false
    }
}

function Test-FileContains($path, $pattern, $description) {
    Write-Host "  Kontrol: $description... " -NoNewline -ForegroundColor Gray
    if (Test-Path $path) {
        $content = Get-Content $path -Raw
        if ($content -match $pattern) {
            Write-Host "✅ OK" -ForegroundColor Green
            return $true
        } else {
            Write-Host "❌ FAIL" -ForegroundColor Red
            Write-Host "    Pattern bulunamadı: $pattern" -ForegroundColor Yellow
            return $false
        }
    } else {
        Write-Host "❌ FAIL (dosya yok)" -ForegroundColor Red
        return $false
    }
}

# Test 1: Dosya varlığı
Write-Host "📁 Dosya Testleri:" -ForegroundColor Yellow
Write-Host ""

$tests = @(
    @("docs/tts_shim.js", "tts_shim.js mevcut"),
    @("docs/android-tts-bridge.js", "android-tts-bridge.js mevcut"),
    @("docs/index.html", "index.html mevcut"),
    @("docs/test-tts.html", "test-tts.html mevcut"),
    @("docs/ANDROID_TTS_FIX.md", "Döküman mevcut"),
    @("docs/index.html.backup", "Backup mevcut")
)

foreach ($test in $tests) {
    if (Test-FileExists $test[0] $test[1]) {
        $testsPassed++
    } else {
        $testsFailed++
    }
}

Write-Host ""

# Test 2: index.html içeriği
Write-Host "🔍 İçerik Testleri:" -ForegroundColor Yellow
Write-Host ""

if (Test-FileContains "docs/index.html" 'tts_shim\.js' "index.html TTS shim içeriyor") {
    $testsPassed++
} else {
    $testsFailed++
}

if (Test-FileContains "docs/index.html" 'android-tts-bridge\.js' "index.html TTS bridge içeriyor") {
    $testsPassed++
} else {
    $testsFailed++
}

if (Test-FileContains "docs/index.html" '<head>' "index.html geçerli HTML") {
    $testsPassed++
} else {
    $testsFailed++
}

Write-Host ""

# Test 3: Script sıralaması
Write-Host "📋 Sıralama Testi:" -ForegroundColor Yellow
Write-Host ""

Write-Host "  Kontrol: TTS scriptleri <head> sonrasında... " -NoNewline -ForegroundColor Gray
$html = Get-Content "docs/index.html" -Raw
$headPos = $html.IndexOf("<head>")
$shimPos = $html.IndexOf("tts_shim.js")
$bridgePos = $html.IndexOf("android-tts-bridge.js")

if ($headPos -lt $shimPos -and $shimPos -lt $bridgePos) {
    Write-Host "✅ OK" -ForegroundColor Green
    $testsPassed++
} else {
    Write-Host "❌ FAIL" -ForegroundColor Red
    Write-Host "    Scriptler yanlış sırada! Pozisyonlar: head=$headPos, shim=$shimPos, bridge=$bridgePos" -ForegroundColor Yellow
    $testsFailed++
}

Write-Host ""

# Özet
Write-Host "════════════════════════════" -ForegroundColor Cyan
Write-Host "TEST SONUÇLARI" -ForegroundColor Cyan
Write-Host "════════════════════════════" -ForegroundColor Cyan
Write-Host ""
Write-Host "  ✅ Başarılı: $testsPassed" -ForegroundColor Green
Write-Host "  ❌ Başarısız: $testsFailed" -ForegroundColor $(if ($testsFailed -eq 0) { "Gray" } else { "Red" })
Write-Host ""

if ($testsFailed -eq 0) {
    Write-Host "🎉 TÜM TESTLER BAŞARILI!" -ForegroundColor Green
    Write-Host ""
    Write-Host "Sonraki adımlar:" -ForegroundColor Cyan
    Write-Host "  1. Android cihazda test edin" -ForegroundColor Gray
    Write-Host "  2. Chrome DevTools'da console loglarını kontrol edin" -ForegroundColor Gray
    Write-Host "  3. testAndroidTTS('test') fonksiyonunu çalıştırın" -ForegroundColor Gray
    Write-Host ""
    exit 0
} else {
    Write-Host "⚠️ BAZI TESTLER BAŞARISIZ!" -ForegroundColor Yellow
    Write-Host ""
    Write-Host "Çözüm:" -ForegroundColor Cyan
    Write-Host "  1. inject-tts-simple.ps1 script'ini tekrar çalıştırın" -ForegroundColor Gray
    Write-Host "  2. Eksik dosyaları manuel kopyalayın" -ForegroundColor Gray
    Write-Host "  3. ANDROID_TTS_FIX.md dökümanını okuyun" -ForegroundColor Gray
    Write-Host ""
    exit 1
}
