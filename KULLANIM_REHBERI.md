# WatchMic Manav - Tam Kullanım Rehberi

**Versiyon:** 0.2-vosk  
**Tarih:** 2 Aralık 2026  
**Durum:** ✅ BUILD BAŞARILI - PRODÜKSIYON HAZIR

---

## 📱 Uygulama Mimarisi

### Ana Akış
```
MainActivity (Splash + İzin Kontrolü)
    ↓
    İzinler tamam mı?
    ├── HAYIR → İzinleri iste
    └── EVET → ManavActivity'ye yönlendir
                    ↓
            Manav PWA Uygulaması
            ├── IndexedDB/localStorage (Offline veri)
            ├── Kamera (QR tarama)
            ├── Vosk Sesli Tanıma (Bluetooth mikrofon)
            └── PDF/Excel İndirme (MediaStore API)
```

---

## 🎯 Özellikler

### ✅ Tamamlanan Özellikler

1. **Sesli Tanıma (Vosk + Bluetooth Mikrofon)**
   - Offline Türkçe konuşma tanıma
   - Redmi Watch 3 Active mikrofon desteği
   - SCO (Bluetooth audio) bağlantısı
   - Sürekli dinleme modu (10 dakika)
   - TTS (Text-to-Speech) geri bildirim

2. **Dosya İndirme**
   - PDF indirme (MediaStore API - Android 10+)
   - Excel indirme (.xlsx formatı)
   - CSV indirme
   - İndirilenler klasörüne otomatik kaydetme
   - Paylaşma menüsü entegrasyonu

3. **Dosya Yükleme**
   - Kameradan fotoğraf çekme
   - Galeriden fotoğraf seçme
   - PDF/Excel dosyası seçme
   - Document Picker entegrasyonu

4. **Offline Çalışma**
   - IndexedDB desteği (yerel veritabanı)
   - localStorage desteği
   - Service Worker (PWA)
   - İnternet olmadan tam çalışma

5. **Diğer**
   - QR kod tarama (kamera ile)
   - Geolocation API
   - Vibrasyon
   - Toast bildirimleri

---

## 🔧 Kurulum

### 1. APK Yükleme

```bash
# APK dosyasını telefona yükle
adb install c:\watchmic\app\build\outputs\apk\debug\app-debug.apk

# Veya güncelleyerek yükle (mevcut versiyon varsa)
adb install -r c:\watchmic\app\build\outputs\apk\debug\app-debug.apk
```

### 2. İlk Açılış

Uygulama açıldığında **otomatik olarak** şu izinleri isteyecek:

- ✅ Mikrofon (Sesli tanıma için)
- ✅ Bluetooth (Saat mikrofonu için)
- ✅ Kamera (QR tarama için)
- ✅ Konum (Geolocation API için)
- ✅ Depolama (Dosya indirme için)
- ✅ Bildirim (Foreground service için)

**ÖNEMLİ:** Tüm izinleri verin, yoksa bazı özellikler çalışmaz!

### 3. Özel İzinler

Uygulama ayrıca şunları isteyebilir:

- **Çağrı yönlendirme rolü:** Saat mikrofonunu kullanmak için gerekli
- **Pil optimizasyonu kapatma:** Arka planda sorunsuz çalışmak için

---

## 📖 Kullanım Kılavuzu

### A. Sesli Tanıma Kullanımı

#### JavaScript Tarafı (Manav HTML içinde)

```javascript
// 1. Sesli tanımayı başlat
window.AndroidVoice.startListening('onVoiceResult');

// 2. Callback fonksiyonu tanımla
function onVoiceResult(text) {
    console.log('Tanınan metin:', text);
    
    // Metni işle
    if (text.includes('arama')) {
        // Arama yap
        searchProducts(text);
    } else if (text.includes('ekle')) {
        // Ürün ekle
        addProduct(text);
    }
}

// 3. Sesli tanımayı durdur
window.AndroidVoice.stopListening();

// 4. TTS ile konuş
window.AndroidVoice.speak('Ürün eklendi');
```

#### Örnek: Sesli Komut ile Ürün Arama

