# ===================================================================
# Android TTS Bridge Injector for docs/index.html
# ===================================================================
# Bu script docs/index.html dosyasına TTS shim'lerini otomatik ekler
# 
# Kullanım:
#   pwsh docs/inject-tts.ps1
# ===================================================================

$ErrorActionPreference = "Stop"

Write-Host ""
Write-Host "🔧 Android TTS Bridge Injector" -ForegroundColor Cyan
Write-Host "================================" -ForegroundColor Cyan
Write-Host ""

# Dosya yolları
$indexPath = "docs/index.html"
$backupPath = "docs/index.html.backup"

# Kontrol: index.html var mı?
if (-not (Test-Path $indexPath)) {
    Write-Host "❌ HATA: $indexPath bulunamadı!" -ForegroundColor Red
    Write-Host "   Lütfen proje kök dizininde çalıştırın." -ForegroundColor Yellow
    exit 1
}

# Kontrol: TTS shim dosyaları var mı?
$requiredFiles = @("docs/tts_shim.js", "docs/android-tts-bridge.js")
foreach ($file in $requiredFiles) {
    if (-not (Test-Path $file)) {
        Write-Host "❌ HATA: $file bulunamadı!" -ForegroundColor Red
        Write-Host "   Lütfen önce gerekli dosyaları kopyalayın." -ForegroundColor Yellow
        exit 1
    }
}

Write-Host "✅ Gerekli dosyalar bulundu" -ForegroundColor Green
Write-Host ""

# index.html'i oku
Write-Host "📖 $indexPath okunuyor..." -ForegroundColor Cyan
$content = Get-Content $indexPath -Raw -Encoding UTF8

# Kontrol: TTS shim zaten eklenmiş mi?
if ($content -match 'tts_shim\.js') {
    Write-Host "⚠️  TTS shim zaten eklenmiş! Tekrar eklenmeyecek." -ForegroundColor Yellow
    Write-Host ""
    Write-Host "Eğer yeniden eklemek istiyorsanız:" -ForegroundColor Gray
    Write-Host "  1. index.html içindeki tts_shim.js satırlarını silin" -ForegroundColor Gray
    Write-Host "  2. Bu script'i tekrar çalıştırın" -ForegroundColor Gray
    Write-Host ""
    exit 0
}

# Yedek al
Write-Host "💾 Yedek oluşturuluyor: $backupPath" -ForegroundColor Cyan
Copy-Item $indexPath $backupPath -Force
Write-Host "✅ Yedek oluşturuldu" -ForegroundColor Green
Write-Host ""

# TTS scriptlerini ekle
Write-Host "💉 TTS bridge enjekte ediliyor..." -ForegroundColor Cyan

$injection = @"
<!-- 🎙️ Android TTS Bridge (Native TTS Support) -->
<script src="tts_shim.js"></script>
<script src="android-tts-bridge.js"></script>
<!-- /TTS Bridge -->

"@

# <head> tag'inden sonra ekle
$pattern = '(<head[^>]*>)'
$replacement = "`$1`n$injection"
$newContent = $content -replace $pattern, $replacement

# Kontrol: Değişiklik yapıldı mı?
if ($newContent -eq $content) {
    Write-Host "❌ HATA: <head> tag'i bulunamadı veya injection başarısız!" -ForegroundColor Red
    Write-Host "   index.html formatı beklenmedik olabilir." -ForegroundColor Yellow
    exit 1
}

# Yeni içeriği kaydet
Write-Host "💾 Değişiklikler kaydediliyor..." -ForegroundColor Cyan
Set-Content $indexPath -Value $newContent -Encoding UTF8 -NoNewline
Write-Host "✅ Değişiklikler kaydedildi" -ForegroundColor Green
Write-Host ""

# Özet
Write-Host "════════════════════════════════" -ForegroundColor Green
Write-Host "✅ TTS BRIDGE BAŞARIYLA EKLENDİ!" -ForegroundColor Green
Write-Host "════════════════════════════════" -ForegroundColor Green
Write-Host ""
Write-Host "📋 Eklenen satırlar:" -ForegroundColor Cyan
Write-Host "   script src='tts_shim.js'" -ForegroundColor Gray
Write-Host "   script src='android-tts-bridge.js'" -ForegroundColor Gray
Write-Host ""
Write-Host "🔄 Geri alma:" -ForegroundColor Yellow
Write-Host "   Copy-Item $backupPath $indexPath" -ForegroundColor Gray
Write-Host ""
Write-Host "🧪 Test:" -ForegroundColor Cyan
Write-Host "   1. Uygulamayı Android'de çalıştırın" -ForegroundColor Gray
Write-Host "   2. Chrome DevTools console'da:" -ForegroundColor Gray
Write-Host "      testAndroidTTS('merhaba')" -ForegroundColor Gray
Write-Host ""
Write-Host "📖 Detaylı bilgi: docs/ANDROID_TTS_FIX.md" -ForegroundColor Cyan
Write-Host ""
