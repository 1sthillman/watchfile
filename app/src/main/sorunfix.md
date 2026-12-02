Kodu inceledim. Sesli yanıtın çalışmamasının bir ana nedeni ve üç yan nedeni var. Aşağıda hepsinin düzeltmesi var.

## Bulduğum sorunlar

1. **Asıl neden: `window.speechSynthesis = {...}` ataması sessizce başarısız oluyor.** Chrome/WebView'de `speechSynthesis` salt okunur bir özellik. Düz atama hata vermez, ama hiçbir şey değiştirmez. Sayfa hâlâ WebView'in kendi (sessiz) `speechSynthesis` nesnesini kullanıyor ve `Android.playAudio()` hiç çağrılmıyor. `Object.defineProperty` ile değiştirmek gerekiyor.
2. **Override çok geç yapılıyor.** `onPageFinished`, sayfanın kendi script'leri çalıştıktan sonra tetikleniyor. Düzeltme, shim'i HTML'in en başında yüklemek.
3. **Üç ayrı tanıyıcı aynı anda mikrofonu kapışıyor.** Vosk (TalkService içinde), Android `SpeechRecognizer` (3 sn sonra) ve TTS bitince otomatik başlayan `startListening()` birbirini bozuyor. Üstelik Vosk, TTS'in kendi sesini saatin mikrofonundan geri dinleyip yankı döngüsüne giriyor.
4. **TTS sesi saate gitmiyor.** TTS varsayılan olarak medya akışına çalar, yani telefon hoparlörüne. Arama sırasında saate gitmesi için `USAGE_VOICE_COMMUNICATION` verilmeli.

Ayrıca iki küçük hata var:
- TTS hazır değilse `speak()` sessizce çıkıyor ve sayfa `onend`'i sonsuza kadar bekliyor.
- `evaluateJavascript("...('$text')")` içindeki tırnak işareti (örneğin `bugün'ün`) JavaScript'i bozuyor.

## 1) Yeni dosya: `app/src/main/assets/tts_shim.js`

```javascript
(function () {
  if (window.__ttsShimInstalled) return;
  window.__ttsShimInstalled = true;

  function Utterance(text) {
    this.text = text === undefined ? '' : String(text);
    this.lang = 'tr-TR';
    this.rate = 1; this.pitch = 1; this.volume = 1; this.voice = null;
    this.onstart = null; this.onend = null; this.onerror = null; this.onboundary = null;
    this._l = {};
  }
  Utterance.prototype.addEventListener = function (t, f) {
    (this._l[t] = this._l[t] || []).push(f);
  };
  Utterance.prototype.removeEventListener = function (t, f) {
    this._l[t] = (this._l[t] || []).filter(function (x) { return x !== f; });
  };
  Utterance.prototype._fire = function (type, extra) {
    var ev = { type: type, target: this, utterance: this, charIndex: 0, elapsedTime: 0, name: '' };
    if (extra) for (var k in extra) ev[k] = extra[k];
    var h = this['on' + type];
    if (typeof h === 'function') { try { h.call(this, ev); } catch (e) { console.error('utterance.on' + type + ': ' + e.message); } }
    (this._l[type] || []).slice().forEach(function (f) {
      try { f.call(this, ev); } catch (e) { console.error('listener ' + type + ': ' + e.message); }
    }, this);
  };

  var current = null, queue = [];

  function next() {
    if (current || !queue.length) return;
    current = queue.shift();
    synth.speaking = true;
    synth.pending = queue.length > 0;
    var u = current;
    if (!(window.Android && window.Android.playAudio)) {
      console.error('Android.playAudio yok');
      current = null; synth.speaking = false;
      u._fire('error', { error: 'not-supported' });
      return;
    }
    u._fire('start');
    window.Android.playAudio(u.text);
  }

  var voice = { lang: 'tr-TR', name: 'Android TTS', localService: true, default: true, voiceURI: 'android-tts' };

  var synth = {
    speaking: false, pending: false, paused: false, onvoiceschanged: null,
    speak: function (u) { queue.push(u); synth.pending = queue.length > 1; next(); },
    cancel: function () {
      queue = []; current = null; synth.speaking = false; synth.pending = false;
      if (window.Android && window.Android.stopSpeaking) window.Android.stopSpeaking();
    },
    pause: function () {}, resume: function () {},
    getVoices: function () { return [voice]; },
    addEventListener: function () {}, removeEventListener: function () {}
  };

  // Android TTS bitince Kotlin bunu çağırır
  window.onTTSCompleted = function () {
    var u = current; current = null; synth.speaking = false;
    if (u) u._fire('end');
    next();
  };

  // ÖNEMLİ: düz atama (window.speechSynthesis = ...) sessizce başarısız olur
  try {
    Object.defineProperty(window, 'speechSynthesis', { value: synth, configurable: true, writable: true });
  } catch (e) {
    try { window.speechSynthesis = synth; } catch (e2) {}
  }
  window.SpeechSynthesisUtterance = Utterance;
  console.log('TTS shim yuklendi, aktif mi: ' + (window.speechSynthesis === synth));
})();
```

