package app.asel.watchmic

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sesli asistan için TTS ve Speech Recognition motoru
 */
object VoiceEngine {
    
    private var tts: TextToSpeech? = null
    private var context: Context? = null
    private val initialized = AtomicBoolean(false)
    private val speaking = AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())
    
    fun init(ctx: Context) {
        if (initialized.get()) return
        context = ctx.applicationContext
        
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("tr", "TR")
                initialized.set(true)
                Bridge.log("VoiceEngine: TTS başlatıldı")
            } else {
                Bridge.log("VoiceEngine: TTS başlatılamadı, status=$status")
            }
        }
        
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {
                speaking.set(true)
                Bridge.log("VoiceEngine: TTS başladı")
            }
            
            override fun onDone(utteranceId: String?) {
                speaking.set(false)
                Bridge.log("VoiceEngine: TTS tamamlandı")
            }
            
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                speaking.set(false)
                Bridge.log("VoiceEngine: TTS hatası")
            }
        })
    }
    
    fun speak(text: String) {
        if (!initialized.get()) {
            Bridge.log("VoiceEngine: TTS henüz hazır değil")
            return
        }
        
        handler.post {
            try {
                val params = HashMap<String, String>()
                params[TextToSpeech.Engine.KEY_PARAM_UTTERANCE_ID] = "watchmic_${System.currentTimeMillis()}"
                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params)
                Bridge.log("VoiceEngine: Konuşuluyor: $text")
            } catch (e: Exception) {
                Bridge.log("VoiceEngine: speak hatası: ${e.message}")
            }
        }
    }
    
    fun isSpeaking(): Boolean = speaking.get()
    
    fun stop() {
        try {
            tts?.stop()
            speaking.set(false)
        } catch (e: Exception) {
            Bridge.log("VoiceEngine: stop hatası: ${e.message}")
        }
    }
    
    fun shutdown() {
        try {
            tts?.shutdown()
            tts = null
            initialized.set(false)
            speaking.set(false)
        } catch (e: Exception) {
            Bridge.log("VoiceEngine: shutdown hatası: ${e.message}")
        }
    }
    
    /**
     * PCM audio'yu saate çal (TTS çıktısı için)
     */
    fun playToWatch(pcm: ShortArray, sampleRate: Int = 16000) {
        Thread({
            try {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
                    
                val fmt = AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
                    
                val track = AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(sampleRate)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                    
                track.play()
                var offset = 0
                while (offset < pcm.size) {
                    val written = track.write(pcm, offset, minOf(2048, pcm.size - offset))
                    if (written <= 0) break
                    offset += written
                }
                Thread.sleep(500)
                track.stop()
                track.release()
            } catch (e: Exception) {
                Bridge.log("VoiceEngine: playToWatch hatası: ${e.message}")
            }
        }, "voice-playback").start()
    }
}
