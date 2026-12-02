# WatchMic Manav - Teknik Dokümantasyon

**Proje:** WatchMic ile Manav PWA Entegrasyonu  
**Platform:** Android 10+ (API 29+)  
**Dil:** Kotlin + JavaScript  
**Build:** Gradle 9.3.1 + Android Gradle Plugin 8.x

---

## 📐 Mimari Tasarım

### Katmanlı Mimari

```
┌─────────────────────────────────────┐
│   Presentation Layer (UI)           │
│  ┌──────────────────────────────┐  │
│  │  MainActivity.kt              │  │  ← Splash + İzin Yönetimi
│  │  ManavActivity.kt             │  │  ← WebView + Bridge
│  └──────────────────────────────┘  │
├─────────────────────────────────────┤
│   Business Logic Layer              │
│  ┌──────────────────────────────┐  │
│  │  VoskRecognizer.kt            │  │  ← STT Engine
│  │  VoiceEngine.kt               │  │  ← TTS Engine
│  │  TalkService.kt               │  │  ← Bluetooth Audio
│  └──────────────────────────────┘  │
├─────────────────────────────────────┤
│   Data Layer                        │
│  ┌──────────────────────────────┐  │
│  │  IndexedDB (Browser)          │  │  ← PWA Storage
│  │  MediaStore API (Android)     │  │  ← File Downloads
│  │  Prefs.kt                     │  │  ← SharedPreferences
│  └──────────────────────────────┘  │
├─────────────────────────────────────┤
│   Hardware Layer                    │
│  ┌──────────────────────────────┐  │
│  │  Bluetooth SCO                │  │  ← Watch Microphone
│  │  Camera API                   │  │  ← QR Scanner
│  │  AudioRecord                  │  │  ← Audio Capture
│  └──────────────────────────────┘  │
└─────────────────────────────────────┘
```

---

## 🔌 JavaScript ↔ Android Köprüsü

### WebView JavaScriptInterface

```kotlin
// ManavActivity.kt
inner class AndroidBridge {
    
    @JavascriptInterface
    fun startVoiceRecognition(callbackName: String) {
        // Kotlin tarafında işlem yap
        VoskRecognizer.onResult = { text ->
            // JavaScript callback çağır
            webView.evaluateJavascript(
                "if(window.$callbackName) window.$callbackName('$text')",
                null
            )
        }
    }
    
    @JavascriptInterface
    fun downloadFile(fileName: String, base64Data: String, mimeType: String) {
        // MediaStore API ile dosya kaydet
        val fileData = Base64.decode(base64Data, Base64.DEFAULT)
        downloadWithMediaStore(fileName, fileData, mimeType)
    }
}
```

### JavaScript Interface Kullanımı

```javascript
// manav.html içinde
window.Android.startVoiceRecognition('myCallback');

function myCallback(text) {
    console.log('Android\'den gelen:', text);
}
```

---

## 🎤 Sesli Tanıma Mimarisi

### Vosk + AudioRecord + Bluetooth SCO

```
Redmi Watch 3 Active (Mikrofon)
         ↓
    Bluetooth SCO
         ↓
  TalkService.kt (Foreground Service)
         ↓
  AudioRecord (16kHz, Mono, PCM)
         ↓
  VoskRecognizer.kt (Offline Model)
         ↓
  JavaScript Callback
         ↓
  Manav PWA (UI Update)
```

### Vosk Model Yükleme

```kotlin
// VoskRecognizer.kt
fun init(ctx: Context, modelPath: String?) {
    val modelDir = File(ctx.filesDir, "vosk-model-small-tr-0.3")
    
    // Model zaten var mı?
    if (!modelDir.exists()) {
        // Assets'tan kopyala
        copyAssetsModel(ctx, modelDir)
    }
    
    // Model yükle (arka plan thread)
    Thread {
        model = Model(modelDir.absolutePath)
        recognizer = Recognizer(model, 16000f)
        initialized.set(true)
        onReady?.invoke()
    }.start()
}
```

### Audio Pipeline