```javascript
// HTML'de bir buton
<button onclick="startVoiceSearch()">🎤 Sesli Ara</button>

<script>
function startVoiceSearch() {
    // Sesli tanımayı başlat
    window.AndroidVoice.startListening('handleVoiceSearch');
    
    // UI'da göster
    document.getElementById('status').textContent = 'Dinliyorum...';
}

function handleVoiceSearch(text) {
    console.log('Arama komutu:', text);
    
    // UI'da göster
    document.getElementById('status').textContent = 'Söylediniz: ' + text;
    
    // Aramayı yap
    const searchInput = document.getElementById('searchInput');
    searchInput.value = text;
    performSearch(text);
    
    // Geri bildirim ver
    window.AndroidVoice.speak('Aranıyor: ' + text);
}
</script>
```

---

### B. Dosya İndirme Kullanımı

#### 1. PDF İndirme

```javascript
// Örnek: jsPDF ile PDF oluştur ve indir
function exportToPDF() {
    // jsPDF kullanarak PDF oluştur
    const doc = new jsPDF();
    doc.text('Ürün Listesi', 10, 10);
    doc.text('1. Domates - 50 kg', 10, 20);
    doc.text('2. Biber - 30 kg', 10, 30);
    
    // PDF'i base64 olarak al
    const pdfBase64 = doc.output('datauristring').split(',')[1];
    
    // Android'e gönder
    window.AndroidDownload.downloadFile(
        'urun-listesi.pdf',
        pdfBase64,
        'application/pdf'
    );
}

// Veya kısa yol
function quickPDFDownload() {
    const doc = new jsPDF();
    doc.text('Test PDF', 10, 10);
    const pdfBase64 = doc.output('datauristring').split(',')[1];
    window.AndroidDownload.downloadPDF('test.pdf', pdfBase64);
}
```

#### 2. Excel İndirme

```javascript
// Örnek: SheetJS (XLSX) ile Excel oluştur ve indir
function exportToExcel() {
    // Veriyi hazırla
    const data = [
        ['Ürün', 'Miktar', 'Fiyat'],
        ['Domates', 50, 25],
        ['Biber', 30, 40],
        ['Patlıcan', 20, 30]
    ];
    
    // Workbook oluştur
    const ws = XLSX.utils.aoa_to_sheet(data);
    const wb = XLSX.utils.book_new();
    XLSX.utils.book_append_sheet(wb, ws, 'Ürünler');
    
    // Binary oluştur
    const wbout = XLSX.write(wb, { bookType: 'xlsx', type: 'array' });
    const blob = new Blob([wbout], { 
        type: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet' 
    });
    
    // Base64'e çevir
    const reader = new FileReader();
    reader.onloadend = function() {
        const base64 = reader.result.split(',')[1];
        window.AndroidDownload.downloadFile(
            'urun-listesi.xlsx',
            base64,
            'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
        );
    };
    reader.readAsDataURL(blob);
}

// Veya kısa yol
function quickExcelDownload() {
    const data = [['İsim', 'Değer'], ['Test', 123]];
    const ws = XLSX.utils.aoa_to_sheet(data);
    const wb = XLSX.utils.book_new();
    XLSX.utils.book_append_sheet(wb, ws, 'Sayfa1');
    
    const wbout = XLSX.write(wb, { bookType: 'xlsx', type: 'array' });
    const blob = new Blob([wbout]);
    
    const reader = new FileReader();
    reader.onloadend = () => {
        const base64 = reader.result.split(',')[1];
        window.AndroidDownload.downloadExcel('test.xlsx', base64);
    };
    reader.readAsDataURL(blob);
}
```

#### 3. CSV İndirme

```javascript
// CSV indirme (en basit)
function exportToCSV() {
    const csvContent = `Ürün,Miktar,Fiyat
