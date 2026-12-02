# ✅ WatchMic Vosk - Test Kontrol Listesi

## 📦 Derleme Öncesi

- [ ] Vosk modeli hazır: `c:\File-main\vosk-model-small-tr-0.3`
- [ ] Model dosyaları tam:
  - [ ] `final.mdl` (en büyük dosya, ~35 MB)
  - [ ] `Gr.fst`
  - [ ] `HCLr.fst`
  - [ ] `mfcc.conf`
  - [ ] `ivector/` klasörü ve içindeki dosyalar
- [ ] Android Studio / Gradle yüklü
- [ ] JDK 17 yüklü

## 🔨 Derleme

```powershell
# Otomatik (önerilen)
.\build-with-vosk.ps1

# Veya manuel
.\setup-vosk-model.ps1
.\gradlew assembleDebug
```

### Derleme Kontrolü

- [ ] Model assets'a kopyalandı: `app\src\main\assets\vosk-model-small-tr-0.3\`
- [ ] Gradle başarılı: "BUILD SUCCESSFUL"
- [ ] APK oluşturuldu: `app\build\outputs\apk\debug\app-debug.apk`
- [ ] APK boyutu: ~45-55 MB (normal!)

## 📱 Kurulum

```powershell
# USB ile
adb install -r app\build\outputs\apk\debug\app-debug.apk

# Veya APK'yı telefona gönderin ve manuel yükleyin
```

### Kurulum Kontrolü

- [ ] Uygulama yüklendi
- [ ] İkon görünüyor: "WatchMic Vosk"
- [ ] İzinler isteniyor:
  - [ ] Mikrofon
  - [ ] Bluetooth
  - [ ] Bildirimler
  - [ ] Çağrılar

## 🎤 İlk Çalıştırma Testi

1. **Ana Ekran**
   - [ ] "Hazırlık" kartı görünüyor
   - [ ] 4 adım işaretli: ✅✅✅✅

2. **Sesli Asistan Ekranı**
   - [ ] "🎤 Sesli Asistan (Vosk Offline)" başlığı
   - [ ] "Oturumu Başlat" butonu
   - [ ] 3-5 saniye bekle

3. **Vosk Model Kontrolü**
   - [ ] Log'da "VoskRecognizer: Model yükleniyor..." mesajı
   - [ ] Log'da "✅ Model başarıyla yüklendi!" mesajı
   - [ ] Ekranda "✅ Offline Vosk aktif" mesajı

**ÖNEMLİ:** Model yüklenmezse:
```bash
adb logcat -s VoskRecognizer WatchMic
```
Hata mesajlarını kontrol edin.

## 🔊 Ses Tanıma Testi

### Bluetooth SCO Kontrolü

1. **Saat Bağlantısı**
   - [ ] Redmi Watch Bluetooth bağlı
   - [ ] "Asel" kişisi oluşturulmuş (numara: 0000)
   - [ ] Saatte sık kullanılanlarda "Asel" var

2. **Oturum Başlat**
   - [ ] "Oturumu Başlat" butonuna bas
   - [ ] Log: "Çağrının aktif olması bekleniyor..."
   - [ ] Log: "Çağrı aktif durumda (500ms)"
   - [ ] Log: "SCO giriş cihazı: Redmi Watch..."

3. **AudioRecord Kontrolü**
   - [ ] Log: "Kayıt başladı"
   - [ ] Log: "sn 1: rms=XXX peak=XXX"
   - [ ] Peak değeri > 300 (saat mikrofonuna konuş)

4. **Vosk Kontrolü**
   - [ ] Log: "AudioRecord aktif, Vosk Offline Recognition başlatılıyor"
   - [ ] Log: "✅ Tanıma başlatıldı (Offline Mode)"

### Konuşma Tanıma

1. **Saat Mikrofonuna Konuş: "Merhaba"**
   - [ ] Log: "🎤 Vosk partial: mer..."
   - [ ] Log: "🎤 Vosk partial: merhaba"
   - [ ] Log: "✅ Tanındı: merhaba"
   - [ ] WebView: "İşleniyor: merhaba"
   - [ ] TTS: "Merhaba! Nasıl yardımcı olabilirim?"

2. **Test Komutları**
   - [ ] "Saat kaç?" → Saat söylenir
   - [ ] "Tarih" → Tarih söylenir
   - [ ] "Kapat" → Oturum kapanır

## 🚫 İnternet Testi (OFFLINE)

**Önemli:** Vosk internet gerektirmez!

1. **Uçak Modunu Aç**
   - [ ] WiFi kapalı
   - [ ] Mobil veri kapalı
   - [ ] Sadece Bluetooth açık

2. **Vosk Çalışıyor mu?**
   - [ ] "Oturumu Başlat"
   - [ ] "Merhaba" de
   - [ ] ✅ Tanıdı! (Offline çalışıyor!)

3. **Fallback Test**
   - [ ] Vosk modelini sil (test için)
   - [ ] İnternet aç
   - [ ] Log: "⚠️ Vosk henüz hazır değil, WebView Speech API kullanılıyor"
   - [ ] WebView Speech API çalışıyor (online)

## 📊 Performans Testi

### Hız

- [ ] İlk kelime gecikmesi < 500ms
- [ ] Partial results < 200ms aralıklarla
- [ ] Final result < 1 saniye

### Kaynak Kullanımı

```bash
# CPU
adb shell top -n 1 | findstr watchmic

# Bellek
adb shell dumpsys meminfo app.asel.watchmic
```

- [ ] CPU < 25%
- [ ] Bellek < 100 MB
- [ ] Pil tüketimi makul (10 dk'da ~5%)

## 🐛 Sorun Giderme

### Model Yüklenemedi

**Log:** "Vosk modeli bulunamadı"

Çözüm:
```powershell
.\setup-vosk-model.ps1
.\gradlew clean assembleDebug
```

### Tanıma Çalışmıyor

**Log:** "Vosk model yükleme hatası"

Kontrol:
1. `app\src\main\assets\vosk-model-small-tr-0.3\final.mdl` var mı?
2. Dosya boyutu ~35 MB mi?
3. Model bozuk mu? Tekrar kopyala

### Ses Alınmıyor

**Log:** "peak=7" (çok düşük)

Çözüm:
1. Çağrıyı SAATTE aç (telefonda değil!)
2. Ses seviyesini maksimuma çıkar
3. Bluetooth SCO bağlı mı kontrol et

### APK Çok Büyük

Normal! Vosk modeli ~40 MB

Çözüm:
- Küçük model kullan (ama tanıma kalitesi düşer)
- Veya modeli external storage'dan yükle (ilk açılışta indir)

## ✅ Final Checklist

Tüm testler başarılı ise:

- [ ] ✅ Vosk modeli yüklendi
- [ ] ✅ Offline çalışıyor (internet yok)
- [ ] ✅ Saat mikrofonu çalışıyor (peak > 300)
- [ ] ✅ Tanıma doğru (Türkçe)
- [ ] ✅ TTS yanıt veriyor
- [ ] ✅ Performans iyi (CPU < 25%, bellek < 100 MB)
- [ ] ✅ Fallback çalışıyor (Vosk yoksa WebView)

## 🎉 Başarılı!

Artık tamamen offline saatle konuşabilirsiniz!

**Sonraki adımlar:**
1. GitHub'a push edin
2. Release oluşturun
3. APK'yı paylaşın

---

**Test tarihi:** _______________

**Tester:** _______________

**Sonuç:** [ ] BAŞARILI [ ] BAŞARISIZ

**Notlar:**