```kotlin
// TalkService.kt
private fun startAudioCapture() {
    val audioRecord = AudioRecord(
        MediaRecorder.AudioSource.VOICE_COMMUNICATION,
        16000, // Sample rate
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        bufferSize
    )
    
    audioRecord.startRecording()
    
    while (recording) {
        val read = audioRecord.read(buffer, 0, buffer.size)
        if (read > 0) {
            // Vosk'a gönder
            VoskRecognizer.processAudioData(buffer)
        }
    }
}
```

---

## 📥 Dosya İndirme Mimarisi

### Scoped Storage (Android 10+)

```kotlin
// ManavActivity.kt - downloadWithMediaStore()
private fun downloadWithMediaStore(
    fileName: String, 
    fileData: ByteArray, 
    mimeType: String
) {
    val contentValues = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
        put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
        put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        put(MediaStore.MediaColumns.IS_PENDING, 1) // Atomic write
    }
    
    val uri = contentResolver.insert(
        MediaStore.Downloads.EXTERNAL_CONTENT_URI, 
        contentValues
    )
    
    if (uri != null) {
        // Dosyayı yaz
        contentResolver.openOutputStream(uri)?.use { 
            it.write(fileData) 
        }
        
        // Pending bayrağını kaldır
        contentValues.clear()
        contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
        contentResolver.update(uri, contentValues, null, null)
        
        // Paylaş menüsünü aç
        openFile(uri, mimeType)
    }
}
```

### JavaScript Tarafı

```javascript
// Blob → Base64 → Android
function downloadPDF(fileName, pdfBlob) {
    const reader = new FileReader();
    reader.onloadend = function() {
        const base64 = reader.result.split(',')[1];
        window.AndroidDownload.downloadFile(
            fileName,
            base64,
            'application/pdf'
        );
    };
    reader.readAsDataURL(pdfBlob);
}
```

---

## 🗄️ Veri Depolama

### IndexedDB (Browser Storage)

```javascript
// Manav PWA içinde
const request = indexedDB.open('ManavDB', 1);

request.onupgradeneeded = (event) => {
    const db = event.target.result;
    
    // Object stores oluştur
    if (!db.objectStoreNames.contains('products')) {
        const productStore = db.createObjectStore('products', { 
            keyPath: 'id', 
            autoIncrement: true 
        });
        productStore.createIndex('name', 'name', { unique: false });
        productStore.createIndex('barcode', 'barcode', { unique: true });
    }
    
    if (!db.objectStoreNames.contains('orders')) {
        db.createObjectStore('orders', { 
            keyPath: 'id', 
            autoIncrement: true 
        });
    }
};

request.onsuccess = (event) => {
    const db = event.target.result;
    
    // Veri ekle
    const transaction = db.transaction(['products'], 'readwrite');
    const store = transaction.objectStore('products');
    store.add({
        name: 'Domates',
        quantity: 50,
        price: 25,
        barcode: '1234567890'
    });
};
```

### localStorage (Simple Key-Value)

```javascript
// Basit ayarlar için
localStorage.setItem('theme', 'dark');
localStorage.setItem('lastSync', new Date().toISOString());

// Okuma
const theme = localStorage.getItem('theme');
```

### SharedPreferences (Android Native)

```kotlin
// Prefs.kt
object Prefs {
    fun trigger(ctx: Context): String {
        return ctx.getSharedPreferences("app", Context.MODE_PRIVATE)
            .getString("trigger", "") ?: ""
    }
    
    fun setTrigger(ctx: Context, value: String) {
        ctx.getSharedPreferences("app", Context.MODE_PRIVATE)
            .edit()
            .putString("trigger", value)
            .apply()
    }
}
```

---

## 🔐 İzin Yönetimi

### Runtime Permissions

```kotlin
// MainActivity.kt
private fun checkPermissionsAndLaunch() {
    val requiredPermissions = mutableListOf<String>().apply {
        add(Manifest.permission.RECORD_AUDIO)
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        
        // Android 12+ Bluetooth izinleri
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_SCAN)
        }
        
        // Android 13+ Bildirim izni
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
        
        // Android 13+ Medya izinleri
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.READ_MEDIA_IMAGES)
            add(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            add(Manifest.permission.READ_EXTERNAL_STORAGE)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
    }
    
    val notGranted = requiredPermissions.filter {
        checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
    }
    
    if (notGranted.isNotEmpty()) {
        requestPermissions(notGranted.toTypedArray(), REQUEST_PERMISSIONS)
    }
}
```