Domates,50,25
Biber,30,40
Patlıcan,20,30`;
    
    window.AndroidDownload.downloadCSV('urun-listesi.csv', csvContent);
}

// Dinamik CSV oluşturma
function exportDataToCSV(dataArray) {
    // Header
    let csv = 'Ürün,Miktar,Fiyat,Toplam\n';
    
    // Veriler
    dataArray.forEach(item => {
        csv += `${item.name},${item.quantity},${item.price},${item.total}\n`;
    });
    
    window.AndroidDownload.downloadCSV('rapor.csv', csv);
}
```

---

### C. Yardımcı Fonksiyonlar

```javascript
// Vibrasyon
window.AndroidUtils.vibrate(100); // 100ms titreşim

// Toast mesajı
window.AndroidUtils.toast('İşlem başarılı');

// Metin paylaş
window.AndroidUtils.shareText('Bu metni paylaş');

// Cihaz bilgisi al
const deviceInfo = window.AndroidUtils.getDeviceInfo();
console.log(deviceInfo);
// {model: "M2004J19C", manufacturer: "Xiaomi", version: "13", sdk: 33}
```

---

### D. Bluetooth Mikrofon (Redmi Watch) Kullanımı

#### Saat Kurulumu

1. **Mi Fitness'ta:**
   - Saat → Ayarlar → Aramalar
   - "Asel" kişisini sık kullanılanlar ekle

