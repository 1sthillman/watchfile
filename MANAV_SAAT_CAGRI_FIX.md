# MANAV SAAT MİKROFONU ÇAĞRI DÜZELTMESİ ✅

## 🔍 GERÇEK SORUN

**Kullanıcı Şikayeti:** "Asistan butonuna tıklayınca arama başlıyor ama 1 saniye sürmeden kapanıyor!"

**Gerçek Durum:** Arama başlıyor AMA **siz saatte yeşil butona basmadan** (çağrıyı kabul etmeden) kapanıyordu!

### Neden Bu Önemliydi?

**Bluetooth SCO (saat) mikrofonu ve hoparlörü SADECE SAATTE ÇAĞRIYI KABUL ETTİĞİNİZDE aktif olur!**

- ❌ Telefonda `c.answer()` çağrılırsa → Telefon çağrıyı açar, saat mikrofonu **PASİF KALIR**
- ✅ Saatte yeşil butona basarsanız → Saat çağrıyı açar, saat mikrofonu **AKTİF OLUR**

## 🛠️ ÖNCEKİ YANLIŞ YAKLAŞIM

```kotlin
// ❌ YANLIŞ - Telefon tarafında otomatik answer()
Handler(Looper.getMainLooper()).postDelayed({
    c.answer() // Bu telefonda çağrıyı açar, saat mikrofonu aktif olmaz!
}, 300L)
```

**Problem:** Telefon çağrıyı otomatik olarak kabul ediyordu ama bu **saat mikrofonunu aktive etmiyordu**. Bluetooth SCO ses rotası kurulamıyordu.

## ✅ YENİ DOĞRU YAKLAŞIM

```kotlin
// ✅ DOĞRU - Otomatik answer() yok, kullanıcı saatte açacak
Bridge.log("Çağrı zil çalıyor - SAATTE YEŞİL BUTONA BASIN!")
// answer() çağrılmıyor, self-managed call saatte görünecek
```

**Çözüm:** Telefon sadece çağrıyı **başlatır** (incoming call), kullanıcı **saatte yeşil butona basarak kabul eder**.

## 📋 YAPILAN DEĞİŞİKLİKLER

### 1. `TalkConnectionService.kt`
- ❌ Otomatik `answer()` KALDIRILDI
- ✅ Kullanıcı saatte manuel olarak açacak
- Log mesajı: "SAATTE YEŞİL BUTONA BASIN!"

### 2. `TalkService.kt` → `waitForBluetooth()`
- Bekleme timeout'u: **3 saniye → 30 saniye** (kullanıcıya zaman tanındı)
- Her 5 saniyede hatırlatma mesajı: "⌚ SAATTE YEŞİL BUTONA BASIN!"
- 30 saniye içinde açılmazsa oturum sonlanıyor

## 🧪 NASIL TEST EDİLİR?

### Adım 1: Manav Uygulamasını Aç
```
1. Telefonu saate bağlayın (Bluetooth)
2. Manav uygulamasını açın
```

### Adım 2: Asistan Butonuna Tıklayın
```
1. Mikrofon simgesine tıklayın
2. Telefon "asel@watchmic" aramasını başlatır
```

### Adım 3: **ÖNEMLİ! SAATTE ÇAĞRIYI KABUL EDİN**
```
1. Saat ekranında gelen çağrı görünecek
2. ⚠️ YEŞİL BUTONA BASIN (çağrıyı kabul edin)
3. ✅ Saat mikrofonu/hoparlörü aktif olacak
```

### Adım 4: Konuşun
```
1. Saat mikrofonundan konuşun
2. Vosk sizi tanıyacak
3. AI cevap verecek ve ses saat hoparlöründen gelecek
```

## 📊 LOGCAT MESAJLARI