**`assistant.html` içinde `<head>`'in EN ÜSTÜNE** (diğer tüm script'lerden önce) şunu ekle:

```html
<script src="tts_shim.js"></script>
```

## 2) `VoiceEngine.kt` (tamamen değiştir)

Artık sadece TTS yapıyor. Tanıma işini Vosk yapıyor.

```kotlin
package app.asel.watchmic

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object VoiceEngine {

    private var tts: TextToSpeech? = null
    private val starting = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)
    private val speaking = AtomicBoolean(false)
    @Volatile private var pendingText: String? = null
    @Volatile private var lastEnd = 0L

    /** TTS bitince (veya hata verince) çağrılır; JS'e haber vermek için. */
    @Volatile var onTTSCompleted: (() -> Unit)? = null

    fun init(ctx: Context) {
        if (!starting.compareAndSet(false, true)) return
        tts = TextToSpeech(ctx.applicationContext) { status ->
            val t = tts
            if (status == TextToSpeech.SUCCESS && t != null) {
                val r = t.setLanguage(Locale("tr", "TR"))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    Bridge.log("VoiceEngine: ⚠️ Türkçe ses verisi yok! Ayarlar > Metinden sese bölümünden Türkçe sesi indirin")
                }
                // Sesi arama (SCO / saat) akışına yönlendir
                t.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        speaking.set(true)
                        Bridge.log("VoiceEngine: TTS başladı")
                    }
                    override fun onDone(utteranceId: String?) {
                        Bridge.log("VoiceEngine: TTS bitti")
                        finish()
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        Bridge.log("VoiceEngine: TTS hatası")
                        finish()
                    }
                    override fun onError(utteranceId: String?, errorCode: Int) {
                        Bridge.log("VoiceEngine: TTS hatası kod=$errorCode")
                        finish()
                    }
                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        speaking.set(false) // yeni konuşma/iptal; JS'e bildirme
                    }
                })
                ready.set(true)
                Bridge.log("VoiceEngine: TTS hazır")
                pendingText?.let { pendingText = null; speak(it) }
            } else {
                starting.set(false)
                Bridge.log("VoiceEngine: TTS başlatılamadı, status=$status (TTS motoru yüklü mü?)")
            }
        }
    }

    private fun finish() {
        speaking.set(false)
        lastEnd = System.currentTimeMillis()
        onTTSCompleted?.invoke()
    }

    fun speak(text: String) {
        if (!ready.get()) {
            Bridge.log("VoiceEngine: TTS henüz hazır değil, sıraya alındı")
            pendingText = text
            return
        }
        val safe = text.take(TextToSpeech.getMaxSpeechInputLength() - 1)
        val params = Bundle().apply {
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_VOICE_CALL)
        }
        speaking.set(true)
        val r = tts?.speak(safe, TextToSpeech.QUEUE_FLUSH, params, "wm_${System.nanoTime()}")
        Bridge.log("VoiceEngine: speak sonucu=$r metin=$safe")
        if (r != TextToSpeech.SUCCESS) finish() // sayfa takılı kalmasın
    }

    /** Vosk'u kendi sesimizi dinlemekten korumak için. */
    fun isBusy(): Boolean = speaking.get() || System.currentTimeMillis() - lastEnd < 700

    fun stop() {
        runCatching { tts?.stop() }
        speaking.set(false)
    }

    fun shutdown() {
        runCatching { tts?.stop(); tts?.shutdown() }
        tts = null
        ready.set(false)
        starting.set(false)
        speaking.set(false)
    }
}
```

