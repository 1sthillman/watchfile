# WatchMic - Saat Sesli Asistan

**Akıllı saatinizin mikrofonunu kullanarak sesli komutlar verin!**

Bu proje, Redmi Watch (ve uyumlu akıllı saatler) mikrofonunu Bluetooth SCO üzerinden kullanarak sesli asistan sistemi sağlar.

## ✨ Özellikler

- 🎤 **Saat Mikrofonu** - Redmi Watch mikrofonundan sesli komut alın
- 🗣️ **Türkçe Sesli Asistan** - Yerel Türkçe speech recognition ve TTS
- 📱 **Tam Entegrasyon** - Android app + Web teknolojisi
- 🔊 **Çift Yönlü Ses** - Saatten konuşun, saatte cevabı duyun
- ⚡ **Hızlı Yanıt** - ~1 saniyede bağlantı kurulur

## 🚀 Kurulum

### APK İndirme

1. [Releases](https://github.com/YOUR_USERNAME/watchmic/releases) sayfasından en son APK'yı indirin
2. Veya GitHub Actions'dan otomatik build edilen APK'yı indirin

### Manuel Build (Windows)</h2>

```powershell
git clone https://github.com/YOUR_USERNAME/watchmic.git
cd watchmic
.\gradlew assembleDebug
```

APK: `app\build\outputs\apk\debug\app-debug.apk`

## 📱 Uygulama Kullanımı

### 1. İlk Kurulum

Uygulamayı açın ve "Hazırlık" kartındaki 4 adımı tamamlayın:

- ✅ Mikrofon, Bluetooth ve bildirim izinleri
- ✅ Çağrı yönlendirme rolü
- ✅ Pil optimizasyonu kapalı
- ✅ Telecom hesabı kayıtlı

**Xiaomi/HyperOS için:**
- Ayarlar > Uygulamalar > WatchMic
- "Otomatik başlat" açık
- "Pil tasarrufu" → Kısıtlama yok
- "Arka planda açılan pencereler" izni açık

### 2. Saat Ayarları

1. Telefonda **"Asel"** kişisi oluşturun (numara: 0000)
2. Mi Fitness'ta saatin arama ayarlarından bu kişiyi **sık kullanılanlara** ekleyin

### 3. Sesli Asistan Kullanımı

#### Yöntem 1: Uygulamadan
1. Ana ekranda **"🎤 Sesli Asistan"** butonuna basın
2. **"Oturumu Başlat"** butonuna tıklayın
3. Saat mikrofonuna konuşun
4. Cevapları saatin hoparlöründen duyun

#### Yöntem 2: Saatten (Otomatik)
1. Saatte **"Asel"** kişisine dokunun
2. Çağrı otomatik olarak açılır (~1 saniye)
3. Sesli asistan aktif olur
4. Komutlarınızı verin

## 🎯 Sesli Komutlar

```
"Merhaba" → Karşılama mesajı
"Saat kaç?" → Şu anki saat
"Tarih" → Bugünün tarihi
"Kapat" / "Durdur" → Oturumu sonlandır
```

## 🔧 Nasıl Çalışıyor?

```
┌──────────────┐
│  Redmi Watch │
│  Mikrofon    │
└──────┬───────┘
       │ Bluetooth SCO
       ▼
┌──────────────┐
│   Android    │
│ AudioRecord  │
└──────┬───────┘
       │
       ▼
┌──────────────┐
│   WebView    │
│ Speech API   │
└──────┬───────┘
       │
       ▼
┌──────────────┐
│   Asistan    │
│   Mantığı    │
└──────┬───────┘
       │
       ▼
┌──────────────┐
│     TTS      │
│  AudioTrack  │
└──────┬───────┘
       │ Bluetooth SCO
       ▼
┌──────────────┐
│  Redmi Watch │
│  Hoparlör    │
└──────────────┘
```

## 📊 Test Sonuçları

### ✅ Başarılı Test (peak=1974)
```
Çağrı aktif durumda (500ms)
Ses seviyesi maksimuma ayarlandı
AudioSource: 7 (VOICE_COMMUNICATION)
SCO giriş cihazı: Redmi Watch 3 Active (type 7)
Kayıt başladı
sn 1: rms=288 peak=1820
sn 2: rms=291 peak=1974 ✅
```

### ❌ Başarısız Test (peak=7)
```
SCO mikrofon tamamen sessiz (peak 7)
Ses seviyesi ayarlanmadı ❌
```

## 🛠️ Teknik Detaylar

- **Min SDK:** Android 12 (API 31)
- **Target SDK:** Android 14 (API 34)
- **Dil:** Kotlin
- **Ses Codec:** 16kHz PCM
- **Bluetooth:** SCO (Synchronous Connection-Oriented)
- **Speech Recognition:** Web Speech API (Türkçe)
- **TTS:** Android TextToSpeech + Web Speech Synthesis

## 📝 Log Kontrolü

```bash
# Canlı logları izle
adb logcat -s WatchMic

# Veya uygulama içi "Günlük" kartından
```

## 🐛 Sorun Giderme

### "Mikrofon sessiz" Hatası
- Ses seviyesi maksimuma ayarlanmış mı kontrol edin
- Saat Bluetooth bağlantısını yeniden kurun
- Uygulamayı kapatıp açın

### "Çağrı açılmıyor"
- Telecom hesabı kayıtlı mı kontrol edin (Hazırlık kartı)
- Çağrı yönlendirme rolü verilmiş mi kontrol edin

### "Speech recognition çalışmıyor"
- İnternet bağlantısını kontrol edin
- Mikrofon izni verilmiş mi kontrol edin
- Chrome WebView güncel mi kontrol edin

## 🤝 Katkıda Bulunma

1. Fork edin
2. Feature branch oluşturun (`git checkout -b feature/amazing`)
3. Commit yapın (`git commit -m 'Add amazing feature'`)
4. Push edin (`git push origin feature/amazing`)
5. Pull Request açın

## 📄 Lisans

MIT License - detaylar için [LICENSE](LICENSE) dosyasına bakın.

## 👨‍💻 Geliştirici

Bu proje [@1sthillman](https://github.com/1sthillman) tarafından geliştirilmiştir.

## 🙏 Teşekkürler

- Sesli asistan web teknolojisi
- Android Telecom API
- Web Speech API

---

**Not:** Bu proje hala geliştirme aşamasındadır. Sesli komut özellikleri sürekli genişletilmektedir.
