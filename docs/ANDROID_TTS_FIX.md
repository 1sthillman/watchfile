# 🔧 Android WebView TTS Fix - Manav Sesli Asistan

## ❌ SORUN

`docs/index.html` dosyası Android WebView'da çalıştırıldığında **TTS (Text-to-Speech) konuşmuyor**.

**Sebep:** `docs/index.html` sadece browser'ın default `window.speechSynthesis` API'sini kullanıyor, ancak Android WebView'da bu API çalışmıyor. Native Android TTS bridge entegrasyonu eksik.

## ✅ ÇÖZÜM

`index.html` dosyasına Android TTS bridge ekleyin.

---

## 📝 ADIMLAR

### 1️⃣ Dosyaları Kopyalayın

Şu iki dosya zaten `docs/` klasöründe mevcut:
- ✅ `tts_shim.js` - Native Android TTS'e yönlendirme
- ✅ `android-tts-bridge.js` - Yardımcı ve test fonksiyonları

### 2️⃣ index.html'e Script Ekleyin

`docs/index.html` dosyasını açın ve **`<head>` tagı içinde, ilk `<script>` tagından ÖNCE** şu satırları ekleyin:

```html
<!doctype html>
<html lang="tr">
<head>
    <meta charset="utf-8">
    
    <!-- ⬇️ BU SATIRLARI EKLEYİN (SIRALAMAYA DİKKAT!) -->
    <script src="tts_shim.js"></script>
    <script src="android-tts-bridge.js"></script>
    <!-- ⬆️ -->
    
    <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
    <title>Manav</title>
    <!-- ... diğer kodlar ... -->
</head>
```

**🔴 ÖNEMLİ:** `tts_shim.js` **mutlaka ilk** yüklenmelidir! Diğer scriptlerden önce.

---

## 🧪 TEST

### Android WebView'da Test:

1. Uygulamayı Android cihazda çalıştırın
2. Chrome DevTools'u bağlayın: `chrome://inspect`
3. Console'u açın
4. Test fonksiyonunu çalıştırın:

```javascript
testAndroidTTS("Merhaba, Android TTS çalışıyor")
```

5. Console loglarını kontrol edin:
```
[TTS Bridge] Android TTS bridge yükleniyor...
[TTS Bridge] Mevcut TTS sesleri: 1
[TTS Bridge] İlk ses: Android TTS (tr-TR) tr-TR
[TTS Bridge] Test fonksiyonu hazır: testAndroidTTS("merhaba")
[TTS Bridge] Test konuşması: Merhaba, Android TTS çalışıyor
[TTS Bridge] Konuşma başladı
[TTS Bridge] Konuşma bitti
```

---

## 🔍 SORUN GİDERME

### "Android bridge bulunamadı" hatası

**Sebep:** Dosya browser'da açılıyor (Android WebView'da değil)

**Çözüm:** Normal. Browser'da native TTS çalışmaz, bu beklenen davranıştır.

---

### "getAvailableVoices() döndü: undefined" hatası

**Sebep:** Android tarafında `Bridge.kt` veya `VoiceEngine.kt` dosyasında `getAvailableVoices()` fonksiyonu eksik veya hatalı

**Çözüm:** 

1. `app/src/main/java/app/asel/watchmic/VoiceEngine.kt` dosyasını kontrol edin
2. `getAvailableVoicesJson()` fonksiyonunun doğru JSON döndürdüğünü doğrulayın
3. `Bridge.kt` veya ilgili Activity'de `@JavascriptInterface` ile expose edildiğinden emin olun

---

### TTS konuşmuyor ama hata yok

**Sebep:** Android TTS engine'i başlatılmamış olabilir

**Çözüm:**

1. `VoiceAssistantActivity.kt` veya ilgili Activity'nin `onCreate()` metodunda şu satırın olduğundan emin olun:

```kotlin
VoiceEngine.init(applicationContext)
```

2. Android cihazda TTS ayarlarını kontrol edin:
   - Ayarlar → Erişilebilirlik → Metin-konuşma çıktısı
   - Tercih edilen engine: "Google Metin Okuma Motoru"
   - Türkçe dil paketi yüklü olmalı

---

## 📁 DOSYA YAPISI

```
docs/
├── index.html                  ← Ana Manav uygulaması
├── tts_shim.js                 ← ✅ Native TTS redirect (assets'tan kopyalandı)
├── android-tts-bridge.js       ← ✅ Yardımcı ve test fonksiyonları (YENİ)
├── ANDROID_TTS_FIX.md          ← Bu döküman
├── manifest.webmanifest
└── sw.js
```

---

## 🎯 FARKLAR: docs/ vs assets/

| Özellik | `app/assets/assistant.html` | `docs/index.html` |
|---------|----------------------------|-------------------|
| **Kullanım** | Sesli asistan (saat mikrofonu) | Manav stok yönetimi |
| **TTS Bridge** | ✅ Var (tts_shim.js yüklü) | ❌ Yok (eklenmesi gerek) |
| **Android Bridge** | ✅ window.Android entegre | ❌ Eksik (eklenmesi gerek) |
| **Vosk** | ✅ Offline konuşma tanıma | ❌ Yok (sadece barkod) |

---

## 💡 ÖNERİ: Otomatik Build Script

Eğer `index.html` dosyası başka bir kaynaktan build ediliyorsa (örn. bir bundler), build script'e şunu ekleyin:

```javascript
// Build sonrası index.html'e TTS scriptlerini ekle
const fs = require('fs');
const html = fs.readFileSync('docs/index.html', 'utf8');

// <head> tag'inin hemen sonrasına TTS scriptlerini ekle
const injected = html.replace(
    /(<head[^>]*>)/i,
    '$1\n    <script src="tts_shim.js"></script>\n    <script src="android-tts-bridge.js"></script>'
);

fs.writeFileSync('docs/index.html', injected);
console.log('✅ TTS bridge enjekte edildi');
```

---

## 📞 DESTEK

Sorun devam ederse:

1. Chrome DevTools console loglarını kontrol edin
2. Logcat çıktısını inceleyin: `adb logcat | grep -i tts`
3. `VoiceEngine` ve `Bridge` Kotlin dosyalarını gözden geçirin

---

**Son güncelleme:** 2 Aralık 2026  
**Versiyon:** 1.0