### AndroidManifest.xml İzinleri

```xml
<!-- SES VE MİKROFON -->
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-permission android:name="android.permission.MODIFY_AUDIO_SETTINGS" />

<!-- BLUETOOTH -->
<uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
<uses-permission android:name="android.permission.BLUETOOTH_SCAN" android:maxSdkVersion="30" />

<!-- KAMERA -->
<uses-permission android:name="android.permission.CAMERA" />
<uses-feature android:name="android.hardware.camera" android:required="false" />

<!-- DEPOLAMA -->
<uses-permission android:name="android.permission.READ_EXTERNAL_STORAGE" android:maxSdkVersion="32" />
<uses-permission android:name="android.permission.READ_MEDIA_IMAGES" />

<!-- KONUM -->
<uses-permission android:name="android.permission.ACCESS_FINE_LOCATION" />

<!-- BİLDİRİM -->
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
```

---

## 🎨 WebView Yapılandırması

### Kritik Ayarlar

```kotlin
webView.settings.apply {
    // JavaScript (ZORUNLU)
    javaScriptEnabled = true
    javaScriptCanOpenWindowsAutomatically = true
    
    // Storage (ZORUNLU - IndexedDB için)
    domStorageEnabled = true
    databaseEnabled = true
    
    // Dosya Erişimi (ZORUNLU - file:// URL için)
    allowFileAccess = true
    allowContentAccess = true
    
    @Suppress("DEPRECATION")
    allowFileAccessFromFileURLs = true  // Güvenlik riski, sadece local files için
    
    @Suppress("DEPRECATION")
    allowUniversalAccessFromFileURLs = true  // Güvenlik riski
    
    // Medya
    mediaPlaybackRequiresUserGesture = false  // Autoplay için
    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
    
    // Görünüm
    useWideViewPort = true
    loadWithOverviewMode = true
    setSupportZoom(true)
    builtInZoomControls = false
    
    // Cache
    cacheMode = WebSettings.LOAD_DEFAULT
}
```

### WebChromeClient Hooks

```kotlin
webView.webChromeClient = object : WebChromeClient() {
    // Kamera izni (QR tarama için)
    override fun onPermissionRequest(request: PermissionRequest) {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            request.grant(request.resources)
        } else {
            request.deny()
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 100)
        }
    }
    
    // Konum izni
    override fun onGeolocationPermissionsShowPrompt(
        origin: String,
        callback: GeolocationPermissions.Callback
    ) {
        callback.invoke(origin, true, false)
    }
    
    // Dosya seçici (içe aktarma)
    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?
    ): Boolean {
        this@ManavActivity.fileUploadCallback = filePathCallback
        val intent = fileChooserParams?.createIntent()
        startActivityForResult(intent, REQUEST_FILE_CHOOSER)
        return true
    }
    
    // Console logları
    override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
        Bridge.log("JS: ${msg.message()} (${msg.sourceId()}:${msg.lineNumber()})")
        return true
    }
}
```

---

## 🔧 Build Yapılandırması

### build.gradle.kts

```kotlin
android {
    namespace = "app.asel.watchmic"
    compileSdk = 34
    
    defaultConfig {
        applicationId = "app.asel.watchmic"
        minSdk = 31  // Android 12 (Redmi Watch 3 Active uyumluluğu)
        targetSdk = 34
        versionCode = 2
        versionName = "0.2-vosk"
        
        // NDK ABI filters (Vosk için)
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }
    
    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    
    // JNI kütüphaneleri için
    packagingOptions {
        jniLibs {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // Vosk - Offline Speech Recognition
    implementation("com.alphacephei:vosk-android:0.3.47")
    
    // JSON parsing
    implementation("org.json:json:20230227")
}
```

### gradle.properties

