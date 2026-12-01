# 🎤 WatchMic Sesli Asistan - Kullanım Kılavuzu

## ⚠️ KRİTİK: ÇAĞRIYI SAATTE AÇIN!

**Neden Önemli?**
- Çağrıyı **saat** açarsa → ✅ Saat mikrofonu + hoparlörü kullanılır
- Çağrıyı **telefon** açarsa → ❌ Telefon mikrofonu kullanılır (yanlış!)

## ✨ Artık Sürekli Konuşabilirsiniz!

Oturum **elle kapatana kadar** açık kalır. 6 saniye sınırı yok!

## 🚀 Doğru Kullanım

### Adım 1: Tetikle
- Saatte **"Asel"** kişisine dokun
- VEYA uygulamadan **"Saati çaldır (test)"**

### Adım 2: ZİL ÇALAR ⏰

### Adım 3: SAATTE YEŞİL BUTONA BAS 🟢
**BU ÇOK ÖNEMLİ!** Telefonda değil, **SAATTE** yeşil butona bas!

### Adım 4: Konuş 🗣️
Artık saat mikrofonu aktif! İstediğin kadar konuş!

### Adım 5: Bitir
Uygulamadan **"⏹️ Oturumu Kapat"**

## 🎯 Nasıl Çalışıyor?

```
📱 Saatten "Asel"e dokun
   ↓
⚡ 300ms → Çağrı iptal edilir
   ↓
📞 500ms → Saat geri aranır + Otomatik açılır
   ↓
🎤 Mikrofon AÇIK kalır (10 dk'ya kadar)
   ↓
🗣️ İstediğin zaman konuş
   ↓
🔊 Cevapları saatin hoparlöründen duy
   ↓
♾️  Döngü devam eder...
```

## ⏱️ Oturum Süreleri

- **Maksimum:** 10 dakika
- **Önerilen:** 2-5 dakika (pil tasarrufu)
- **Sessizlik:** 30 saniye sessizlik → uyarı (ama kapanmaz!)

## 🎮 Sesli Komutlar

### Temel Komutlar
- **"Merhaba"** → Karşılama
- **"Saat kaç?"** → Şu anki saat
- **"Tarih"** → Bugünün tarihi
- **"Kapat"** / **"Durdur"** → Oturumu sonlandır

### Gelişmiş Komutlar (Yakında)
- Manav uygulaması komutları
- Hesaplama
- Hatırlatıcı
- ...ve daha fazlası!

## 💡 İpuçları

### ✅ Yapılması Gerekenler
- Saati telefona bağlı tut
- İyi internet bağlantısı (Speech Recognition için)
- Sessiz ortamda konuş (daha iyi tanıma)
- Pil tasarrufunu kapat

### ❌ Yapılmaması Gerekenler
- Çok uzun oturumlar açma (pil biter)
- Gürültülü ortamda kullanma
- Çok hızlı konuşma

## 🔧 Sorun Giderme

### "Oturum kapanıyor"
- ✅ **ÇÖZÜLDÜ!** Artık sürekli açık kalıyor
- Eğer hala kapanıyorsa: "⏹️ Oturumu Kapat" butonunu yanlışlıkla bastın mı?

### "Ses alınmıyor"
1. Log kontrol et: **"sn X: peak=???"**
2. Peak < 50 ise → Saat mikrofonuna daha yakın konuş
3. Peak > 300 ise → ✅ Normal çalışıyor

### "Speech recognition çalışmıyor"
- İnternet bağlantısını kontrol et
- WebView'i güncelle
- Mikrofon iznini kontrol et

## 📊 Log Nasıl Okunur?

```
[02:39:22] Çağrının aktif olması bekleniyor...
[02:39:22] Çağrı aktif durumda (500ms)  ✅
[02:39:22] SCO giriş cihazı: Redmi Watch 3 Active (type 7)  ✅
[02:39:22] Kayıt başladı  ✅
[02:39:22] SESLİ ASİSTAN MODU: Sürekli dinleme aktif  ✅
[02:39:23] sn 1: rms=288 peak=1820  ✅
[02:39:24] sn 2: rms=291 peak=1974  ✅ Mükemmel!
```

### Peak Değerleri
- **< 50:** 🔴 Çok sessiz (sorun var)
- **50-300:** 🟡 Zayıf (daha yüksek sesle konuş)
- **300+:** 🟢 İyi
- **1000+:** 🟢 Mükemmel!

## 🔋 Pil Kullanımı

- **5 dakika oturum:** ~2-3% pil
- **10 dakika oturum:** ~5% pil
- **Optimize edilmiş kullanım:** Konuşma bitince hemen kapat!

## 🎯 En İyi Deneyim İçin

1. ✅ Saati telefona yakın tut (Bluetooth mesafesi)
2. ✅ İyi internet (4G/WiFi)
3. ✅ Sessiz ortam
4. ✅ Oturum bitince kapat
5. ✅ Düzenli olarak log kontrol et

## 📱 GitHub'dan İndir

APK: `app/build/outputs/apk/debug/app-debug.apk`

---

**Artık saatten sürekli konuşabilirsin! 🎉**