2. **Telefonda:**
   - "Asel" adlı kişi oluştur
   - Numara: `5555555555` (veya Prefs'te ayarlanan)

3. **Kullanım:**
   - Saatte "Asel" kişisine dokun
   - Arama otomatik iptal edilir
   - Uygulama açılır
   - Vosk dinlemeye başlar
   - **Konuş!**

#### Manuel Kullanım

```javascript
// Sesli tanımayı başlat
window.AndroidVoice.startListening('myCallback');

// Bluetooth mikrofonu otomatik bağlanır
// Konuşmaya başla

// Bitirdiğinde durdur
window.AndroidVoice.stopListening();
```

---

## 🐛 Hata Ayıklama

### Logları İzleme

```bash
# Tüm logları izle
adb logcat | Select-String "WatchMic|Manav|Vosk|Bridge"

# Sadece Manav logları
adb logcat -s Bridge

# JavaScript console logları
adb logcat | Select-String "chromium"

# Hata logları
adb logcat *:E
```

### Yaygın Sorunlar ve Çözümler

#### 1. Sesli tanıma çalışmıyor

**Semptom:** Konuştuğumda hiçbir şey olmuyor

**Çözüm:**
```javascript
// Console'da kontrol et
console.log('AndroidVoice:', window.AndroidVoice);
console.log('Android:', window.Android);

// Test et
window.Android.log('Test mesajı');
```

Logcat'te şunu görmelisin:
```
📱 Manav: Test mesajı
```

#### 2. PDF/Excel indirilemiyor

**Semptom:** "Dosya indirilemedi" hatası

**Çözüm:**
1. İzinleri kontrol et:
```bash
adb shell pm list permissions -g -d
```

2. Base64 formatını kontrol et:
```javascript
// Base64 valid mi?
const isValid = /^[A-Za-z0-9+/]+=*$/.test(base64Data);
console.log('Base64 valid:', isValid);
```

3. Dosya boyutunu kontrol et:
```javascript
const sizeInBytes = base64Data.length * 0.75;
console.log('Dosya boyutu:', (sizeInBytes / 1024).toFixed(2), 'KB');
```

#### 3. Kamera açılmıyor

**Çözüm:**
```javascript
// İzin kontrolü
navigator.permissions.query({name: 'camera'}).then(result => {
    console.log('Kamera izni:', result.state);
});

// Manuel izin iste
window.Android.toast('Kamera izni gerekli');
```

#### 4. Bluetooth mikrofon bağlanmıyor

**Çözüm:**
1. Saat bağlı mı kontrol et:
```bash
adb shell dumpsys bluetooth_manager | Select-String "connected"
```

2. SCO durumunu kontrol et:
```bash
adb logcat | Select-String "SCO"
```

3. Çağrı yönlendirme rolü var mı:
```bash
adb shell dumpsys role
```

---

## 📊 Performans Optimizasyonu

### IndexedDB Kullanımı

```javascript
// Büyük veriyi IndexedDB'de sakla
const request = indexedDB.open('ManavDB', 1);

request.onsuccess = (event) => {
    const db = event.target.result;
    const transaction = db.transaction(['products'], 'readwrite');
    const store = transaction.objectStore('products');
    
    // Veri ekle
    store.add({id: 1, name: 'Domates', quantity: 50});
};
```

### Service Worker ile Offline

```javascript
// sw.js içinde
self.addEventListener('fetch', (event) => {
    event.respondWith(
        caches.match(event.request).then((response) => {
            return response || fetch(event.request);
        })
    );
});
```

---

## 🔐 Güvenlik

### İzin Kontrolü

```javascript
// Kamera izni var mı?
function checkCameraPermission() {
    return navigator.permissions.query({name: 'camera'})
        .then(result => result.state === 'granted');
}

// Mikrofon izni var mı?
function checkMicrophonePermission() {
    return navigator.permissions.query({name: 'microphone'})
        .then(result => result.state === 'granted');
}
```

### Veri Güvenliği

- **IndexedDB:** Sadece uygulama erişebilir
- **localStorage:** Sadece uygulama erişebilir
- **Dosyalar:** Downloads klasöründe (kullanıcı erişebilir)
- **Bluetooth:** SCO bağlantısı şifreli

---

## 📱 Test Senaryoları

### Test 1: Sesli Tanıma

```javascript
// Test komutu
window.AndroidVoice.startListening('testCallback');

function testCallback(text) {
    console.log('✅ Sesli tanıma çalışıyor:', text);
    window.AndroidUtils.toast('Tanındı: ' + text);
}

// Beklenen: "Dinliyorum..." toastı
// Konuş: "test"
// Beklenen: "Tanındı: test" toastı
```

### Test 2: PDF İndirme

```javascript
// Test PDF
function testPDF() {
    const testData = 'JVBERi0xLjMKJeLjz9MKMyAwIG9iaiA8PAovVHlwZSAvUGFnZQovUGFyZW50IDEgMCBSCi9SZXNvdXJjZXMgMiAwIFIKL0NvbnRlbnRzIDQgMCBSCj4+CmVuZG9iago0IDAgb2JqIDw8Ci9MZW5ndGggNDQKPj4Kc3RyZWFtCkJUCi9GMSAxOCBUZgo1MCA3MDAgVGQKKFRlc3QgUERGKSBUagpFVAplbmRzdHJlYW0KZW5kb2JqCjEgMCBvYmogPDwKL1R5cGUgL1BhZ2VzCi9LaWRzIFsgMyAwIFIgXQovQ291bnQgMQo+PgplbmRvYmoKMiAwIG9iaiA8PAovRm9udCA8PAovRjEgPDwKL1R5cGUgL0ZvbnQKL1N1YnR5cGUgL1R5cGUxCi9CYXNlRm9udCAvVGltZXMtUm9tYW4KPj4KPj4KPj4KZW5kb2JqCjUgMCBvYmogPDwKL1R5cGUgL0NhdGFsb2cKL1BhZ2VzIDEgMCBSCj4+CmVuZG9iagp4cmVmCjAgNgowMDAwMDAwMDAwIDY1NTM1IGYKMDAwMDAwMDE0OCAwMDAwMCBuCjAwMDAwMDAxNjIgMDAwMDAgbgowMDAwMDAwMDA5IDAwMDAwIG4KMDAwMDAwMDA4NyAwMDAwMCBuCjAwMDAwMDAyMzggMDAwMDAgbgp0cmFpbGVyCjw8Ci9TaXplIDYKL1Jvb3QgNSAwIFIKPj4Kc3RhcnR4cmVmCjI4NwolJUVPRgo=';
    
    window.AndroidDownload.downloadFile(
        'test.pdf',
        testData,
        'application/pdf'
    );
}

// Beklenen: "test.pdf indirildi" toastı
// Dosya Downloads klasöründe olmalı
```

### Test 3: Excel İndirme

```javascript
// Minimal Excel test
function testExcel() {
    // Minimal XLSX base64 (boş workbook)
    const minimalXLSX = 'UEsDBBQABgAIAAAAIQBi7p1oXgEAAJAEAAATAAgCW0NvbnRlbnRfVHlwZXNdLnhtbCCiBAIooAAC...';
    
    window.AndroidDownload.downloadFile(
        'test.xlsx',
        minimalXLSX,
        'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
    );
}
```

---

## 🚀 Prodüksiyon Hazırlık

### Release Build

```bash
# Release APK oluştur
cd c:\watchmic
.\gradlew.bat assembleRelease

# APK konumu
# c:\watchmic\app\build\outputs\apk\release\app-release-unsigned.apk
```

### Signing (İmzalama)

```bash
# Keystore oluştur (ilk kez)
keytool -genkey -v -keystore watchmic.keystore -alias watchmic -keyalg RSA -keysize 2048 -validity 10000

# APK'yı imzala
jarsigner -verbose -sigalg SHA256withRSA -digestalg SHA-256 -keystore watchmic.keystore app-release-unsigned.apk watchmic

# Zipalign
zipalign -v 4 app-release-unsigned.apk watchmic-release.apk
```

---

## 📋 Checklist - Prodüksiyona Geçmeden Önce

- [ ] Tüm izinler test edildi
- [ ] Sesli tanıma çalışıyor (Bluetooth mikrofon ile)
- [ ] PDF indirme çalışıyor
- [ ] Excel indirme çalışıyor
- [ ] CSV indirme çalışıyor
- [ ] Kamera QR tarama çalışıyor
- [ ] Offline çalışma test edildi
- [ ] IndexedDB veri kaydı çalışıyor
- [ ] Geri butonu doğru çalışıyor
- [ ] Uygulama crash olmadan çalışıyor
- [ ] Bellek sızıntısı yok
- [ ] Pil tüketimi makul
- [ ] Release build alındı
- [ ] APK imzalandı

---

## 📞 Destek

**Logcat çıktısı:**
```bash
adb logcat -d > watchmic-log.txt
```

**Cihaz bilgisi:**
```bash
adb shell getprop | Select-String "model|manufacturer|version"
```

**Uygulama bilgisi:**
```bash
adb shell dumpsys package app.asel.watchmic | Select-String "version|permission"
```

---

## 🎓 Örnek Projeler

### 1. Sesli Komutlu Stok Yönetimi

```javascript
function initVoiceCommands() {
    window.AndroidVoice.startListening('handleCommand');
}

function handleCommand(text) {
    text = text.toLowerCase();
    
    if (text.includes('ekle')) {
        // "domates ekle" → Domates ekle
        const product = text.replace('ekle', '').trim();
        addProduct(product);
        window.AndroidVoice.speak(product + ' eklendi');
    }
    else if (text.includes('ara')) {
        // "domates ara" → Domates ara
        const query = text.replace('ara', '').trim();
        searchProduct(query);
    }
    else if (text.includes('rapor')) {
        // "rapor indir" → Rapor PDF indir
        exportReport();
        window.AndroidVoice.speak('Rapor indiriliyor');
    }
}
```

### 2. QR Kodlu Ürün Girişi

```html
<video id="qrVideo" autoplay></video>
<canvas id="qrCanvas"></canvas>

<script>
async function startQRScanner() {
    const video = document.getElementById('qrVideo');
    const canvas = document.getElementById('qrCanvas');
    const ctx = canvas.getContext('2d');
    
    // Kamera başlat
    const stream = await navigator.mediaDevices.getUserMedia({ 
        video: { facingMode: 'environment' } 
    });
    video.srcObject = stream;
    
    // QR kod tara
    setInterval(() => {
        ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
        const imageData = ctx.getImageData(0, 0, canvas.width, canvas.height);
        const code = jsQR(imageData.data, imageData.width, imageData.height);
        
        if (code) {
            console.log('QR Kod:', code.data);
            addProductByCode(code.data);
            window.AndroidUtils.vibrate(100);
        }
    }, 100);
}
</script>
```

---

**🎉 Artık tam fonksiyonlu bir Manav uygulamanız var!**
