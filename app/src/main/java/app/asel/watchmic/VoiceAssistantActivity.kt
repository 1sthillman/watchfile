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

/**
 * Sesli asistan WebView - saatten gelen sesi web asistana yönlendirir
 */
class VoiceAssistantActivity : Activity() {

    private lateinit var webView: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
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
                TalkService.start(applicationContext, fromWatch = false)
            }
        }
        
        @JavascriptInterface
        fun stopVoiceSession() {
            Bridge.log("WebView sesli oturum durdurma isteği")
            Talk.stop()
        }
        
        @JavascriptInterface
        fun playAudio(text: String) {
            Bridge.log("WebView TTS isteği: $text")
            // TTS sesini saate yönlendir
            VoiceEngine.speak(text)
        }
    }
}
