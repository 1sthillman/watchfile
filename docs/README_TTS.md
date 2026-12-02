# 🎙️ Android TTS Bridge - Manav Uygulaması

## 📌 Hızlı Başlangıç

Bu klasördeki dosyalar **Manav** uygulamasının Android WebView'da **native TTS** (Text-to-Speech) kullanmasını sağlar.

### Dosyalar:

| Dosya | Açıklama | Durum |
|-------|----------|-------|
| **index.html** | Ana Manav uygulaması | ✅ TTS eklendi |
| **tts_shim.js** | Native Android TTS redirect | ✅ Aktif |
| **android-tts-bridge.js** | Helper fonksiyonları | ✅ Aktif |
| **test-tts.html** | Basit TTS test sayfası | ✅ Test için |
| **ANDROID_TTS_FIX.md** | Detaylı döküman | 📖 Oku |
| **inject-tts-simple.ps1** | Otomatik injection script | 🔧 Build için |

---

## 🚀 Hızlı Test

### 1. Test Sayfasını Aç
Android WebView'da şu URL'yi açın:
```
file:///android_asset/../../docs/test-tts.html
```

Veya:
```kotlin
webView.loadUrl("file:///storage/emulated/0/Download/test-tts.html")
```

### 2. Console'da Test
Chrome DevTools'da (chrome://inspect):
```javascript
testAndroidTTS("Merhaba dünya")
```

### 3. Manav Uygulamasında Test
`index.html` açıldığında sesli asistan otomatik çalışacak.

---

## 🔧 Nasıl Çalışır?

### Browser'da (Standalone):
```
Manav JS → window.speechSynthesis → Browser TTS → 🔊 Ses
```

### Android WebView'da (Native TTS):
```
Manav JS → window.speechSynthesis 
         ↓ (tts_shim.js intercept)
      window.Android.playAudio() 
         ↓ (Bridge.kt)
      VoiceEngine.speak()
         ↓
      Android TTS → 🔊 Ses
```

---

## 📋 Gereksinimler

### Kotlin Tarafı (Android):

1. **VoiceEngine.kt** - Android TTS Engine
   ```kotlin
   object VoiceEngine {
       fun init(context: Context)
       fun speak(text: String)
       fun stop()
       fun getAvailableVoicesJson(): String
   }
   ```

2. **Bridge.kt** veya Activity - JavaScript Interface
   ```kotlin
   inner class AndroidBridge {
       @JavascriptInterface
       fun playAudio(text: String) {
           VoiceEngine.speak(text)
       }
       
       @JavascriptInterface
       fun getAvailableVoices(): String {
           return VoiceEngine.getAvailableVoicesJson()
       }
   }
   ```

3. **WebView Ayarları**
   ```kotlin
   webView.settings.javaScriptEnabled = true
   webView.addJavascriptInterface(AndroidBridge(), "Android")
   ```

### HTML Tarafı:

```html
<head>
    <!-- SIRALAMAYA DİKKAT! -->
    <script src="tts_shim.js"></script>
    <script src="android-tts-bridge.js"></script>
    <!-- Diğer scriptler -->
</head>
```

---

## 🧪 Test Checklist

- [ ] `test-tts.html` Android WebView'da açılıyor
- [ ] Console'da "Android TTS Bridge tespit edildi" yazıyor
- [ ] `testAndroidTTS("test")` çalışıyor
- [ ] Cihazdan ses çıkıyor
- [ ] `index.html` Manav uygulamasında TTS çalışıyor
- [ ] Chrome DevTools bağlanıyor (chrome://inspect)

---

## ⚙️ Build & Deploy

### Manuel Deployment:

1. **Dosyaları Kopyala:**
   ```bash
   cp docs/tts_shim.js app/src/main/assets/
   cp docs/android-tts-bridge.js app/src/main/assets/
   cp docs/index.html app/src/main/assets/
   ```

2. **APK Build:**
   ```bash
   ./gradlew assembleDebug
   ```

3. **Install & Test:**
   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   adb logcat | grep -i tts
   ```

### Otomatik Build Script:

PowerShell:
```powershell
cd docs
.\inject-tts-simple.ps1
```

Node.js:
```javascript
const fs = require('fs');
const html = fs.readFileSync('docs/index.html', 'utf8');

if (!html.includes('tts_shim.js')) {
    const injected = html.replace(
        /(<head[^>]*>)/i,
        '$1\n<script src="tts_shim.js"></script>\n<script src="android-tts-bridge.js"></script>\n'
    );
    fs.writeFileSync('docs/index.html', injected);
    console.log('✅ TTS bridge injected');
}
```

---

## 🐛 Sorun Giderme

### "Android bridge bulunamadı"
**Sebep:** Browser'da açılıyor  
**Çözüm:** Android WebView'da test edin

### TTS konuşmuyor
**Kontroller:**
1. `VoiceEngine.init()` çağrıldı mı?
2. Android TTS ayarları doğru mu?
3. `window.Android` tanımlı mı?
4. Console'da hata var mı?

### "getAvailableVoices() undefined"
**Sebep:** Kotlin tarafında fonksiyon eksik  
**Çözüm:** `VoiceEngine.kt` dosyasını kontrol edin

### Sesler yüklenmiyor
**Çözüm:**
```javascript
// Manuel yeniden yükleme
window.speechSynthesis.getVoices();

// voiceschanged event dinle
window.speechSynthesis.addEventListener('voiceschanged', () => {
    console.log('Sesler yüklendi:', window.speechSynthesis.getVoices());
});
```

---

## 📚 Referanslar

### Dosyalar:
- [ANDROID_TTS_FIX.md](./ANDROID_TTS_FIX.md) - Detaylı fix dökümanı
- [TTS_FIX_SUMMARY.md](../TTS_FIX_SUMMARY.md) - Özet rapor
- [tts_shim.js](./tts_shim.js) - TTS shim kaynak kodu
- [android-tts-bridge.js](./android-tts-bridge.js) - Helper fonksiyonlar

### Web APIs:
- [Web Speech API](https://developer.mozilla.org/en-US/docs/Web/API/Web_Speech_API)
- [SpeechSynthesis](https://developer.mozilla.org/en-US/docs/Web/API/SpeechSynthesis)
- [Android WebView JavaScript Interface](https://developer.android.com/guide/webapps/webview)

### Android APIs:
- [TextToSpeech](https://developer.android.com/reference/android/speech/tts/TextToSpeech)
- [WebView](https://developer.android.com/reference/android/webkit/WebView)

---

## 📞 Destek

Sorularınız için:

1. **Console loglarını** kontrol edin (Chrome DevTools)
2. **Logcat çıktısını** inceleyin: `adb logcat | grep -i tts`
3. **Test sayfasını** kullanın: `test-tts.html`
4. **Dökümanları** okuyun: `ANDROID_TTS_FIX.md`

---

**Son güncelleme:** 2 Aralık 2026  
**Versiyon:** 1.0  
**Durum:** ✅ Çalışıyor
