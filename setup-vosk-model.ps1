# Vosk modelini APK'ya hazirla
# Bu script Vosk modelini app/src/main/assets dizinine kopyalar

$ErrorActionPreference = "Stop"

Write-Host ">> Vosk Model Kurulum Scripti" -ForegroundColor Cyan
Write-Host "================================" -ForegroundColor Cyan

# Model kaynak yolu
$sourceModel = "c:\File-main\vosk-model-small-tr-0.3"

# Hedef yol (assets içine)
$targetAssets = "app\src\main\assets\vosk-model-small-tr-0.3"

# Model var mi kontrol et
if (-not (Test-Path $sourceModel)) {
    Write-Host "[HATA] Vosk modeli bulunamadi!" -ForegroundColor Red
    Write-Host "   Beklenen yol: $sourceModel" -ForegroundColor Yellow
    Write-Host ""
    Write-Host "Cozum:" -ForegroundColor Yellow
    Write-Host "  1. vosk-model-small-tr-0.3.zip dosyasini indirin" -ForegroundColor Gray
    Write-Host "  2. c:\File-main\ dizinine cikart" -ForegroundColor Gray
    exit 1
}

Write-Host "[OK] Model bulundu: $sourceModel" -ForegroundColor Green

# Assets dizinini olustur
$assetsDir = "app\src\main\assets"
if (-not (Test-Path $assetsDir)) {
    Write-Host "[INFO] Assets dizini olusturuluyor..." -ForegroundColor Yellow
    New-Item -ItemType Directory -Path $assetsDir -Force | Out-Null
}

# Eski modeli temizle
if (Test-Path $targetAssets) {
    Write-Host "[INFO] Eski model siliniyor..." -ForegroundColor Yellow
    Remove-Item -Path $targetAssets -Recurse -Force
}

# Yeni modeli kopyala
Write-Host "[INFO] Model kopyalaniyor (bu biraz zaman alabilir)..." -ForegroundColor Yellow
Copy-Item -Path $sourceModel -Destination $targetAssets -Recurse -Force

# Dosya sayisini kontrol et
$fileCount = (Get-ChildItem -Path $targetAssets -Recurse -File).Count
Write-Host "[OK] Kopyalama tamamlandi! ($fileCount dosya)" -ForegroundColor Green

# Model boyutunu goster
$modelSize = (Get-ChildItem -Path $targetAssets -Recurse | Measure-Object -Property Length -Sum).Sum / 1MB
Write-Host "[INFO] Model boyutu: $([math]::Round($modelSize, 2)) MB" -ForegroundColor Cyan

Write-Host ""
Write-Host "[SUCCESS] Vosk modeli basariyla hazirlandi!" -ForegroundColor Green
Write-Host ""
Write-Host "Sonraki adim:" -ForegroundColor Yellow
Write-Host "  .\gradlew assembleDebug" -ForegroundColor Cyan
Write-Host ""
Write-Host "NOT: APK boyutu ~40-50 MB olacak (model dahil)" -ForegroundColor Gray