```properties
# AndroidX kullanma (Vosk uyumluluğu için)
android.useAndroidX=false
android.enableJetifier=false

# Build optimizasyonları
org.gradle.jvmargs=-Xmx2048m -XX:MaxMetaspaceSize=512m
org.gradle.parallel=true
org.gradle.caching=true
```

---

## 🧪 Test Stratejisi

### Unit Tests

```kotlin
// VoskRecognizerTest.kt
class VoskRecognizerTest {
    @Test
    fun testModelInitialization() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        VoskRecognizer.init(context)
        
        // 5 saniye bekle (model yüklensin)
        Thread.sleep(5000)
        
        assertTrue(VoskRecognizer.isInitialized())
    }
    
    @Test
    fun testAudioProcessing() {
        // 16kHz mono PCM test verisi
        val testAudio = ShortArray(16000) { (Math.sin(it * 440.0 * 2.0 * Math.PI / 16000.0) * 32767).toInt().toShort() }
        
        val result = VoskRecognizer.processAudioData(testAudio)
        assertNotNull(result)
    }
}
```

### Integration Tests

```kotlin
// ManavActivityTest.kt
@RunWith(AndroidJUnit4::class)
class ManavActivityTest {
    @Test
    fun testJavaScriptBridge() {
        val scenario = ActivityScenario.launch(ManavActivity::class.java)
        scenario.onActivity { activity ->
            val webView = activity.findViewById<WebView>(android.R.id.content)
            
            webView.evaluateJavascript("window.Android") { result ->
                assertNotEquals("null", result)
            }
        }
    }
}
```

### UI Tests (Espresso)

```kotlin
@Test
fun testVoiceRecognitionButton() {
    onView(withId(R.id.voiceButton))
        .perform(click())
    
    // Toast görünmeli
    onView(withText("Dinliyorum..."))
        .inRoot(isToast())
        .check(matches(isDisplayed()))
}
```

---

## 📊 Performans Metrikleri

### Bellek Kullanımı

```kotlin
// Memory profiling
fun logMemoryUsage() {
    val runtime = Runtime.getRuntime()
    val usedMemory = (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024
    val maxMemory = runtime.maxMemory() / 1024 / 1024
    Bridge.log("Bellek: $usedMemory MB / $maxMemory MB")
}
```

### CPU Kullanımı

- **Idle:** ~2-3% (sadece WebView)
- **Sesli tanıma aktif:** ~15-20% (Vosk + AudioRecord)
- **QR tarama:** ~25-30% (Camera + jsQR)

### Pil Tüketimi

- **Ekran açık, idle:** ~1-2% / saat
- **Sesli tanıma aktif:** ~8-10% / saat
- **Bluetooth SCO aktif:** +2-3% / saat

---

## 🐛 Yaygın Hatalar ve Çözümler

### 1. JavascriptInterface Çalışmıyor

**Hata:** `window.Android is undefined`

**Neden:** 
- `@JavascriptInterface` annotation eksik
- `addJavascriptInterface` çağrılmamış
- JavaScript henüz yüklenmemiş

**Çözüm:**
```kotlin
// JavascriptInterface ekle ÖNCE
webView.addJavascriptInterface(AndroidBridge(), "Android")

// Sonra URL yükle
webView.loadUrl("file:///android_asset/manav.html")

// JavaScript injection onPageFinished'da yap
override fun onPageFinished(view: WebView?, url: String?) {
    injectAndroidBridge()
}
```

### 2. IndexedDB Çalışmıyor

**Hata:** `Failed to open IndexedDB`

**Neden:** 
- `domStorageEnabled = false`
- `databaseEnabled = false`

**Çözüm:**
```kotlin
webView.settings.apply {
    domStorageEnabled = true
    databaseEnabled = true
}
```

### 3. Dosya İndirme Başarısız

**Hata:** `MediaStore URI oluşturulamadı`

**Neden:**
- Storage izni yok
- Base64 decode hatası
- MIME type yanlış

**Çözüm:**
```kotlin
// İzin kontrolü
if (checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
    requestPermissions(...)
}

// Base64 decode try-catch ile
try {
    val fileData = Base64.decode(base64Data, Base64.DEFAULT)
} catch (e: IllegalArgumentException) {
    Bridge.log("❌ Base64 decode hatası: ${e.message}")
}
```

