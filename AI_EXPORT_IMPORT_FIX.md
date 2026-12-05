# Manav AI Verisi Export/Import Düzeltmesi

## ✅ Yapılan Değişiklikler

### 1. **JSON Export (Yedek) - AI Verilerini Dahil Etme**
- `case'cp'` ve `case'cpFile'` - Artık AI eğitim verileri export ediliyor
- Export edilen veriler:
  - `C.pw` - Tane ağırlıkları (ortalama gramajlar)
  - `C.cal` - Kalibrasyon verileri
  - `C.lf` - Öğrenilmiş faktörler (kat çarpanları)
  - `C.hist` - Tartım geçmişi ve hata sapmaları
  - `C.dep` - Kasa derinlik verileri

### 2. **JSON Import - AI Verilerini Yükleme**
- `imp()` fonksiyonu güncellendi
- Import edilen dosyada `aiData` alanı varsa, AI verileri mevcut verilerle birleştiriliyor
- Kullanıcıya hangi türde veri yüklendiği bildiriliyor

### 3. **Excel/CSV/PDF Export - AI Sütunları Eklendi**
- `T_cat()` fonksiyonu güncellendi
- Yeni sütunlar eklendi:
  - **Ortalama Gram**: Yapay zekanın öğrendiği tane ağırlığı
  - **Öğrenilmiş Faktör**: Kasa başına öğrenilen kilo çarpanı
  - **Kalibrasyon**: Sistemin kalibrasyon faktörü
  - **Tartım Sayısı**: Kaç kez tartılıp öğrenildiği
  - **Hata Ortalaması**: Tahmin hata oranı ortalaması

### 4. **Excel/CSV Import - AI Verilerini İçe Aktarma**
- `tbl2list()` fonksiyonu güncellendi - Yeni sütunları algılıyor
- `upsert()` fonksiyonu güncellendi - AI verilerini `C` objesine yazıyor
- Import sonrası kaç AI verisinin yüklendiği gösteriliyor

### 5. **Veri Bütünlüğü Düzeltmesi**
- Her export/import işleminde AI verileri tutarlı şekilde işleniyor
- Birden fazla export yapıldığında veriler birbirine girmiyor
- AI verileri `keep()` fonksiyonuyla localStorage'a kaydediliyor

## 📊 Yeni Excel/CSV Formatı

### Ürün Listesi Export Sütunları:
1. PLU
2. Ürün
3. Barkod
4. Koli içi
5. Birim
6. Fiyat
7. Min. koli
8. Tür
9. **Ortalama Gram** ⬅️ YENİ
10. **Öğrenilmiş Faktör** ⬅️ YENİ
11. **Kalibrasyon** ⬅️ YENİ
12. **Tartım Sayısı** ⬅️ YENİ
13. **Hata Ortalaması** ⬅️ YENİ

### Import Sütun Eşleştirmeleri:
Sistem şu sütun isimlerini otomatik algılar:
- Ortalama Gram: `ortalama gram`, `avggram`, `tane agirlik`
- Öğrenilmiş Faktör: `ogrenilmis faktor`, `learnedfactor`, `faktor`
- Kalibrasyon: `kalibrasyon`, `calibration`
- Tartım Sayısı: `tartim sayisi`, `historycount`, `olcum`
- Hata Ortalaması: `hata ortalam`, `historyavg`, `sapma`

## 🧪 Test Senaryoları

### Test 1: JSON Export/Import
1. Uygulamada bazı ürünleri sayın (AI öğrensin)
2. Menü > "Yedeği kopyala" veya "Dosyaya kaydet"
3. Yeni cihazda/tarayıcıda import edin
4. ✅ AI verileri korunmalı (tartım geçmişi, öğrenilmiş gramajlar vs.)

### Test 2: Excel Export/Import
1. Menü > Ürünler sekmesi > "Excel dışa"
2. Excel'de yeni sütunları kontrol edin (Ortalama Gram, vs.)
3. Excel'i düzenleyin (örn: ortalama gram değerlerini değiştirin)
4. "Ürünleri içe aktar" ile yükleyin
5. ✅ AI verileri güncellenmiş olmalı

### Test 3: CSV Export/Import
1. "CSV dışa" ile export edin
2. CSV'yi bir metin editöründe açın
3. AI sütunlarını kontrol edin
4. CSV'yi düzenleyip import edin
5. ✅ Veriler doğru yüklenmeli

### Test 4: Birden Fazla Export
1. Excel export yapın → `Manav_Urunler_2026-12-05.xlsx`
2. PDF export yapın → `Manav_Urunler_2026-12-05.pdf`
3. CSV export yapın → `Manav_Urunler_2026-12-05.csv`
4. ✅ Dosyalar birbirine girmemeli, hepsi düzgün oluşmalı

## 🎯 Kullanıcı Faydaları

1. **Veri Kaybı Yok**: Artık cihaz değiştirirken veya yedek alırken AI'ın öğrendikleri kaybولmuyor
2. **Manuel Eğitim**: Excel'de ortalama gramajları elle girebilir, sisteme öğretebilirsiniz
3. **Veri Analizi**: Excel'de AI öğrenme verilerini analiz edebilirsiniz
4. **Toplu Güncelleme**: Birden fazla ürünün AI verilerini Excel'de düzenleyip toplu yükleyebilirsiniz
5. **Yedekleme Güvenliği**: Tam yedek = Ürünler + AI eğitimi + Sayımlar + Sevkiyatlar

## 📱 APK Bilgisi

- **Dosya**: `c:\watchmic\app\build\outputs\apk\debug\app-debug.apk`
- **Boyut**: ~48.6 MB
- **Build Tarihi**: 5 Aralık 2026, 21:22
- **Build Başarılı**: ✅

## 🔧 Teknik Detaylar

### Değiştirilen Dosya:
- `c:\watchmic\app\src\main\assets\manav.html`

### Değiştirilen Fonksiyonlar:
1. `case'cp'` ve `case'cpFile'` - JSON export
2. `imp(t)` - JSON import
3. `T_cat()` - Ürün listesi export tablosu
4. `tbl2list(R)` - Excel/CSV parse + AI sütunları
5. `upsert(L)` - Ürün import + AI veri yazma

### Yeni Veri Yapısı:
```javascript
// Export formatı
{
  ...S,  // Mevcut state (ürünler, sayımlar, sevkiyatlar)
  aiData: {
    pw: {...},    // Product weights (tane ağırlıkları)
    cal: {...},   // Calibration (kalibrasyon)
    lf: {...},    // Learned factors (kat çarpanları)
    hist: {...},  // History (tartım geçmişi)
    dep: {...}    // Depth (derinlik verileri)
  }
}
```

## ✨ Sonuç

Artık Manav uygulaması:
- ✅ AI eğitim verilerini dışa aktarıyor
- ✅ AI verilerini içe aktarıyor
- ✅ Excel/CSV/PDF'de AI sütunlarını gösteriyor
- ✅ Birden fazla export düzgün çalışıyor
- ✅ Veri kaybı olmadan cihaz değiştirme mümkün
- ✅ Manuel AI eğitimi yapılabiliyor

Kullanıcı deneyimi artık tutarlı ve güvenilir! 🎉
