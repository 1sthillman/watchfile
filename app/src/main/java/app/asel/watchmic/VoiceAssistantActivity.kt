package app.asel.watchmic

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.File

/**
 * Sesli asistan WebView - saatten gelen sesi web asistana yönlendirir
 */
class VoiceAssistantActivity : Activity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // VoiceEngine'i TTS için başlat
        VoiceEngine.init(applicationContext)
        
        // TTS bittiğinde WebView'e bildir
        VoiceEngine.onTTSCompleted = {
            runOnUiThread {
                webView.evaluateJavascript("window.onTTSCompleted && window.onTTSCompleted()", null)
            }
        }
        
        webView = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                allowFileAccess = true
                allowContentAccess = true
            }
            
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                    Bridge.log("WebView: ${msg.message()}")
                    return true
                }
                
                // Mikrofon izni otomatik ver
                override fun onPermissionRequest(request: PermissionRequest) {
                    Bridge.log("WebView izin isteği: ${request.resources.joinToString()}")
                    runOnUiThread {
                        request.grant(request.resources)
                        Bridge.log("WebView izinleri verildi")
                    }
                }
            }
            
            webViewClient = WebViewClient()
            
            addJavascriptInterface(AndroidBridge(), "Android")
        }

        setContentView(webView)
        
        // Assets'tan HTML yükle (GitHub Pages yerine)
        webView.loadUrl("file:///android_asset/assistant.html")
        
        // Vosk'u başlat (WebView oluşturulduktan SONRA)
        initVosk()
    }

    override fun onDestroy() {
        VoiceEngine.stop()
        VoskRecognizer.shutdown()
        super.onDestroy()
    }
    
    private fun jsStr(s: String): String = org.json.JSONObject.quote(s)
    
    private fun initVosk() {
        Bridge.log("Vosk başlatılıyor...")
        
        // Model'i assets'tan internal storage'a kopyala
        val modelDir = File(filesDir, "vosk-model-small-tr-0.3")
        
        Thread({
            try {
                if (!modelDir.exists()) {
                    Bridge.log("Model assets'tan kopyalanıyor...")
                    copyVoskModelFromAssets(modelDir)
                    Bridge.log("✅ Model kopyalandı: ${modelDir.absolutePath}")
                } else {
                    Bridge.log("Model zaten mevcut: ${modelDir.absolutePath}")
                }
                
                // Vosk callback'lerini ayarla
                VoskRecognizer.onReady = {
                    Bridge.log("✅ Vosk modeli hazır - Offline mod aktif!")
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "document.getElementById('statusText').innerHTML = '✅ Offline Vosk aktif - İnternet gerektirmez'", 
                            null
                        )
                    }
                }
                
                VoskRecognizer.onResult = { text ->
                    Bridge.log("🎤 Vosk tanıdı: $text")
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "window.onAndroidRecognitionResult && window.onAndroidRecognitionResult(${jsStr(text)})", null)
                    }
                }
                
                VoskRecognizer.onPartialResult = { partial ->
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "(function(){var e=document.getElementById('statusText'); if(e) e.textContent='🎤 '+${jsStr(partial)};})()", null)
                    }
                }
                
                VoskRecognizer.onError = { error ->
                    Bridge.log("❌ Vosk hatası: $error")
                    runOnUiThread {
                        webView.evaluateJavascript(
                            "(function(){var e=document.getElementById('statusText'); if(e) e.textContent=${jsStr("❌ $error")};})()", null)
                    }
                }
                
                // Vosk'u başlat
                VoskRecognizer.init(applicationContext, modelDir.absolutePath)
            } catch (e: Exception) {
                Bridge.log("Vosk başlatma hatası: ${e.message}")
            }
        }, "vosk-init").start()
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

    override fun onBackPressed() {
        if (webView.canGoBack()) {
            webView.goBack()
        } else {
            super.onBackPressed()
        }
    }

    /**
     * JavaScript <-> Android köprüsü
     */
    inner class AndroidBridge {
        
        @JavascriptInterface
        fun log(message: String) {
            Bridge.log("JS: $message")
        }
        
        @JavascriptInterface
        fun startVoiceSession() {
            Bridge.log("WebView sesli oturum başlatma isteği")
            runOnUiThread {
                // Sadece Vosk'u kullan (TalkService ve Vosk)
                TalkService.start(applicationContext, fromWatch = false)
            }
        }
        
        @JavascriptInterface
        fun stopVoiceSession() {
            Bridge.log("WebView sesli oturum durdurma isteği")
            VoskRecognizer.stop()
            VoiceEngine.stop()
            Talk.stop()
        }
        
        @JavascriptInterface
        fun playAudio(text: String) {
            Bridge.log("WebView TTS isteği: $text")
            runOnUiThread {
                VoiceEngine.speak(text)
            }
        }
        
        @JavascriptInterface
        fun stopSpeaking() {
            runOnUiThread {
                VoiceEngine.stop()
            }
        }
        
        @JavascriptInterface
        fun getAvailableVoices(): String {
            // Android TTS'teki mevcut sesleri JSON olarak döndür
            return VoiceEngine.getAvailableVoicesJson()
        }
    }
}