### Başarılı Akış:
```
⏳ SAATTE YEŞİL BUTONA BASIN - Çağrının açılması bekleniyor...
[5 saniye]
⌚ Hala bekliyoruz... SAATTE YEŞİL BUTONA BASIN! (5 saniye)
[Kullanıcı saatte yeşil butona basar]
✅ ÇAĞRI AÇILDI (1200ms) - Saat mikrofonu aktif!
Bluetooth SCO hazırlanıyor...
✅ SCO giriş cihazı: Redmi Watch 3 Active (type 7)
🎤 SÜREKLI KAYIT (10dk) - Vosk offline tanıma aktif
```

### Başarısız Akış (Kullanıcı açmazsa):
```
⏳ SAATTE YEŞİL BUTONA BASIN - Çağrının açılması bekleniyor...
⌚ Hala bekliyoruz... SAATTE YEŞİL BUTONA BASIN! (5 saniye)
⌚ Hala bekliyoruz... SAATTE YEŞİL BUTONA BASIN! (10 saniye)
...
❌ 30000ms içinde çağrı açılmadı! Oturum sonlandırılıyor.
⚠️ Lütfen saatte yeşil butona basarak aramayı kabul edin!
```

## ⚠️ ÖNEMLİ NOTLAR

### 1. Self-Managed Call Davranışı
- Self-managed call'lar **saat ekranında görünür**
- Kullanıcı **manuel olarak kabul etmelidir**
- Otomatik kabul saat mikrofonunu aktive etmez

### 2. Bluetooth SCO Aktivasyonu
- SCO (Synchronous Connection-Oriented) link **sadece saatte çağrı kabul edildiğinde** kurulur
- Telefonda `answer()` çağrılırsa SCO kurulmaz veya hemen kopar
- Bu Android'in Bluetooth ses mimarisinin tasarımıdır

### 3. 30 Saniye Timeout
- Kullanıcıya saatte çağrıyı açması için **30 saniye** süre tanınıyor
- Bu süre içinde açmazsa oturum otomatik olarak sonlanıyor
- Gerekirse bu süre artırılabilir

## 🔧 GELİŞTİRİCİ NOTLARI

### Neden Otomatik Answer() Çalışmıyor?

Android'de **self-managed call**'ların otomatik açılması için:
1. Çağrı telefonda değil **saat cihazında** tetiklenmeli
2. Veya saat Companion Device Management API ile tam entegre olmalı
3. Basit `connection.setActive()` yeterli değil

### Alternatif Çözümler (Denenip Başarısız):
- ❌ `c.answer()` 300ms delay ile → Telefon açıyor, saat mikrofonu pasif
- ❌ `c.answer()` 1000ms delay ile → Aynı sorun
- ❌ `c.setActive()` direkt çağrısı → Saat mikrofonu pasif
- ❌ AudioManager SCO zorla açma → Çağrı olmadan SCO açılmıyor
- ✅ **Kullanıcı saatte manuel açıyor** → Tek çalışan yöntem!

### Gelecek İyileştirmeler:
- Companion Device API entegrasyonu (Android 12+)
- Saat uygulaması geliştirip otomatik açma
- Watch Face complication ile hızlı erişim

## 📞 KULLANICI AKIŞI

```
[TELEFON - MANAV APP]
     ↓
  Butona tıkla
     ↓
TalkService başlat
     ↓
addNewIncomingCall()
     ↓
     ↓
[SAAT EKRANI]  ← Çağrı görünür
     ↓
  👆 YEŞİL BUTON (kullanıcı açar)
     ↓
connection.setActive()
     ↓
Bluetooth SCO aktif
     ↓
🎤 Saat mikrofonu + 🔊 Hoparlör
```

## 🎯 SONUÇ

**Artık Manav uygulamasında saat mikrofonunu kullanmak için:**
1. Asistan butonuna tıklayın
2. **Saatte gelen çağrıyı yeşil butona basarak kabul edin** ⚠️
3. Konuşun ve AI'nın cevaplarını saatte dinleyin

**Bu tasarım gereği böyledir ve Android'in Bluetooth SCO mimarisinin bir gereksinimidir.**
