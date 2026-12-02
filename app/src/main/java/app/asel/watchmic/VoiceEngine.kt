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
                // Sesi arama (SCO / saat) akışına yönlendir - gerçek ayar speak()'te yapılıyor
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
        val t = tts ?: return
        val inCall = Talk.conn?.connectionState == android.telecom.Connection.STATE_ACTIVE

        t.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(if (inCall) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        val params = Bundle().apply {
            putInt(
                TextToSpeech.Engine.KEY_PARAM_STREAM,
                if (inCall) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC
            )
        }
        val safe = text.take(TextToSpeech.getMaxSpeechInputLength() - 1)
        speaking.set(true)
        val r = t.speak(safe, TextToSpeech.QUEUE_FLUSH, params, "wm_${System.nanoTime()}")
        Bridge.log("VoiceEngine: speak sonucu=$r inCall=$inCall metin=$safe")
        if (r != TextToSpeech.SUCCESS) finish()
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

    fun getAvailableVoicesJson(): String {
        Bridge.log("VoiceEngine: getAvailableVoicesJson() çağrıldı, ready=${ready.get()}, tts=$tts")
        
        val t = tts
        if (t == null) {
            Bridge.log("VoiceEngine: TTS henüz başlatılmamış!")
            return "[]"
        }
        
        if (!ready.get()) {
            Bridge.log("VoiceEngine: TTS henüz hazır değil, boş liste dönüyor")
            return "[]"
        }
        
        val voices = try {
            val voiceSet = t.voices
            Bridge.log("VoiceEngine: t.voices = $voiceSet (${voiceSet?.size ?: 0} ses)")
            
            voiceSet?.mapNotNull { voice ->
                // Her ses için JSON objesi oluştur
                val locale = voice.locale
                val name = voice.name
                val isLocal = !voice.isNetworkConnectionRequired
                
                val json = """{"name":"${name.replace("\"", "\\\"")}","lang":"${locale.toString()}","localService":$isLocal,"default":${locale.language == "tr"}}"""
                Bridge.log("VoiceEngine: Ses eklendi: $name ($locale)")
                json
            }?.joinToString(",") ?: ""
        } catch (e: Exception) {
            Bridge.log("VoiceEngine: Sesler alınırken hata: ${e.message}")
            e.printStackTrace()
            ""
        }
        
        val result = "[$voices]"
        Bridge.log("VoiceEngine: Döndürülen JSON uzunluğu: ${result.length}")
        return result
    }
}