## 3) `TalkService.kt`: tek satırlık değişiklik

Kayıt döngüsündeki Vosk bloğunu şununla değiştir. TTS konuşurken Vosk'a ses gitmez:

```kotlin
// Vosk'a ses verisini gönder (TTS konuşurken kendi sesimizi dinlemeyelim)
if (VoskRecognizer.isInitialized() && !VoiceEngine.isBusy()) {
    VoskRecognizer.processAudioData(buf.copyOf(n))
}
```

## 4) `VoiceAssistantActivity.kt` değişiklikleri

**a)** `webViewClient` bloğunu tamamen sil ve `overrideSpeechSynthesis()` fonksiyonunu da sil. Shim artık HTML'den yükleniyor.

**b)** `onCreate` içinde `VoiceEngine.init(...)` satırının hemen altına ekle:

```kotlin
VoiceEngine.onTTSCompleted = {
    runOnUiThread { webView.evaluateJavascript("window.onTTSCompleted && window.onTTSCompleted()", null) }
}
```

**c)** Dosyanın içine bu yardımcıyı ekle:

```kotlin
private fun jsStr(s: String): String = org.json.JSONObject.quote(s)
```

**d)** `initVosk()` içindeki üç callback'te string birleştirmeyi değiştir:

```kotlin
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
            "document.getElementById('statusText').textContent = '🎤 ' + ${jsStr(partial)}", null)
    }
}
VoskRecognizer.onError = { error ->
    Bridge.log("❌ Vosk hatası: $error")
    runOnUiThread {
        webView.evaluateJavascript(
            "document.getElementById('statusText').textContent = ${jsStr("❌ $error")}", null)
    }
}
```

**e)** `AndroidBridge` içinde `startVoiceSession`, `stopVoiceSession` ve `playAudio` fonksiyonlarını şunlarla değiştir. `SpeechRecognizer` kısmı tamamen gidiyor:

```kotlin
@JavascriptInterface
fun startVoiceSession() {
    Bridge.log("WebView sesli oturum başlatma isteği")
    runOnUiThread { TalkService.start(applicationContext, fromWatch = false) }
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
    runOnUiThread { VoiceEngine.speak(text) }
}

@JavascriptInterface
fun stopSpeaking() {
    runOnUiThread { VoiceEngine.stop() }
}
```

## 5) Manifest (küçük temizlik)

`TalkService` için sadece mikrofon yeterli, kamera türü gereksiz yere izin sorunu çıkarabilir:

```xml
android:foregroundServiceType="microphone"
```

`CAPTURE_AUDIO_OUTPUT` iznini de sil. Sıradan uygulamalara verilmez ve lint hatası verir.

## Test ederken logcat'te (etiket: `WatchMic`) bunlara bak

- `TTS shim yuklendi, aktif mi: true`: shim çalışıyor demek. `false` yazarsa script tag'i yanlış yerde.
- `WebView TTS isteği: ...`: sayfa artık bizim `playAudio`'yu çağırıyor.
- `VoiceEngine: TTS hazır` ve `TTS başladı`: konuşma başladı.
- `⚠️ Türkçe ses verisi yok`: telefonda Türkçe TTS sesi indirilmemiş. Ayarlar > Metinden sese kısmından Google TTS için Türkçe sesi indir.

Not: `assistant.html` dosyasını görmedim. Shim, sayfanın standart `speechSynthesis.speak(new SpeechSynthesisUtterance(...))` yöntemini kullandığını varsayıyor. Düzeltmelerden sonra hâlâ ses yoksa logcat çıktısını ve `assistant.html` dosyasını gönder, nedenini hemen buluruz.