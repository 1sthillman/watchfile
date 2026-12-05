# ✅ KRİTİK DÜZELTME: Küçük/Büyük Boy Gramaj Export/Import

## 🚨 SORUN

Kullanıcı Excel'e ürünleri dışa aktarıyordu ancak **küçük/büyük boy gramajları içe aktarıldığında geçmiyordu**. Bu çok kritik bir soruydu çünkü AI'ın en önemli öğrenme verileri kaybędiliyordu.

### Ne Oluyordu:
- Excel export: Sadece **ortalama gram** export ediliyordu
- Excel import: Ortalama değer hem orta hem büyük boy olarak yazılıyordu
- Sonuç: **Orta ve büyük boy arasındaki fark kayboluyordu** ❌

## ✅ ÇÖZÜM

Artık **Orta Boy** ve **Büyük Boy** ayrı sütunlar olarak export/import ediliyor.

### Yeni Excel/CSV Yapısı:

| PLU | Ürün | Barkod | Koli içi | Birim | Fiyat | Min. koli | Tür | **Orta Boy (g)** | **Büyük Boy (g)** | Öğrenilmiş Faktör | Kalibrasyon | Tartım Sayısı | Hata Ortalaması |
|-----|------|--------|----------|-------|-------|-----------|-----|------------------|-------------------|-------------------|-------------|---------------|-----------------|
| 3 | DOMATES | 411... | 6 | kg | | | Standart | **180** | **220** | | | | |
| 19 | DEVECİ ARMUT | 411... | 9 | kg | | | Standart | **250** | **300** | | | | |

## 🔧 Teknik Detaylar

### 1. Export (T_cat fonksiyonu)
**Önce:**
```javascript
const avg = (sz.o && sz.b) ? Math.round(((sz.o||0)+(sz.b||0))/2*10)/10 : (sz.o||sz.b||0);
// Sadece ortalama
```

**Şimdi:**
```javascript
return {
  ortaBoy: sz.o || '',
  buyukBoy: sz.b || '',
  // İkisi de ayrı
}
```

### 2. Import Sütun Algılama (tbl2list)
**Önce:**
```javascript
iAG = ix('ortalama gram', 'avggram', 'tane agirlik')
// Tek sütun
```

**Şimdi:**
```javascript
iOB = ix('orta boy', 'ortaboy', 'orta', 'kucuk')
iBB = ix('buyuk boy', 'buyukboy', 'buyuk')
// İki ayrı sütun
```

### 3. Import Veri Yazma (upsert)
**Önce:**
```javascript
pw.sz.o = o.aiData.avgGram;
pw.sz.b = o.aiData.avgGram;
// İkisine de aynı değer
```

**Şimdi:**
```javascript
if(o.aiData.ortaBoy>0) pw.sz.o = Math.round(o.aiData.ortaBoy*10)/10;
if(o.aiData.buyukBoy>0) pw.sz.b = Math.round(o.aiData.buyukBoy*10)/10;
// Her biri ayrı
```

## 📊 Veri Yapısı

### C.pw[productId] Objesi:
```javascript
{
  sz: {
    o: 180,  // Orta boy gram (küçük)
    b: 220   // Büyük boy gram
  },
  h: [...],  // Tartım geçmişi
  m: 0       // Manuel değer
}
```

## 🧪 Test Senaryoları

### Test 1: Excel Export
1. Uygulamada bazı ürünlerin küçük/büyük boy gramajlarını girin
2. **Excel dışa** yapın
3. ✅ **9. sütun**: Orta Boy (g)
4. ✅ **10. sütun**: Büyük Boy (g)
5. ✅ Değerler **farklı** olmalı (örn: 180 ve 220)

### Test 2: Excel Import
1. Excel'de orta ve büyük boy değerlerini düzenleyin
2. **Ürünleri içe aktar** ile yükleyin
3. ✅ Toast: "X AI verisi yüklendi" görmeli
4. Ürün detayına girin
5. ✅ Orta boy ve büyük boy **doğru değerlerde** olmalı

### Test 3: CSV Export/Import
1. **CSV dışa** yapın
2. Metin editöründe açın
3. ✅ 9. ve 10. sütunda orta/büyük boy olmalı
4. CSV'yi düzenleyip import edin
5. ✅ Değerler doğru yüklenmeli

### Test 4: JSON Yedek
1. **Dosyaya kaydet** ile JSON yedek alın
2. JSON'ı açın
3. ✅ `aiData.pw[id].sz.o` ve `.sz.b` ayrı olmalı
4. Import edin
5. ✅ Her iki değer korunmalı

## 🎯 Kullanıcı Faydaları

### Önce:
- ❌ Orta/büyük boy farkı kayboluyordu
- ❌ AI her ürün için tek gramaj kullanıyordu
- ❌ Tahminler hatalıydı (her zaman ortalama)

### Şimdi:
- ✅ Orta ve büyük boy ayrı export/import ediliyor
- ✅ AI her iki değeri de saklıyor ve kullanıyor
- ✅ Tahminler daha doğru (ürün boyutuna göre)
- ✅ Manuel eğitim mümkün (Excel'de düzenle, yükle)

## 📱 APK Bilgisi

- **Dosya**: `c:\watchmic\app\build\outputs\apk\debug\app-debug.apk`
- **Build**: ✅ Başarılı
- **Commit**: `30b9ba5`
- **Durum**: Telefona yüklendi ✅

## 🚀 Sonraki Test

Şimdi yapın:
1. ✅ Uygulamayı açın
2. ✅ Birkaç ürüne orta/büyük boy girin
3. ✅ **Excel dışa** yapın
4. ✅ 9. ve 10. sütunları kontrol edin
5. ✅ Excel'i düzenleyin
6. ✅ **Ürünleri içe aktar** ile yükleyin
7. ✅ Değerlerin korunduğunu doğrulayın

## 💡 Önemli Notlar

- **Geriye Uyumlu**: Eski "Ortalama Gram" sütunu varsa da çalışır
- **Sütun İsimleri**: "orta boy", "ortaboy", "orta", "küçük" hepsini algılar
- **Eksik Veri**: Sadece biri varsa problem yok, diğeri boş kalır
- **Veri Birleştirme**: Import mevcut verilerle birleşir, üzerine yazmaz

Artık küçük/büyük boy gramajlar tam olarak korunuyor! 🎉
