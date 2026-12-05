package app.asel.watchmic

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.util.Base64
import android.webkit.ConsoleMessage
import android.webkit.DownloadListener
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream

/**
 * Manav Uygulaması - Depo, Envanter, Sevkiyat Takibi
 * 
 * ÖZELLİKLER:
 * ✅ IndexedDB / localStorage desteği
 * ✅ Kamera / QR kod tarama
 * ✅ Offline çalışma (Service Worker)
 * ✅ Sesli komut desteği (Vosk + Bluetooth mikrofon)
 * ✅ PDF/Excel/CSV indirme (MediaStore API - Android 10+)
 * ✅ Dosya içe aktarma (Document Picker)
 * ✅ Geolocation API
 */
class ManavActivity : Activity() {

    private lateinit var webView: WebView
    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null
    private lateinit var scaleManager: ScaleManager
    private lateinit var dbHelper: WatchMicDbHelper

    companion object {
        private const val REQUEST_PERMISSIONS = 100
        private const val REQUEST_FILE_CHOOSER = 101
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Bridge logging sistemini başlat
        Bridge.init(applicationContext)
        
        Bridge.log("🚀 ManavActivity başlatılıyor...")
        
        // WebView debugging aktif et
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        
        // VoiceEngine'i başlat (TTS için)
        VoiceEngine.init(this)
        Bridge.log("🔊 VoiceEngine (TTS) başlatıldı")
        
        // TTS bittiğinde WebView'e bildir
        VoiceEngine.onTTSCompleted = {
            Bridge.log("🔔 TTS tamamlandı, WebView'e bildiriliyor")
            runOnUiThread {
                webView.evaluateJavascript(
                    "if(window.onTTSCompleted) window.onTTSCompleted();",
                    null
                )
            }
        }

        // Oturum kullanıcı dışında sonlanırsa (saat yanıtlamadı, çağrı kapandı vb.) UI'yi güncelle
        Talk.onSessionStopped = { reason, byUser ->
            if (!byUser) {
                runOnUiThread {
                    VoskRecognizer.stop()
                    val reasonJs = org.json.JSONObject.quote("🛑 Sesli oturum kapandı: $reason")
                    webView.evaluateJavascript(
                        """
                        (function(){
                            if(window._singleVoiceBtn){
                                window._singleVoiceBtn.classList.remove('on');
                                window._singleVoiceBtn=null;
                                window.onSingleVoiceResult=null;
                                if(window.toast) window.toast($reasonJs, 'e');
                            }
                            if(window.AI && window.AI.A && window.AI.A.on){
                                window.AI.A.on=0; window.AI.A.sp=0; window.AI.A.rec=0; window.AI.A.rdy=0; window.AI.A.hold=0;
                                if(window.AI.setSt) window.AI.setSt();
                                if(window.toast) window.toast($reasonJs, 'e');
                            }
                        })();
                        """.trimIndent(),
                        null
                    )
                }
            }
        }

        // Termal yazıcı motorunu başlat ve WebView'e event gönder
        PrinterManager.init(this)
        PrinterManager.uiListener = object : PrinterManager.EventListener {
            override fun onEvent(type: String, payload: org.json.JSONObject) {
                val typeJs = org.json.JSONObject.quote(type)
                val payloadStr = payload.toString()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        webView.evaluateJavascript(
                            "if(window.onPrinterEvent) window.onPrinterEvent($typeJs, $payloadStr);",
                            null
                        )
                    }
                }
            }
        }
        PrinterManager.autoConnectIfConfigured()

        // Yerel SQLite (WAL) veritabanı
        dbHelper = WatchMicDbHelper(applicationContext)

        // Bluetooth Terazi yöneticisi
        scaleManager = ScaleManager(applicationContext)
        scaleManager.onEvent = { type, payload ->
            val typeJs = org.json.JSONObject.quote(type)
            val payloadStr = payload.toString()
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    webView.evaluateJavascript(
                        "if(window.onScaleEvent) window.onScaleEvent($typeJs, $payloadStr);",
                        null
                    )
                }
            }
        }

        // Yerel Wi-Fi / Hotspot Cihazlar Arası Senkronizasyon & Uzak Yazdırma
        LanSyncManager.init(this)
        LanSyncManager.uiListener = object : LanSyncManager.EventListener {
            override fun onLanEvent(type: String, payload: org.json.JSONObject) {
                val typeJs = org.json.JSONObject.quote(type)
                val payloadStr = payload.toString()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        webView.evaluateJavascript(
                            "if(window.onLanSyncEvent) window.onLanSyncEvent($typeJs, $payloadStr);",
                            null
                        )
                    }
                }
            }
        }
        
        // Vosk'u başlat (eğer başlatılmamışsa)
        initializeVosk()
        
        // İzinleri kontrol et
        checkAndRequestPermissions()
        
        webView = WebView(this).apply {
            // Hardware acceleration'ı devre dışı bırak (crash fix)
            setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)
            
            settings.apply {
                // Temel JavaScript ayarları
                javaScriptEnabled = true
                javaScriptCanOpenWindowsAutomatically = true
                
                // Depolama ayarları (IndexedDB + localStorage)
                domStorageEnabled = true
                databaseEnabled = true
                
                // Cache ayarları
                cacheMode = WebSettings.LOAD_DEFAULT
                
                // Dosya erişimi
                allowFileAccess = true
                allowContentAccess = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = true
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = true
                }
                
                // Medya ayarları
                mediaPlaybackRequiresUserGesture = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                }
                
                // Görünüm ayarları
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = false
                displayZoomControls = false
                setSupportZoom(true)
                
                // Diğer
                loadsImagesAutomatically = true
                blockNetworkImage = false
                blockNetworkLoads = false
                
                // User Agent
                userAgentString = "$userAgentString ManavApp/1.0"
            }
            
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                    val level = when (msg.messageLevel()) {
                        ConsoleMessage.MessageLevel.ERROR -> "❌"
                        ConsoleMessage.MessageLevel.WARNING -> "⚠️"
                        else -> "📄"
                    }
                    Bridge.log("$level JS: ${msg.message()} (${msg.sourceId()}:${msg.lineNumber()})")
                    return true
                }
                
                // Kamera izni (QR tarama için)
                override fun onPermissionRequest(request: PermissionRequest) {
                    Bridge.log("🎥 WebView izin isteği: ${request.resources.joinToString()}")
                    runOnUiThread {
                        // Kamera iznini kontrol et
                        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            request.grant(request.resources)
                            Bridge.log("✅ WebView izinleri verildi")
                        } else {
                            Bridge.log("⚠️ Kamera izni yok, kullanıcıdan isteniyor...")
                            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_PERMISSIONS)
                            request.deny()
                        }
                    }
                }
                
                // Konum izni
                override fun onGeolocationPermissionsShowPrompt(
                    origin: String,
                    callback: GeolocationPermissions.Callback
                ) {
                    Bridge.log("📍 Konum izni isteniyor: $origin")
                    callback.invoke(origin, true, false)
                }
                
                // Dosya seçici (içe aktarma)
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    fileUploadCallback?.onReceiveValue(null)
                    fileUploadCallback = filePathCallback
                    
                    val intent = fileChooserParams?.createIntent()
                    try {
                        startActivityForResult(intent, REQUEST_FILE_CHOOSER)
                        Bridge.log("📁 Dosya seçici açıldı")
                    } catch (e: Exception) {
                        Bridge.log("❌ Dosya seçici hatası: ${e.message}")
                        fileUploadCallback = null
                        return false
                    }
                    return true
                }
                
                // Yükleme durumu
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (newProgress == 100) {
                        Bridge.log("✅ Manav tam yüklendi")
                    }
                }
            }
            
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    
                    // Web Speech Recognition'ı devre dışı bırak (Mojo binder crash'ini önle)
                    disableWebSpeechAPI()
                }
                
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    
                    // Android köprülerini ekle
                    injectAndroidBridge()
                    
                    // tts_shim.js yoksa fallback speechSynthesis override kur
                    overrideSpeechSynthesis()
                    
                    // Manav Speech API'sini patch et
                    patchManavSpeechAPI()
                }
                
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val uri = request?.url ?: return false
                    val scheme = uri.scheme?.lowercase() ?: ""
                    val host = uri.host?.lowercase() ?: ""
                    if (scheme == "whatsapp" || scheme == "tel" || scheme == "mailto" ||
                        ((scheme == "https" || scheme == "http") && (host == "wa.me" || host.endsWith(".whatsapp.com")))) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, uri))
                        } catch (e: Exception) {
                            Toast.makeText(this@ManavActivity, "Uygulama açılamadı", Toast.LENGTH_SHORT).show()
                        }
                        return true
                    }
                    return false
                }

                @Deprecated("Deprecated in Java")
                override fun onReceivedError(
                    view: WebView?,
                    errorCode: Int,
                    description: String?,
                    failingUrl: String?
                ) {
                    Bridge.log("❌ WebView hatası: $description ($failingUrl)")
                }
            }

            setDownloadListener(DownloadListener { url, _, contentDisposition, mimetype, _ ->
                if (url.startsWith("data:")) {
                    val comma = url.indexOf(',')
                    if (comma > 0) {
                        val header = url.substring(5, comma)
                        val mime = header.substringBefore(';').ifBlank { mimetype ?: "application/octet-stream" }
                        val b64 = url.substring(comma + 1)
                        val name = URLUtil.guessFileName(url, contentDisposition, mime)
                        handleExportInternal(name, b64, mime, "save")
                    }
                } else {
                    Toast.makeText(this@ManavActivity, "İndirme için 'Cihaza kaydet' butonunu kullanın", Toast.LENGTH_SHORT).show()
                }
            })

            // JavaScript interface ekle
            addJavascriptInterface(AndroidBridge(), "Android")
        }

        setContentView(webView)
        
        // TEST: TTS test sayfasını yükle
        // webView.loadUrl("file:///android_asset/tts-test.html")
        
        // PRODUCTION: Manav uygulamasını yükle
        webView.loadUrl("file:///android_asset/manav.html")
    }

    /**
     * Web Speech API'yi devre dışı bırak VE Android Native TTS ile değiştir
     * Bu fonksiyon onPageStarted'da çağrılır ve sayfa yüklenir yüklenmez TTS köprüsünü kurar
     */
    private fun disableWebSpeechAPI() {
        val js = """
            (function() {
                // Web Speech Recognition'ı devre dışı bırak (Mojo crash önleme)
                if (window.webkitSpeechRecognition) {
                    window.webkitSpeechRecognition = undefined;
                    console.log('🚫 webkitSpeechRecognition devre dışı');
                }
                if (window.SpeechRecognition) {
                    window.SpeechRecognition = undefined;
                    console.log('🚫 SpeechRecognition devre dışı');
                }
                if (window.__ttsShimActive) {
                    console.log('✅ tts_shim.js aktif, speechSynthesis korunuyor');
                    return;
                }
                console.log('🔧 Web Speech API devre dışı bırakılıyor ve Android TTS köprüsü kuruluyor...');
                
                const bridgeTTS = {
                    speaking: false,
                    pending: false,
                    paused: false,
                    
                    speak: function(utterance) {
                        var text = (typeof utterance === 'string') ? utterance : (utterance && utterance.text ? utterance.text : '');
                        if (!text) {
                            console.warn('⚠️ TTS: Boş metin, atlanıyor');
                            return;
                        }
                        
                        console.log('🔊 Manav TTS Tetiklendi: ' + text.substring(0, 100));
                        this.speaking = true;
                        
                        // onend callback'i sakla
                        if (utterance && typeof utterance.onend === 'function') {
                            console.log('✅ utterance.onend callback kaydedildi');
                            window._pendingOnEnd = utterance.onend;
                        }
                        
                        // Android köprüsüne yönlendir
                        if (window.Android && typeof window.Android.playAudio === 'function') {
                            console.log('✅ Android.playAudio() çağrılıyor...');
                            window.Android.playAudio(text);
                        } else if (window.Android && typeof window.Android.speak === 'function') {
                            console.log('✅ Android.speak() çağrılıyor...');
                            window.Android.speak(text);
                        } else {
                            console.error('❌ Native Android TTS köprüsü bulunamadı!');
                            console.error('window.Android:', typeof window.Android);
                            if (window.Android) {
                                console.error('window.Android.playAudio:', typeof window.Android.playAudio);
                                console.error('window.Android.speak:', typeof window.Android.speak);
                            }
                        }
                    },
                    
                    cancel: function() {
                        console.log('🛑 speechSynthesis.cancel()');
                        this.speaking = false;
                        window._pendingOnEnd = null;
                        if (window.Android && window.Android.stopAudio) {
                            window.Android.stopAudio();
                        }
                    },
                    
                    pause: function() {
                        console.log('⏸️ speechSynthesis.pause()');
                    },
                    
                    resume: function() {
                        console.log('▶️ speechSynthesis.resume()');
                    },
                    
                    getVoices: function() {
                        return [{ 
                            lang: 'tr-TR', 
                            name: 'Android Native TTS', 
                            localService: true, 
                            default: true 
                        }];
                    }
                };

                // Orijinal SpeechSynthesisUtterance'ı güvenli hale getir
                window.SpeechSynthesisUtterance = function(text) {
                    this.text = text || '';
                    this.lang = 'tr-TR';
                    this.rate = 1.0;
                    this.pitch = 1.0;
                    this.volume = 1.0;
                    this.onend = null;
                    this.onerror = null;
                    this.onstart = null;
                    console.log('🎤 SpeechSynthesisUtterance oluşturuldu:', this.text.substring(0, 50));
                };

                // speechSynthesis'i Object.defineProperty ile override et
                try {
                    Object.defineProperty(window, 'speechSynthesis', {
                        value: bridgeTTS,
                        configurable: true,
                        writable: true
                    });
                    console.log('✅ speechSynthesis Object.defineProperty ile override edildi');
                } catch (e) {
                    console.warn('⚠️ Object.defineProperty başarısız, direkt atama yapılıyor:', e);
                    window.speechSynthesis = bridgeTTS;
                }

                // TTS bittiğinde Android'den çağrılacak callback
                window.onTTSCompleted = function() {
                    console.log('🔔 onTTSCompleted çağrıldı!');
                    bridgeTTS.speaking = false;
                    
                    if (typeof window._pendingOnEnd === 'function') {
                        console.log('✅ utterance.onend callback tetikleniyor...');
                        try { 
                            window._pendingOnEnd(); 
                        } catch (e) {
                            console.error('❌ onend callback hatası:', e);
                        }
                        window._pendingOnEnd = null;
                    } else {
                        console.log('⚠️ Bekleyen onend callback yok');
                    }
                };
            })();
        """.trimIndent()
        
        webView.evaluateJavascript(js, null)
    }

    /**
     * speechSynthesis'i Android TTS ile override et
     * 
     * Manav speechSynthesis.speak() kullanıyor, bunu yakalayıp Android.speak()'e yönlendiriyoruz
     */
    private fun overrideSpeechSynthesis() {
        Bridge.log("🔊 speechSynthesis override ediliyor...")
        
        webView.evaluateJavascript("""
            (function() {
                if (window.__ttsShimActive) {
                    console.log('✅ tts_shim.js aktif, overrideSpeechSynthesis atlanıyor');
                    return;
                }
                console.log('🔊 speechSynthesis override başlıyor...');
                
                // Custom TTS objesi
                const customTTS = {
                    speaking: false,
                    pending: false,
                    paused: false,
                    
                    speak: function(utterance) {
                        console.log('🔊 speechSynthesis.speak() YAKALANDI!');
                        
                        var text = '';
                        if (utterance && utterance.text) {
                            text = utterance.text;
                        } else if (typeof utterance === 'string') {
                            text = utterance;
                        }
                        
                        console.log('🔊 TTS metni:', text.substring(0, 100));
                        
                        if (text && window.Android && window.Android.playAudio) {
                            console.log('✅ Android.playAudio() çağrılıyor!');
                            
                            // onend callback'i sakla
                            if (utterance && utterance.onend) {
                                window._pendingOnEnd = utterance.onend;
                                console.log('✅ utterance.onend callback kaydedildi');
                            }
                            
                            // Android TTS'i tetikle
                            window.Android.playAudio(text);
                            this.speaking = true;
                            
                        } else {
                            console.error('❌ Android.playAudio bulunamadı veya metin boş');
                            if (utterance && utterance.onerror) {
                                utterance.onerror({ error: 'not-supported' });
                            }
                        }
                    },
                    
                    cancel: function() {
                        console.log('🛑 speechSynthesis.cancel()');
                        this.speaking = false;
                        if (window.Android && window.Android.stopAudio) {
                            window.Android.stopAudio();
                        }
                    },
                    
                    pause: function() {
                        console.log('⏸️ speechSynthesis.pause()');
                    },
                    
                    resume: function() {
                        console.log('▶️ speechSynthesis.resume()');
                    },
                    
                    getVoices: function() {
                        return [{
                            voiceURI: 'tr-TR',
                            name: 'Android TTS (Turkish)',
                            lang: 'tr-TR',
                            localService: true,
                            default: true
                        }];
                    }
                };
                
                // Object.defineProperty ile override et (daha güçlü)
                try {
                    Object.defineProperty(window, 'speechSynthesis', {
                        value: customTTS,
                        configurable: true,
                        writable: true
                    });
                    console.log('✅ speechSynthesis Object.defineProperty ile override edildi');
                } catch (e) {
                    // Fallback: direkt atama
                    window.speechSynthesis = customTTS;
                    console.log('⚠️ speechSynthesis direkt atama ile override edildi');
                }
                
                // SpeechSynthesisUtterance constructor override
                window.SpeechSynthesisUtterance = function(text) {
                    this.text = text || '';
                    this.lang = 'tr-TR';
                    this.rate = 1;
                    this.pitch = 1;
                    this.volume = 1;
                    this.voice = null;
                    this.onerror = null;
                    this.onend = null;
                    this.onstart = null;
                    
                    console.log('🎤 SpeechSynthesisUtterance:', this.text.substring(0, 50));
                };
                
                // TTS bittiğinde Android'den çağrılacak callback
                window.onTTSCompleted = function() {
                    console.log('🔔 onTTSCompleted çağrıldı!');
                    
                    if (window.speechSynthesis) {
                        window.speechSynthesis.speaking = false;
                    }
                    
                    if (window._pendingOnEnd) {
                        console.log('✅ utterance.onend callback tetikleniyor...');
                        try {
                            window._pendingOnEnd();
                            window._pendingOnEnd = null;
                        } catch (e) {
                            console.error('❌ onend callback hatası:', e);
                        }
                    } else {
                        console.log('⚠️ Bekleyen onend callback yok');
                    }
                };
                
                console.log('✅ speechSynthesis override tamamlandı!');
                
                if (window.Android && window.Android.log) {
                    window.Android.log('✅ speechSynthesis → Android.playAudio() redirect aktif!');
                }
            })();
        """.trimIndent()) { result ->
            Bridge.log("🔊 speechSynthesis override result: $result")
        }
    }

    /**
     * Vosk'u başlat
     */
    private fun initializeVosk() {
        if (!VoskRecognizer.isInitialized()) {
            Bridge.log("🎤 Vosk başlatılıyor...")
            Thread {
                try {
                    // Model'i assets'tan internal storage'a kopyala
                    val modelDir = File(filesDir, "vosk-model-small-tr-0.3")
                    
                    if (!modelDir.exists()) {
                        Bridge.log("Model assets'tan kopyalanıyor...")
                        copyVoskModelFromAssets(modelDir)
                        Bridge.log("✅ Model kopyalandı: ${modelDir.absolutePath}")
                    } else {
                        Bridge.log("Model zaten mevcut: ${modelDir.absolutePath}")
                    }
                    
                    // Vosk callback'lerini ayarla
                    VoskRecognizer.onReady = {
                        Bridge.log("✅ Vosk hazır")
                    }
                    VoskRecognizer.onError = { error ->
                        Bridge.log("❌ Vosk hatası: $error")
                    }
                    
                    // Vosk'u başlat
                    VoskRecognizer.init(applicationContext, modelDir.absolutePath)
                } catch (e: Exception) {
                    Bridge.log("❌ Vosk başlatma hatası: ${e.message}")
                }
            }.start()
        }
    }
    
    private fun copyVoskModelFromAssets(targetDir: File) {
        targetDir.mkdirs()
        val assetManager = assets
        
        // Ana model dosyalarını kopyala
        val modelFiles = assetManager.list("vosk-model-small-tr-0.3") ?: emptyArray()
        for (filename in modelFiles) {
            if (filename == "ivector") continue // Klasör, sonra kopyalanacak
            val outFile = File(targetDir, filename)
            assetManager.open("vosk-model-small-tr-0.3/$filename").use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            Bridge.log("Kopyalandı: $filename")
        }
        
        // ivector klasörünü kopyala
        val ivectorDir = File(targetDir, "ivector")
        ivectorDir.mkdirs()
        val ivectorFiles = assetManager.list("vosk-model-small-tr-0.3/ivector") ?: emptyArray()
        for (filename in ivectorFiles) {
            val outFile = File(ivectorDir, filename)
            assetManager.open("vosk-model-small-tr-0.3/ivector/$filename").use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            Bridge.log("Kopyalandı: ivector/$filename")
        }
    }

    /**
     * Android köprülerini JavaScript'e enjekte et
     */
    private fun injectAndroidBridge() {
        webView.evaluateJavascript("""
            (function() {
                console.log('🔧 Android Bridge başlatılıyor...');
                
                // Saat modu objesini koru (manav.html U.wt tercihinden window.W'yi başlatır)
                window.W = window.W || { on: 0 };
                console.log('⌚ Saat modu başlangıç: W.on =', window.W.on);
                
                // Basit köprüler - assistant.html pattern
                window.AndroidVoice = {
                    startListening: function(callback, mode) {
                        console.log('🎤 AndroidVoice.startListening, mode:', mode);
                        // Callback'i kaydet
                        if (callback && typeof callback === 'string') {
                            window._voiceCallback = callback;
                        }
                        // Native Vosk başlat (mode: 'watch' veya 'phone')
                        if (window.Android) {
                            window.Android.startVoiceRecognition(callback || 'onVoiceResult', mode || 'phone');
                        }
                    },
                    stopListening: function() {
                        console.log('🛑 AndroidVoice.stopListening');
                        if (window.Android) {
                            window.Android.stopVoiceRecognition();
                        }
                    },
                    speak: function(text) {
                        console.log('🔊 AndroidVoice.speak:', text);
                        if (window.Android) {
                            window.Android.speak(text);
                        }
                    }
                };
                
                // Dosya indirme / paylaşma / açma
                window.AndroidDownload = {
                    handleFile: function(fileName, base64Data, mimeType, action) {
                        console.log('📥 Export (' + (action || 'save') + '):', fileName, mimeType);
                        if (window.Android && typeof window.Android.handleExportFile === 'function') {
                            window.Android.handleExportFile(fileName, base64Data, mimeType, action || 'save');
                        } else if (window.Android && typeof window.Android.downloadFile === 'function') {
                            window.Android.downloadFile(fileName, base64Data, mimeType);
                        }
                    },
                    downloadFile: function(fileName, base64Data, mimeType) {
                        this.handleFile(fileName, base64Data, mimeType, 'save');
                    },
                    downloadPDF: function(fileName, pdfBase64) {
                        this.handleFile(fileName, pdfBase64, 'application/pdf', 'save');
                    },
                    downloadExcel: function(fileName, excelBase64) {
                        this.handleFile(fileName, excelBase64, 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', 'save');
                    },
                    downloadCSV: function(fileName, csvText) {
                        const base64 = btoa(unescape(encodeURIComponent(csvText)));
                        this.handleFile(fileName, base64, 'text/csv', 'save');
                    }
                };
                
                // Termal Yazıcı Köprüsü
                window.AndroidPrinter = {
                    scan: function() {
                        return !!(window.Android && window.Android.printerScan && window.Android.printerScan());
                    },
                    stopScan: function() {
                        window.Android && window.Android.printerStopScan && window.Android.printerStopScan();
                    },
                    getPaired: function() {
                        try {
                            if (window.Android && window.Android.printerGetPaired) {
                                return JSON.parse(window.Android.printerGetPaired());
                            }
                        } catch (e) {}
                        return [];
                    },
                    connect: function(address, name, transport) {
                        window.Android && window.Android.printerConnect && window.Android.printerConnect(address || '', name || '', transport || 'auto');
                    },
                    disconnect: function() {
                        window.Android && window.Android.printerDisconnect && window.Android.printerDisconnect();
                    },
                    getStatus: function() {
                        try {
                            if (window.Android && window.Android.printerGetStatus) {
                                return JSON.parse(window.Android.printerGetStatus());
                            }
                        } catch (e) {}
                        return { connected: false };
                    },
                    printImage: function(base64Png, title, copies, ditherOverride) {
                        if (window.Android && window.Android.printerPrintImage) {
                            return window.Android.printerPrintImage(base64Png || '', title || 'Fiş', Number(copies || 1), ditherOverride || '');
                        }
                        return -1;
                    },
                    printText: function(text, title, copies) {
                        if (window.Android && window.Android.printerPrintText) {
                            return window.Android.printerPrintText(text || '', title || 'Not', Number(copies || 1));
                        }
                        return -1;
                    },
                    printTest: function() {
                        if (window.Android && window.Android.printerPrintTest) {
                            return window.Android.printerPrintTest();
                        }
                        return -1;
                    },
                    reprintLast: function() {
                        return !!(window.Android && window.Android.printerReprintLast && window.Android.printerReprintLast());
                    },
                    clearQueue: function() {
                        window.Android && window.Android.printerClearQueue && window.Android.printerClearQueue();
                    },
                    saveSettings: function(obj) {
                        try {
                            if (window.Android && window.Android.printerSaveSettings) {
                                const payload = typeof obj === 'string' ? obj : JSON.stringify(obj || {});
                                return JSON.parse(window.Android.printerSaveSettings(payload));
                            }
                        } catch (e) {}
                        return null;
                    },
                    getSettings: function() {
                        try {
                            if (window.Android && window.Android.printerGetSettings) {
                                return JSON.parse(window.Android.printerGetSettings());
                            }
                        } catch (e) {}
                        return {};
                    },
                    scanWifi: function() {
                        return !!(window.Android && window.Android.printerScanWifi && window.Android.printerScanWifi());
                    },
                    scanUsb: function() {
                        try {
                            if (window.Android && window.Android.printerScanUsb) {
                                return JSON.parse(window.Android.printerScanUsb());
                            }
                        } catch (e) {}
                        return [];
                    },
                    queryStatus: function() {
                        window.Android && window.Android.printerQueryStatus && window.Android.printerQueryStatus();
                    },
                    printDocument: function(docJson, format, title, forceSystem) {
                        if (window.Android && window.Android.printerPrintDocument) {
                            return window.Android.printerPrintDocument(
                                typeof docJson === 'string' ? docJson : JSON.stringify(docJson || {}),
                                format || 'A4',
                                title || 'Manav Belgesi',
                                !!forceSystem
                            );
                        }
                        return -1;
                    }
                };

                // Yerel Wi-Fi / Hotspot Senkronizasyon & Uzak Yazdırma Köprüsü
                window.__lanCb = window.__lanCb || {};
                window.__lanInvoke = function(fn) {
                    const cbId = 'lcb_' + Date.now() + '_' + Math.random().toString(36).slice(2, 7);
                    return new Promise(function(resolve) {
                        window.__lanCb[cbId] = function(res) {
                            delete window.__lanCb[cbId];
                            try { resolve(typeof res === 'string' ? JSON.parse(res) : res); }
                            catch (_) { resolve({ ok: false, error: 'Yanıt okunamadı' }); }
                        };
                        try { fn(cbId); }
                        catch (e) {
                            delete window.__lanCb[cbId];
                            resolve({ ok: false, error: String(e && e.message || e) });
                        }
                    });
                };
                window.AndroidLanSync = {
                    getStatus: function() {
                        try { return JSON.parse(window.Android.lanGetStatus()); } catch (e) { return { running: false, peers: [] }; }
                    },
                    discover: function() {
                        return !!(window.Android && window.Android.lanDiscoverPeers && window.Android.lanDiscoverPeers());
                    },
                    connectManual: function(raw) {
                        return window.__lanInvoke(function(cb) { window.Android.lanConnectManual(raw || '', cb); });
                    },
                    selectPeer: function(peerId) {
                        try { return JSON.parse(window.Android.lanSelectPeer(peerId || '')); } catch (e) { return {}; }
                    },
                    removePeer: function(peerId) {
                        try { return JSON.parse(window.Android.lanRemovePeer(peerId || '')); } catch (e) { return {}; }
                    },
                    setDeviceName: function(name) {
                        try { return JSON.parse(window.Android.lanSetDeviceName(name || '')); } catch (e) { return {}; }
                    },
                    setLiveSync: function(enabled, peerId) {
                        try { return JSON.parse(window.Android.lanSetLiveSync(!!enabled, peerId || '')); } catch (e) { return {}; }
                    },
                    setAutoPrintPeer: function(peerId, allow) {
                        window.Android && window.Android.lanSetAutoPrintPeer && window.Android.lanSetAutoPrintPeer(peerId || '', !!allow);
                    },
                    sendPrintRequest: function(peerId, jobObj) {
                        const s = typeof jobObj === 'string' ? jobObj : JSON.stringify(jobObj || {});
                        return window.__lanInvoke(function(cb) { window.Android.lanSendPrintRequest(peerId || '', s, cb); });
                    },
                    respondPrintRequest: function(reqId, accepted, msg) {
                        window.Android && window.Android.lanRespondPrintRequest && window.Android.lanRespondPrintRequest(reqId || '', !!accepted, msg || '');
                    },
                    pushSync: function(peerId, payloadObj) {
                        const s = typeof payloadObj === 'string' ? payloadObj : JSON.stringify(payloadObj || {});
                        return window.__lanInvoke(function(cb) { window.Android.lanPushSync(peerId || '', s, cb); });
                    },
                    pullSync: function(peerId) {
                        return window.__lanInvoke(function(cb) { window.Android.lanPullSync(peerId || '', cb); });
                    },
                    updateSnapshot: function(snapObj) {
                        try {
                            const s = typeof snapObj === 'string' ? snapObj : JSON.stringify(snapObj || {});
                            window.Android && window.Android.lanUpdateSnapshot && window.Android.lanUpdateSnapshot(s);
                        } catch (e) {}
                    },
                    openHotspotSettings: function() {
                        window.Android && window.Android.openHotspotSettings && window.Android.openHotspotSettings();
                    },
                    openWifiSettings: function() {
                        window.Android && window.Android.openWifiSettings && window.Android.openWifiSettings();
                    },
                    startLocalHotspot: function() {
                        return window.__lanInvoke(function(cb) { window.Android.lanStartLocalHotspot(cb); });
                    },
                    stopLocalHotspot: function() {
                        try { return JSON.parse(window.Android.lanStopLocalHotspot()); } catch (e) { return {}; }
                    },
                    saveHotspotCreds: function(ssid, pass) {
                        try { return JSON.parse(window.Android.lanSaveHotspotCreds(ssid || '', pass || '')); } catch (e) { return {}; }
                    },
                    stopAll: function() {
                        try { return JSON.parse(window.Android.lanStopByUser()); } catch (e) { return {}; }
                    },
                    startAll: function() {
                        try { return JSON.parse(window.Android.lanRestartByUser()); } catch (e) { return {}; }
                    }
                };

                // Yerel SQLite Veritabanı (WAL) Köprüsü
                window.AndroidDb = {
                    loadState: function() {
                        try {
                            if (window.Android && window.Android.dbLoadState) {
                                return JSON.parse(window.Android.dbLoadState());
                            }
                        } catch (e) {}
                        return null;
                    },
                    syncSnapshot: function(mainJson, depoJson) {
                        try {
                            if (window.Android && window.Android.dbSyncSnapshot) {
                                window.Android.dbSyncSnapshot(mainJson || '', depoJson || '');
                                return true;
                            }
                        } catch (e) {}
                        return false;
                    },
                    getStats: function() {
                        try {
                            if (window.Android && window.Android.dbGetStats) {
                                return JSON.parse(window.Android.dbGetStats());
                            }
                        } catch (e) {}
                        return null;
                    }
                };

                // Bluetooth Terazi (Baskül) Köprüsü
                window.AndroidScale = {
                    scan: function() {
                        return !!(window.Android && window.Android.scaleScan && window.Android.scaleScan());
                    },
                    stopScan: function() {
                        window.Android && window.Android.scaleStopScan && window.Android.scaleStopScan();
                    },
                    connect: function(address, name, transport) {
                        window.Android && window.Android.scaleConnect && window.Android.scaleConnect(address || '', name || '', transport || 'auto');
                    },
                    disconnect: function() {
                        window.Android && window.Android.scaleDisconnect && window.Android.scaleDisconnect();
                    },
                    getStatus: function() {
                        try {
                            if (window.Android && window.Android.scaleGetStatus) {
                                return JSON.parse(window.Android.scaleGetStatus());
                            }
                        } catch (e) {}
                        return { connected: false, devices: [] };
                    }
                };

                // Yedekleme & Sistem Sağlığı Köprüsü
                window.AndroidSystem = {
                    saveBackup: function(jsonStr, force) {
                        try {
                            if (window.Android && window.Android.backupSaveSnapshot) {
                                return JSON.parse(window.Android.backupSaveSnapshot(jsonStr || '', !!force));
                            }
                        } catch (e) {}
                        return { ok: false };
                    },
                    listBackups: function() {
                        try {
                            if (window.Android && window.Android.backupList) {
                                return JSON.parse(window.Android.backupList());
                            }
                        } catch (e) {}
                        return [];
                    },
                    readBackup: function(name) {
                        try {
                            if (window.Android && window.Android.backupRead) {
                                return window.Android.backupRead(name || '');
                            }
                        } catch (e) {}
                        return '';
                    },
                    getHealth: function() {
                        try {
                            if (window.Android && window.Android.getSystemHealth) {
                                return JSON.parse(window.Android.getSystemHealth());
                            }
                        } catch (e) {}
                        return null;
                    },
                    requestBatteryOpt: function() {
                        window.Android && window.Android.requestBatteryOptExemption && window.Android.requestBatteryOptExemption();
                    },
                    openTtsInstall: function() {
                        window.Android && window.Android.openTtsInstall && window.Android.openTtsInstall();
                    },
                    openBluetoothSettings: function() {
                        window.Android && window.Android.openBluetoothSettings && window.Android.openBluetoothSettings();
                    },
                    requestPermissions: function() {
                        window.Android && window.Android.requestAllMissingPermissions && window.Android.requestAllMissingPermissions();
                    }
                };

                // Sesli Asistan Öğrenme Sözlüğü Köprüsü
                window.AndroidVoiceLearn = {
                    updateLexicon: function(wordsArr) {
                        try {
                            if (window.Android && window.Android.updateVoiceLexicon) {
                                window.Android.updateVoiceLexicon(JSON.stringify(wordsArr || []));
                            }
                        } catch (e) {}
                    },
                    saveCorrection: function(wrongPhrase, rightPhrase) {
                        try {
                            if (window.Android && window.Android.saveVoiceCorrection) {
                                return JSON.parse(window.Android.saveVoiceCorrection(wrongPhrase || '', rightPhrase || ''));
                            }
                        } catch (e) {}
                        return null;
                    },
                    removeCorrection: function(wrongPhrase) {
                        try {
                            if (window.Android && window.Android.removeVoiceCorrection) {
                                return JSON.parse(window.Android.removeVoiceCorrection(wrongPhrase || ''));
                            }
                        } catch (e) {}
                        return null;
                    },
                    getState: function() {
                        try {
                            if (window.Android && window.Android.getVoiceLearningState) {
                                return JSON.parse(window.Android.getVoiceLearningState());
                            }
                        } catch (e) {}
                        return { corrections: {}, lexiconSize: 0, lastText: '', lastAlternatives: [] };
                    }
                };

                // Utils
                window.AndroidUtils = {
                    vibrate: function(duration) {
                        window.Android && window.Android.vibrate(duration || 50);
                    },
                    toast: function(message) {
                        window.Android && window.Android.toast(message);
                    },
                    shareText: function(text) {
                        window.Android && window.Android.shareText(text);
                    },
                    getDeviceInfo: function() {
                        if (window.Android && window.Android.getDeviceInfo) {
                            return JSON.parse(window.Android.getDeviceInfo());
                        }
                        return null;
                    }
                };
                
                console.log('✅ Android köprüleri hazır');
                
                if (window.Android) {
                    window.Android.log('✅ Manav yüklendi, köprüler hazır');
                }
            })();
        """.trimIndent(), null)
    }

    /**
     * Manav HTML'deki Web Speech API fonksiyonlarını Android native ile değiştir
     * 
     * ÜÇ KATMANLI PATCH:
     * 1. AI.start/stop/speak fonksiyonlarını override et (TTS dahil)
     * 2. Button click event'lerini override et (#nvAi + #aiT)
     * 3. Saat modu (W.on) toggle'ını patch et
     */
    private fun patchManavSpeechAPI() {
        Bridge.log("🔧 Patching Manav Speech API...")
        
        webView.evaluateJavascript("""
            (function patchSpeechAPI() {
                try {
                    console.log('🔧 Speech API patch başlıyor...');
                    
                    // AI objesi hazır olana kadar bekle
                    if (!window.AI || !window.AI.A) {
                        console.warn('⚠️ AI objesi bulunamadı, 200ms sonra tekrar deneniyor...');
                        setTimeout(patchSpeechAPI, 200);
                        return;
                    }
                    
                    console.log('✅ AI objesi bulundu, patch yapılıyor...');
                    
                    // Orijinal fonksiyonları sakla
                    window.AI._origStart = window.AI.start;
                    window.AI._origStop = window.AI.stop;
                    window.AI._origSpeak = window.AI.speak;
                    window.AI._origRun = window.AI.run; // AI.run'ı da sakla
                    
                    // ========== AI.speak - ÖNCE OVERRIDE ET ==========
                    // Bu fonksiyon Manav tarafından çağrılacak
                    
                    window.AI.speak = function(text) {
                        console.log('🔊 AI.speak() çağrıldı! text:', text);
                        
                        if (!text || text.trim() === '') {
                            console.warn('⚠️ TTS: Boş metin, atlanıyor');
                            return;
                        }
                        
                        window.AI.A.sp = 1; // Konuşma durumu
                        
                        if (window.Android && window.Android.speak) {
                            console.log('✅ Android.speak() çağrılıyor:', text.substring(0, 50));
                            window.Android.speak(text);
                            
                            // TTS bitince sp=0 yapacağız
                            setTimeout(function() {
                                window.AI.A.sp = 0;
                                if (window.setSt) window.setSt();
                            }, text.length * 80);
                        } else {
                            console.error('❌ window.Android.speak bulunamadı!');
                            window.AI.A.sp = 0;
                        }
                        
                        if (window.setSt) window.setSt();
                    };
                    
                    // ========== say() WRAPPER - AI CEVAPLARINI YAKALA ==========
                    // Manav içindeki say() fonksiyonunu wrap et - AI cevapları buradan geçiyor!
                    if (window.say && !window._origSay) {
                        window._origSay = window.say;
                        console.log('✅ Orijinal say() fonksiyonu kaydedildi');
                        
                        window.say = function(text) {
                            console.log('🗣️ say() çağrıldı! text:', text ? text.substring(0, 100) : '(empty)');
                            
                            // Web TTS'yi iptal et
                            if (window.SS) {
                                try {
                                    window.SS.cancel();
                                    console.log('🚫 Web TTS iptal edildi');
                                } catch (e) {
                                    console.warn('⚠️ Web TTS iptal hatası:', e);
                                }
                            }
                            
                            // Android native TTS'ye gönder
                            if (text && text.length > 0) {
                                console.log('🔊 Android.speak çağrılıyor:', text.substring(0, 100));
                                if (window.Android && window.Android.speak) {
                                    window.Android.speak(text);
                                } else {
                                    console.error('❌ Android.speak bulunamadı!');
                                }
                            }
                            
                            // Orijinal say()'i çağır (web TTS'siz döndürür)
                            var originalPromise = window._origSay ? window._origSay(text) : Promise.resolve();
                            return originalPromise;
                        };
                        
                        console.log('✅ say() fonksiyonu wrap edildi - AI cevapları Android TTS\'ye yönlendirilecek');
                    } else if (!window.say) {
                        console.warn('⚠️ window.say() fonksiyonu bulunamadı, 500ms sonra tekrar deneniyor...');
                        setTimeout(function() {
                            if (window.say && !window._origSay) {
                                window._origSay = window.say;
                                window.say = function(text) {
                                    console.log('🗣️ say() (delayed) çağrıldı:', text ? text.substring(0, 100) : '(empty)');
                                    if (window.SS) {
                                        try { window.SS.cancel(); } catch (e) {}
                                    }
                                    if (text && window.Android && window.Android.speak) {
                                        window.Android.speak(text);
                                    }
                                    return window._origSay ? window._origSay(text) : Promise.resolve();
                                };
                                console.log('✅ say() wrap edildi (delayed)');
                            }
                        }, 500);
                    }
                    
                    // ========== AI.start - Android Native ==========
                    window.AI.start = function() {
                        console.log('🎤 AI.start (PATCHED - Android Native)');
                        
                        if (!window.AndroidVoice) {
                            console.error('❌ AndroidVoice yok!');
                            return;
                        }
                        
                        if(window._singleVoiceBtn){
                            window._singleVoiceBtn.classList.remove('on');
                            window._singleVoiceBtn = null;
                            window.onSingleVoiceResult = null;
                        }

                        window.AI.A.on = 1;
                        window.AI.A.sp = 0;
                        window.AI.A.rec = 1;
                        window.AI.A.rdy = 1;
                        window.AI.A.hold = 0;
                        window.AI.A.act = Date.now();
                        
                        // Saat modu kontrolü - W.on aktif ise Bluetooth (watch), değilse telefon mikrofonu (phone)
                        var useWatch = !!(window.W && window.W.on);
                        var mode = useWatch ? 'watch' : 'phone';
                        console.log('🎤 Mikrofon modu:', mode, '(W.on=' + (window.W ? window.W.on : 'undefined') + ', useWatch=' + useWatch + ')');
                        
                        // Android Native Vosk başlat
                        window.AndroidVoice.startListening('onAIResult', mode);
                        
                        window.onAIResult = function(txt) {
                            console.log('🎤 AI Result:', txt);
                            
                            // AI.run fonksiyonunu çağır - speak=1 ile (TTS aktif)
                            if (window.AI && window.AI.run) {
                                console.log('▶️ AI.run çağrılıyor, speak=1 (TTS aktif)');
                                window.AI.run(txt, 0, 1).catch(function(e) {
                                    console.error('❌ AI.run error:', e);
                                });
                            }
                        };
                        
                        // UI güncelle (tüm butonlar ve durum metinleri)
                        if (window.AI.setSt) {
                            window.AI.setSt();
                        }
                        
                        // Toast göster
                        if (window.toast) {
                            window.toast(useWatch ? '⌚ Saat aranıyor... Saatte yeşil butona basın' : '📱 Telefon mikrofonundan dinliyorum');
                        }
                        
                        console.log('✅ AI.start tamamlandı');
                    };
                    
                    // ========== AI.stop - Android Native ==========
                    window.AI.stop = function() {
                        console.log('🛑 AI.stop (PATCHED)');
                        
                        window.AI.A.on = 0;
                        window.AI.A.sp = 0;
                        window.AI.A.rec = 0;
                        window.AI.A.rdy = 0;
                        window.AI.A.hold = 0;
                        
                        if (window.AndroidVoice) {
                            window.AndroidVoice.stopListening();
                        }
                        
                        // UI güncelle
                        if (window.AI.setSt) {
                            window.AI.setSt();
                        }
                        
                        if (window.toast) {
                            window.toast('🛑 Sesli asistan durduruldu');
                        }
                    };
                    
                    // ========== AI.speak - Android TTS ==========
                    window.AI.speak = function(text) {
                        console.log('🔊 TTS konuşuyor:', text);
                        
                        if (!text || text.trim() === '') {
                            console.warn('⚠️ TTS: Boş metin, atlanıyor');
                            return;
                        }
                        
                        window.AI.A.sp = 1; // Konuşma durumu
                        
                        if (window.Android && window.Android.speak) {
                            console.log('🔊 Android.speak çağrılıyor:', text);
                            window.Android.speak(text);
                            
                            // TTS bitince sp=0 yapacağız
                            setTimeout(function() {
                                window.AI.A.sp = 0;
                                if (window.AI && window.AI.setSt) window.AI.setSt();
                            }, text.length * 80); // Yaklaşık konuşma süresi
                        } else {
                            console.error('❌ Android.speak bulunamadı!');
                            window.AI.A.sp = 0;
                        }
                        
                        if (window.AI && window.AI.setSt) window.AI.setSt();
                    };
                    
                    console.log('✅ Speech API patch TAMAMLANDI');
                    if (window.Android) {
                        window.Android.log('✅ Sesli asistan, TTS ve saat modu hazır!');
                    }
                    
                } catch (e) {
                    console.error('❌ Patch error:', e.message, e.stack);
                    if (window.Android) {
                        window.Android.log('❌ Patch hatası: ' + e.message);
                    }
                }
            })();
        """.trimIndent()) { result ->
            Bridge.log("🔧 Patch result: $result")
        }
    }

    private fun checkAndRequestPermissions() {
        val permissions = mutableListOf<String>().apply {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_SCAN)
            }
            
            // Arama izinleri (Sesli asistan saat mikrofonu için gerekli)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                add(Manifest.permission.MANAGE_OWN_CALLS)
            }
            add(Manifest.permission.CALL_PHONE)
            add(Manifest.permission.READ_PHONE_STATE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                add(Manifest.permission.ANSWER_PHONE_CALLS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                add(Manifest.permission.READ_CALL_LOG)
            }
            
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            } else {
                add(Manifest.permission.READ_EXTERNAL_STORAGE)
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        }
        
        val notGranted = permissions.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        
        if (notGranted.isNotEmpty()) {
            Bridge.log("⚠️ ${notGranted.size} izin isteniyor...")
            
            // Kullanıcıya arama izni neden gerekli açıkla
            if (notGranted.any { it == Manifest.permission.CALL_PHONE || it == Manifest.permission.MANAGE_OWN_CALLS }) {
                Toast.makeText(
                    this,
                    "⌚ Sesli asistan saat mikrofonunu kullanmak için arama izni gereklidir (asel@watchmic araması)",
                    Toast.LENGTH_LONG
                ).show()
            }
            
            requestPermissions(notGranted.toTypedArray(), REQUEST_PERMISSIONS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_PERMISSIONS) {
            val granted = grantResults.count { it == PackageManager.PERMISSION_GRANTED }
            val total = grantResults.size
            Bridge.log("📋 İzinler: $granted/$total verildi")
            
            if (granted < total) {
                Toast.makeText(this, "Bazı özellikler için izin gerekli", Toast.LENGTH_LONG).show()
            }
            PrinterManager.autoConnectIfConfigured()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_FILE_CHOOSER) {
            fileUploadCallback?.onReceiveValue(
                WebChromeClient.FileChooserParams.parseResult(resultCode, data)
            )
            fileUploadCallback = null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            // Uygulamadan çık
            finishAffinity()
        }
    }

    override fun onPause() {
        super.onPause()
        webView.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroy() {
        Talk.onSessionStopped = null
        PrinterManager.uiListener = null
        LanSyncManager.uiListener = null
        runCatching { scaleManager.onEvent = null; scaleManager.disconnect() }
        runCatching { if (::dbHelper.isInitialized) dbHelper.close() }
        if (isFinishing) {
            runCatching { PrinterManager.disconnect() }
            runCatching { LanSyncManager.stopServer() }
        }
        webView.destroy()
        super.onDestroy()
    }

    /**
     * JavaScript <-> Android Köprüsü
     */
    inner class AndroidBridge {
        
        @JavascriptInterface
        fun log(message: String) {
            Bridge.log("📱 Manav: $message")
        }
        
        @JavascriptInterface
        fun startVoiceRecognition(callbackName: String, mode: String = "phone") {
            val useWatch = mode == "watch"
            Bridge.log("🎤 Sesli tanıma başlatılıyor (callback: $callbackName, mode: $mode, useWatch: $useWatch)")

            runOnUiThread {
                val cbKey = org.json.JSONObject.quote(callbackName)
                VoskRecognizer.onResult = { text ->
                    Bridge.log("🎤 Vosk tanıdı: $text")
                    webView.post {
                        val jsCode = "if(window[$cbKey]) { window[$cbKey](${org.json.JSONObject.quote(text)}); }"
                        webView.evaluateJavascript(jsCode, null)
                    }
                }

                if (VoskRecognizer.isInitialized()) {
                    VoskRecognizer.startRecognition()
                } else {
                    Bridge.log("⚠️ Vosk henüz başlatılmadı, arka planda başlatılıyor...")
                    initializeVosk()
                }

                TalkService.start(this@ManavActivity, fromWatch = false, useWatch = useWatch)

                val toastMsg = if (useWatch) {
                    "🎤 ⌚ Saat aranıyor... Saatte yeşil butona basın"
                } else {
                    "🎤 📱 Telefon mikrofonundan dinliyorum"
                }
                Toast.makeText(this@ManavActivity, toastMsg, Toast.LENGTH_SHORT).show()
                Bridge.log(if (useWatch) "⌚ Saat modu başlatıldı (Bluetooth SCO)" else "📱 Telefon mikrofonu modu başlatıldı")
            }
        }
        
        @JavascriptInterface
        fun stopVoiceRecognition() {
            Bridge.log("🛑 Sesli tanıma durduruluyor")
            runOnUiThread {
                VoskRecognizer.stop()
                Talk.stop() // Bu arama dahil her şeyi durduruyor
                Toast.makeText(this@ManavActivity, "🛑 Durduruldu", Toast.LENGTH_SHORT).show()
            }
        }
        
        @JavascriptInterface
        fun speak(text: String) {
            Bridge.log("🔊 TTS: $text")
            runOnUiThread {
                VoiceEngine.speak(text)
            }
        }
        
        @JavascriptInterface
        fun playAudio(text: String) {
            // Alias for speak() - Manav uses playAudio() 
            Bridge.log("🔊 playAudio (TTS): $text")
            runOnUiThread {
                VoiceEngine.speak(text)
            }
        }
        
        @JavascriptInterface
        fun stopAudio() {
            Bridge.log("🛑 stopAudio (TTS)")
            runOnUiThread {
                VoiceEngine.stop()
            }
        }

        @JavascriptInterface
        fun stopSpeaking() {
            stopAudio()
        }

        @JavascriptInterface
        fun getAvailableVoices(): String {
            return VoiceEngine.getAvailableVoicesJson()
        }
        
        @JavascriptInterface
        fun downloadFile(fileName: String, base64Data: String, mimeType: String) {
            handleExportFile(fileName, base64Data, mimeType, "save")
        }

        @JavascriptInterface
        fun handleExportFile(fileName: String, base64Data: String, mimeType: String, action: String = "save") {
            handleExportInternal(fileName, base64Data, mimeType, action)
        }

        @JavascriptInterface
        fun vibrate(duration: Long) {
            runOnUiThread {
                val vibrator = getSystemService(android.os.Vibrator::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(
                        android.os.VibrationEffect.createOneShot(
                            duration,
                            android.os.VibrationEffect.DEFAULT_AMPLITUDE
                        )
                    )
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(duration)
                }
            }
        }

        @JavascriptInterface
        fun shareText(text: String) {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                startActivity(Intent.createChooser(intent, "Paylaş"))
            }
        }

        @JavascriptInterface
        fun getDeviceInfo(): String {
            return """
                {
                    "model": "${Build.MODEL}",
                    "manufacturer": "${Build.MANUFACTURER}",
                    "version": "${Build.VERSION.RELEASE}",
                    "sdk": ${Build.VERSION.SDK_INT}
                }
            """.trimIndent()
        }

        @JavascriptInterface
        fun toast(message: String) {
            runOnUiThread {
                Toast.makeText(this@ManavActivity, message, Toast.LENGTH_SHORT).show()
            }
        }

        // ==================== TERMAL YAZICI KÖPRÜSÜ ====================

        @JavascriptInterface
        fun printerScan(): Boolean = PrinterManager.startScan()

        @JavascriptInterface
        fun printerStopScan() {
            PrinterManager.stopScan()
        }

        @JavascriptInterface
        fun printerGetPaired(): String = PrinterManager.getPairedDevicesJson()

        @JavascriptInterface
        fun printerConnect(address: String, name: String = "", transport: String = "auto") {
            PrinterManager.connectAsync(address, name, transport)
        }

        @JavascriptInterface
        fun printerDisconnect() {
            PrinterManager.disconnect()
        }

        @JavascriptInterface
        fun printerGetStatus(): String = PrinterManager.getStatusJson().toString()

        @JavascriptInterface
        fun printerPrintImage(
            base64Png: String,
            title: String = "Manav Fişi",
            copies: Int = 1,
            ditherOverride: String = ""
        ): Long {
            return PrinterManager.enqueueImage(base64Png, title, copies, ditherOverride.ifBlank { null })
        }

        @JavascriptInterface
        fun printerPrintText(text: String, title: String = "Not", copies: Int = 1): Long {
            return PrinterManager.enqueueText(text, title, copies)
        }

        @JavascriptInterface
        fun printerPrintTest(): Long = PrinterManager.enqueueTest()

        @JavascriptInterface
        fun printerReprintLast(): Boolean = PrinterManager.reprintLast()

        @JavascriptInterface
        fun printerClearQueue() {
            PrinterManager.clearQueue()
        }

        @JavascriptInterface
        fun printerSaveSettings(jsonStr: String): String {
            return PrinterManager.saveSettings(jsonStr).toJson().toString()
        }

        @JavascriptInterface
        fun printerGetSettings(): String {
            return PrinterManager.getSettings().toJson().toString()
        }

        @JavascriptInterface
        fun printerScanWifi(): Boolean = PrinterManager.startWifiScan()

        @JavascriptInterface
        fun printerScanUsb(): String = PrinterManager.getUsbPrintersJson()

        @JavascriptInterface
        fun printerQueryStatus() {
            PrinterManager.queryLiveStatusAsync()
        }

        // ==================== SQLITE VERİTABANI (WAL) ====================

        @JavascriptInterface
        fun dbLoadState(): String = dbHelper.loadInitialStateJson().toString()

        @JavascriptInterface
        fun dbSyncSnapshot(mainJson: String, depoJson: String) {
            dbHelper.syncSnapshotAsync(mainJson, depoJson)
        }

        @JavascriptInterface
        fun dbGetStats(): String = dbHelper.queryStats().toString()

        @JavascriptInterface
        fun printerPrintDocument(
            docJson: String,
            format: String = "A4",
            title: String = "Manav Belgesi",
            forceSystem: Boolean = false
        ): Long {
            val safeFmt = if (format.equals("A5", ignoreCase = true)) "A5" else "A4"
            if (!forceSystem && PrinterManager.isIppConnected()) {
                return PrinterManager.enqueueIppDocument(docJson, safeFmt, title)
            }
            val settings = PrinterManager.getSettings()
            val pdfBytes = DocumentPrintHelper.buildPdfBytes(docJson, safeFmt, settings)
            runOnUiThread {
                try {
                    DocumentPrintHelper.printWithSystemManager(this@ManavActivity, title, pdfBytes, safeFmt)
                } catch (e: Exception) {
                    Toast.makeText(this@ManavActivity, "Sistem yazdırma hatası: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
            return 1L
        }

        // ==================== BLUETOOTH TERAZİ (BASKÜL) ====================

        @JavascriptInterface
        fun scaleScan(): Boolean = scaleManager.startScan()

        @JavascriptInterface
        fun scaleStopScan() {
            scaleManager.stopScan()
        }

        @JavascriptInterface
        fun scaleConnect(address: String, name: String = "", transport: String = "auto") {
            scaleManager.connect(address, name, transport)
        }

        @JavascriptInterface
        fun scaleDisconnect() {
            scaleManager.disconnect()
        }

        @JavascriptInterface
        fun scaleGetStatus(): String = scaleManager.getStatusJson().toString()

        // ==================== YEREL OTOMATİK YEDEK & SİSTEM SAĞLIĞI ====================

        @JavascriptInterface
        fun backupSaveSnapshot(jsonStr: String, force: Boolean = false): String {
            return AutoBackupManager.saveSnapshot(this@ManavActivity, jsonStr, force).toString()
        }

        @JavascriptInterface
        fun backupList(): String {
            return AutoBackupManager.listBackups(this@ManavActivity).toString()
        }

        @JavascriptInterface
        fun backupRead(name: String): String {
            return AutoBackupManager.readBackup(this@ManavActivity, name) ?: ""
        }

        @JavascriptInterface
        fun getSystemHealth(): String {
            val bm = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val btEnabled = bm?.adapter?.isEnabled == true
            val hasBtPerms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
                    checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            } else true
            val hasAudio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            val hasCam = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            val hasNotif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else true
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            val battOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                pm?.isIgnoringBatteryOptimizations(packageName) == true
            } else true

            var trCount = 0
            try {
                val arr = org.json.JSONArray(VoiceEngine.getAvailableVoicesJson())
                for (i in 0 until arr.length()) {
                    val v = arr.getJSONObject(i)
                    if (v.optString("lang").lowercase().startsWith("tr") || v.optString("name").lowercase().contains("turk")) {
                        trCount++
                    }
                }
            } catch (_: Exception) {}

            val backups = AutoBackupManager.listBackups(this@ManavActivity)
            val lastBackup = if (backups.length() > 0) backups.getJSONObject(0).optString("name", "") else ""

            return org.json.JSONObject().apply {
                put("bluetoothEnabled", btEnabled)
                put("hasBtPermissions", hasBtPerms)
                put("hasAudioPermission", hasAudio)
                put("hasCameraPermission", hasCam)
                put("hasNotificationPermission", hasNotif)
                put("batteryOptIgnored", battOk)
                put("trTtsCount", trCount)
                put("backupCount", backups.length())
                put("lastBackupName", lastBackup)
                put("wifiIp", PrinterManager.getStatusJson().optString("localWifiIp", ""))
            }.toString()
        }

        @JavascriptInterface
        fun requestBatteryOptExemption() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    try {
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                            data = Uri.parse("package:$packageName")
                        }
                        startActivity(intent)
                    } catch (_: Exception) {
                        runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                    }
                }
            }
        }

        @JavascriptInterface
        fun openTtsInstall() {
            runOnUiThread {
                try {
                    startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
                } catch (_: Exception) {
                    runCatching { startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                }
            }
        }

        @JavascriptInterface
        fun openBluetoothSettings() {
            runOnUiThread {
                runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
            }
        }

        @JavascriptInterface
        fun requestAllMissingPermissions() {
            runOnUiThread { checkAndRequestPermissions() }
        }

        // ==================== VOSK ÖĞRENME & ALAN SÖZLÜĞÜ ====================

        @JavascriptInterface
        fun updateVoiceLexicon(wordsJson: String) {
            VoskRecognizer.updateLexicon(this@ManavActivity, wordsJson)
        }

        @JavascriptInterface
        fun saveVoiceCorrection(wrongPhrase: String, rightPhrase: String): String {
            return VoskRecognizer.saveCorrection(this@ManavActivity, wrongPhrase, rightPhrase)
        }

        @JavascriptInterface
        fun removeVoiceCorrection(wrongPhrase: String): String {
            return VoskRecognizer.removeCorrection(this@ManavActivity, wrongPhrase)
        }

        @JavascriptInterface
        fun getVoiceLearningState(): String {
            return VoskRecognizer.getLearningStateJson(this@ManavActivity)
        }

        // ==================== YEREL Wİ-Fİ / HOTSPOT SENKRONİZASYON ====================

        private fun resolveLanCallback(cbId: String, result: org.json.JSONObject) {
            val idJs = org.json.JSONObject.quote(cbId)
            val payloadJs = result.toString()
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    webView.evaluateJavascript(
                        "if(window.__lanCb && window.__lanCb[$idJs]) window.__lanCb[$idJs]($payloadJs);",
                        null
                    )
                }
            }
        }

        @JavascriptInterface
        fun lanGetStatus(): String = LanSyncManager.getStatusJson().toString()

        @JavascriptInterface
        fun lanDiscoverPeers(): Boolean = LanSyncManager.discoverPeers()

        @JavascriptInterface
        fun lanConnectManual(raw: String, cbId: String) {
            Thread {
                val res = LanSyncManager.connectByIpOrQr(raw)
                resolveLanCallback(cbId, res)
            }.start()
        }

        @JavascriptInterface
        fun lanSelectPeer(peerId: String): String = LanSyncManager.selectActivePeer(peerId).toString()

        @JavascriptInterface
        fun lanRemovePeer(peerId: String): String = LanSyncManager.removePeer(peerId).toString()

        @JavascriptInterface
        fun lanSetDeviceName(name: String): String = LanSyncManager.setDeviceName(name).toString()

        @JavascriptInterface
        fun lanSetLiveSync(enabled: Boolean, peerId: String): String =
            LanSyncManager.setLiveSync(enabled, peerId.ifBlank { null }).toString()

        @JavascriptInterface
        fun lanSetAutoPrintPeer(peerId: String, allow: Boolean) {
            LanSyncManager.setAutoPrintForPeer(peerId, allow)
        }

        @JavascriptInterface
        fun lanSendPrintRequest(peerId: String, jobJson: String, cbId: String) {
            Thread {
                val res = LanSyncManager.sendPrintRequest(peerId, jobJson)
                resolveLanCallback(cbId, res)
            }.start()
        }

        @JavascriptInterface
        fun lanRespondPrintRequest(requestId: String, accepted: Boolean, message: String) {
            LanSyncManager.respondPrintRequest(requestId, accepted, message)
        }

        @JavascriptInterface
        fun lanPushSync(peerId: String, payloadJson: String, cbId: String) {
            Thread {
                val res = LanSyncManager.pushSyncData(peerId, payloadJson)
                resolveLanCallback(cbId, res)
            }.start()
        }

        @JavascriptInterface
        fun lanPullSync(peerId: String, cbId: String) {
            Thread {
                val res = LanSyncManager.pullSyncData(peerId)
                resolveLanCallback(cbId, res)
            }.start()
        }

        @JavascriptInterface
        fun lanUpdateSnapshot(snapshotJson: String) {
            LanSyncManager.updateSnapshot(snapshotJson)
        }

        @JavascriptInterface
        fun openHotspotSettings() {
            runOnUiThread {
                val intents = listOf(
                    Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
                    Intent(Settings.ACTION_WIRELESS_SETTINGS),
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                )
                for (i in intents) {
                    val ok = runCatching { startActivity(i); true }.getOrDefault(false)
                    if (ok) break
                }
            }
        }

        @JavascriptInterface
        fun openWifiSettings() {
            runOnUiThread {
                runCatching { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            }
        }

        @JavascriptInterface
        fun lanStartLocalHotspot(cbId: String) {
            LanSyncManager.startLocalHotspot { res ->
                resolveLanCallback(cbId, res)
            }
        }

        @JavascriptInterface
        fun lanStopLocalHotspot(): String = LanSyncManager.stopLocalHotspot().toString()

        @JavascriptInterface
        fun lanSaveHotspotCreds(ssid: String, pass: String): String =
            LanSyncManager.saveHotspotCreds(ssid, pass).toString()

        @JavascriptInterface
        fun lanStopByUser(): String = LanSyncManager.stopByUser().toString()

        @JavascriptInterface
        fun lanRestartByUser(): String = LanSyncManager.restartByUser().toString()
    }

    private fun handleExportInternal(fileName: String, base64Data: String, mimeType: String, action: String) {
        val safeName = fileName.replace(Regex("[/\\\\:*?\"<>|]"), "_").ifBlank { "Manav_Dosya" }
        val safeMime = mimeType.ifBlank { "application/octet-stream" }
        val mode = action.lowercase().ifBlank { "save" }
        Bridge.log("📥 Dosya işleniyor ($mode): $safeName ($safeMime)")

        Thread({
            try {
                val cleanBase64 = base64Data.substringAfter("base64,", base64Data)
                val fileData = Base64.decode(cleanBase64, Base64.DEFAULT)

                val savedUri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    saveToMediaStoreDownloads(safeName, fileData, safeMime)
                } else {
                    saveToLegacyDownloads(safeName, fileData)
                }

                runOnUiThread {
                    if (savedUri == null) {
                        Toast.makeText(this@ManavActivity, "❌ Dosya kaydedilemedi", Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    when (mode) {
                        "share" -> shareExportedFile(savedUri, safeName, safeMime)
                        "open" -> {
                            Toast.makeText(this@ManavActivity, "✅ $safeName İndirilenler'e kaydedildi", Toast.LENGTH_SHORT).show()
                            openExportedFile(savedUri, safeMime)
                        }
                        else -> Toast.makeText(this@ManavActivity, "✅ $safeName İndirilenler klasörüne kaydedildi", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                Bridge.log("❌ Dosya indirme hatası: ${e.message}")
                runOnUiThread {
                    Toast.makeText(this@ManavActivity, "❌ İndirme başarısız: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }, "manav-export").start()
    }

    private fun saveToMediaStoreDownloads(fileName: String, fileData: ByteArray, mimeType: String): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = contentResolver
        fun insertWithMime(mime: String): Uri? {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            return resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }

        val uri = try {
            insertWithMime(mimeType)
        } catch (_: IllegalArgumentException) {
            insertWithMime("application/octet-stream")
        } ?: throw Exception("MediaStore URI oluşturulamadı")

        resolver.openOutputStream(uri)?.use { it.write(fileData) }
            ?: throw Exception("Dosya akışı açılamadı")

        val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        resolver.update(uri, done, null, null)
        Bridge.log("✅ MediaStore'a kaydedildi: $fileName (${fileData.size} bytes)")
        return uri
    }

    @Suppress("DEPRECATION")
    private fun saveToLegacyDownloads(fileName: String, fileData: ByteArray): Uri {
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!downloadsDir.exists()) downloadsDir.mkdirs()
        val file = File(downloadsDir, fileName)
        FileOutputStream(file).use { it.write(fileData) }
        Bridge.log("✅ Legacy Downloads'a kaydedildi: ${file.absolutePath} (${fileData.size} bytes)")
        return Uri.fromFile(file)
    }

    private fun openExportedFile(uri: Uri, mimeType: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Dosyayı aç"))
        } catch (e: Exception) {
            Bridge.log("⚠️ Dosya açılamadı: ${e.message}")
            Toast.makeText(this@ManavActivity, "Dosya İndirilenler'e kaydedildi; uygun görüntüleyici uygulama bulunamadı", Toast.LENGTH_LONG).show()
        }
    }

    private fun shareExportedFile(uri: Uri, fileName: String, mimeType: String) {
        try {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, fileName)
                clipData = ClipData.newRawUri(fileName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Dosyayı paylaş"))
        } catch (e: Exception) {
            Bridge.log("⚠️ Dosya paylaşılamadı: ${e.message}")
            Toast.makeText(this@ManavActivity, "❌ Paylaşım açılamadı: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