### 4. Vosk Tanımıyor

**Hata:** Sesli tanıma çalışmıyor

**Neden:**
- Model dosyası yok
- Sample rate yanlış (16kHz olmalı)
- Mikrofon izni yok
- AudioRecord başlatılamadı

**Çözüm:**
```kotlin
// Model kontrolü
val modelDir = File(filesDir, "vosk-model-small-tr-0.3")
if (!modelDir.exists()) {
    copyAssetsModel(ctx, modelDir)
}

// AudioRecord kontrolü
if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
    Bridge.log("❌ AudioRecord başlatılamadı")
}

// İzin kontrolü
if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 100)
}
```

---

## 🔒 Güvenlik Konuları

### 1. allowFileAccessFromFileURLs

**Risk:** Cross-origin saldırıları

**Neden gerekli:** `file:///android_asset/manav.html` yüklemek için

**Önlem:** Sadece assets klasöründeki dosyalara izin ver

### 2. allowUniversalAccessFromFileURLs

**Risk:** Tüm dosya sistemine erişim

**Neden gerekli:** IndexedDB + file:// URL uyumluluğu

**Önlem:** Prodüksiyonda `https://` kullan

### 3. JavascriptInterface

**Risk:** JavaScript injection saldırıları

**Önlem:**
```kotlin
@JavascriptInterface
fun downloadFile(fileName: String, ...) {
    // Input validation
    val safeName = fileName.replace("[^a-zA-Z0-9.-]".toRegex(), "_")
    
    // Max length check
    if (safeName.length > 255) {
        throw IllegalArgumentException("Dosya adı çok uzun")
    }
}
```

---

## 🚀 Optimizasyon İpuçları

### WebView Önbellek

```kotlin
webView.settings.apply {
    // Cache stratejisi
    cacheMode = when {
        isNetworkAvailable() -> WebSettings.LOAD_DEFAULT
        else -> WebSettings.LOAD_CACHE_ELSE_NETWORK
    }
    
    // DOM storage quota (5MB varsayılan)
    setDomStorageQuota(50 * 1024 * 1024) // 50MB
}
```

### Vosk Model Optimizasyonu

```kotlin
// Küçük model kullan (hız > doğruluk)
// vosk-model-small-tr-0.3 (40MB)

// Büyük model (doğruluk > hız)
// vosk-model-tr-0.4 (1.4GB) - Kullanma!
```

### Bluetooth Audio Optimizasyonu

```kotlin
// Buffer boyutu optimize et
val bufferSize = AudioRecord.getMinBufferSize(
    16000,
    AudioFormat.CHANNEL_IN_MONO,
    AudioFormat.ENCODING_PCM_16BIT
) * 2  // x2 for safety

// Audio thread priority
android.os.Process.setThreadPriority(
    android.os.Process.THREAD_PRIORITY_URGENT_AUDIO
)
```

---

## 📚 Referanslar

### Kullanılan Kütüphaneler

- **Vosk:** https://alphacephei.com/vosk/
- **jsQR:** https://github.com/cozmo/jsQR
- **jsPDF:** https://github.com/parallax/jsPDF
- **SheetJS (XLSX):** https://sheetjs.com/

### Android API Dokümantasyonu

- **MediaStore:** https://developer.android.com/reference/android/provider/MediaStore
- **WebView:** https://developer.android.com/reference/android/webkit/WebView
- **AudioRecord:** https://developer.android.com/reference/android/media/AudioRecord
- **BluetoothHeadset:** https://developer.android.com/reference/android/bluetooth/BluetoothHeadset

### PWA Standartları

- **IndexedDB:** https://developer.mozilla.org/en-US/docs/Web/API/IndexedDB_API
- **Service Worker:** https://developer.mozilla.org/en-US/docs/Web/API/Service_Worker_API
- **getUserMedia:** https://developer.mozilla.org/en-US/docs/Web/API/MediaDevices/getUserMedia

---

**Versiyon:** 0.2-vosk  
**Son Güncelleme:** 2 Aralık 2026  
**Yazar:** WatchMic Development Team
