# WatchMic - Vosk ile Tam Derleme Scripti
# Bu script tüm işlemleri otomatik yapar

$ErrorActionPreference = "Stop"

Write-Host ""
Write-Host "🚀 WatchMic Vosk APK Derleme" -ForegroundColor Cyan
Write-Host "================================" -ForegroundColor Cyan
Write-Host ""

# Adım 1: Vosk modelini hazırla
Write-Host "📦 Adım 1/3: Vosk modeli hazırlanıyor..." -ForegroundColor Yellow
& .\setup-vosk-model.ps1
if ($LASTEXITCODE -ne 0) {
    Write-Host "❌ Model hazırlama başarısız!" -ForegroundColor Red
    exit 1
}

Write-Host ""
Write-Host "🔨 Adım 2/3: Gradle derlemesi başlıyor..." -ForegroundColor Yellow
Write-Host "   (Bu 2-5 dakika sürebilir)" -ForegroundColor Gray
Write-Host ""

# Adım 2: Gradle clean
.\gradlew clean

# Adım 3: APK derle
.\gradlew assembleDebug

if ($LASTEXITCODE -eq 0) {
    Write-Host ""
    Write-Host "✅ APK başarıyla derlendi!" -ForegroundColor Green
    Write-Host ""
    
    # APK bilgilerini göster
    $apkPath = "app\build\outputs\apk\debug\app-debug.apk"
    if (Test-Path $apkPath) {
        $apkSize = (Get-Item $apkPath).Length / 1MB
        Write-Host "📱 APK Bilgileri:" -ForegroundColor Cyan
        Write-Host "   Yol: $apkPath" -ForegroundColor Gray
        Write-Host "   Boyut: $([math]::Round($apkSize, 2)) MB" -ForegroundColor Gray
        Write-Host ""
        Write-Host "📦 Adım 3/3: Kurulum" -ForegroundColor Yellow
        Write-Host ""
        Write-Host "Telefona yüklemek için:" -ForegroundColor White
        Write-Host "  adb install -r $apkPath" -ForegroundColor Cyan
        Write-Host ""
        Write-Host "Veya APK'yı telefonunuza manuel olarak gönderin." -ForegroundColor Gray
        Write-Host ""
        Write-Host "✅ Derleme tamamlandı! 🎉" -ForegroundColor Green
    }
} else {
    Write-Host ""
    Write-Host "❌ APK derlenemedi!" -ForegroundColor Red
    Write-Host ""
    Write-Host "Hata loglarını kontrol edin:" -ForegroundColor Yellow
    Write-Host "  .\gradlew assembleDebug --stacktrace" -ForegroundColor Cyan
    exit 1
}
