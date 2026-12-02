package app.asel.watchmic

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.LoudnessEnhancer
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.tanh

object VoiceEngine {

    private var tts: TextToSpeech? = null
    private var appContext: Context? = null
    private val starting = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)
    private val speaking = AtomicBoolean(false)
    @Volatile private var pendingText: String? = null
    @Volatile private var lastEnd = 0L

    // Saat araması (Bluetooth SCO) ses yükseltme durumu
    @Volatile private var activeBoostUtteranceId: String? = null
    @Volatile private var activeBoostFile: File? = null
    @Volatile private var activeBoostRawText: String? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var activeEnhancer: LoudnessEnhancer? = null
    private val boostAborted = AtomicBoolean(false)

    /** TTS bitince (veya hata verince) çağrılır; JS'e haber vermek için. */
    @Volatile var onTTSCompleted: (() -> Unit)? = null

    fun init(ctx: Context) {
        val c = ctx.applicationContext
        appContext = c
        if (!starting.compareAndSet(false, true)) return
        tts = TextToSpeech(c) { status ->
            val t = tts
            if (status == TextToSpeech.SUCCESS && t != null) {
                val r = t.setLanguage(Locale("tr", "TR"))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    Bridge.log("VoiceEngine: ⚠️ Türkçe ses verisi yok! Ayarlar > Metinden sese bölümünden Türkçe sesi indirin")
                }
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        speaking.set(true)
                        if (utteranceId == null || !utteranceId.startsWith("wm_boost_")) {
                            Bridge.log("VoiceEngine: TTS başladı")
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        if (utteranceId != null && utteranceId == activeBoostUtteranceId) {
                            val wav = activeBoostFile
                            val fallbackTxt = activeBoostRawText
                            activeBoostUtteranceId = null
                            Thread {
                                val ok = if (wav != null && !boostAborted.get()) {
                                    playBoostedWatchWav(wav)
                                } else {
                                    false
                                }
                                runCatching { wav?.delete() }
                                if (!ok && !boostAborted.get() && !fallbackTxt.isNullOrBlank()) {
                                    Bridge.log("VoiceEngine: Boost yedek doğrudan speak()'e dönüldü")
                                    speakDirect(fallbackTxt, inCall = true)
                                } else {
                                    finish()
                                }
                            }.start()
                            return
                        }
                        Bridge.log("VoiceEngine: TTS bitti")
                        finish()
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        Bridge.log("VoiceEngine: TTS hatası")
                        if (utteranceId != null && utteranceId == activeBoostUtteranceId) {
                            val fallback = activeBoostRawText
                            activeBoostUtteranceId = null
                            if (!fallback.isNullOrBlank() && !boostAborted.get()) {
                                speakDirect(fallback, inCall = true)
                                return
                            }
                        }
                        finish()
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        Bridge.log("VoiceEngine: TTS hatası kod=$errorCode")
                        if (utteranceId != null && utteranceId == activeBoostUtteranceId) {
                            val fallback = activeBoostRawText
                            activeBoostUtteranceId = null
                            if (!fallback.isNullOrBlank() && !boostAborted.get()) {
                                speakDirect(fallback, inCall = true)
                                return
                            }
                        }
                        finish()
                    }

                    override fun onStop(utteranceId: String?, interrupted: Boolean) {
                        speaking.set(false)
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
        val safe = text.take(TextToSpeech.getMaxSpeechInputLength() - 1)
        if (safe.isBlank()) return

        stopBoostTrack()
        boostAborted.set(false)

        if (inCall) {
            val ctx = appContext
            if (ctx != null) {
                try {
                    val am = ctx.getSystemService(AudioManager::class.java)
                    am?.setStreamVolume(
                        AudioManager.STREAM_VOICE_CALL,
                        am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL),
                        0
                    )
                } catch (_: Exception) {}

                val outFile = File(ctx.cacheDir, "wm_tts_boost_${System.nanoTime()}.wav")
                val uttId = "wm_boost_${System.nanoTime()}"
                activeBoostUtteranceId = uttId
                activeBoostFile = outFile
                activeBoostRawText = safe
                speaking.set(true)

                val synthRes = runCatching {
                    t.synthesizeToFile(safe, Bundle(), outFile, uttId)
                }.getOrDefault(TextToSpeech.ERROR)

                Bridge.log("VoiceEngine: Saat Boost TTS sentezi=$synthRes metin=$safe")
                if (synthRes == TextToSpeech.SUCCESS) return
                activeBoostUtteranceId = null
                runCatching { outFile.delete() }
            }
        }

        speakDirect(safe, inCall)
    }

    private fun speakDirect(safe: String, inCall: Boolean) {
        val t = tts ?: return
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
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f)
        }
        speaking.set(true)
        val r = t.speak(safe, TextToSpeech.QUEUE_FLUSH, params, "wm_${System.nanoTime()}")
        Bridge.log("VoiceEngine: speak sonucu=$r inCall=$inCall metin=$safe")
        if (r != TextToSpeech.SUCCESS) finish()
    }

    /**
     * Saat hoparlöründe kısık kalan Bluetooth SCO çıkışını yumuşak limiter (+9 dB PCM) +
     * LoudnessEnhancer (+11 dB) ile net ve patlamasız yükselterek çalar.
     */
    private fun playBoostedWatchWav(file: File): Boolean {
        if (!file.exists() || file.length() < 48) return false
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return false
        if (bytes.size < 48 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF") return false

        var pos = 12
        var sampleRate = 22050
        var channels = 1
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0

        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (pos + 8 <= bytes.size) {
            val chunkId = String(bytes, pos, 4, Charsets.US_ASCII)
            val chunkSize = bb.getInt(pos + 4)
            val bodyStart = pos + 8
            if (chunkSize < 0 || bodyStart + chunkSize > bytes.size) break
            if (chunkId == "fmt " && chunkSize >= 16) {
                channels = bb.getShort(bodyStart + 2).toInt() and 0xFFFF
                sampleRate = bb.getInt(bodyStart + 4)
                bitsPerSample = bb.getShort(bodyStart + 14).toInt() and 0xFFFF
            } else if (chunkId == "data") {
                dataOffset = bodyStart
                dataSize = chunkSize
                break
            }
            pos = bodyStart + chunkSize + (chunkSize and 1)
        }

        if (dataOffset < 0 || dataSize <= 0 || bitsPerSample != 16) return false

        val pcmCount = dataSize / 2
        val pcm = ShortArray(pcmCount)
        val dataBuf = ByteBuffer.wrap(bytes, dataOffset, dataSize).order(ByteOrder.LITTLE_ENDIAN)
        // Yumuşak doygunluklu kazanç: normal konuşmayı ~2.8x (+9 dB) yükseltir, tepeyi kırmaz
        val gain = 2.85
        for (i in 0 until pcmCount) {
            val s = dataBuf.short.toDouble() / 32768.0
            val boosted = tanh(s * gain) * 0.96
            pcm[i] = (boosted * 32767.0).toInt().coerceIn(-32767, 32767).toShort()
        }

        val chMask = if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, chMask, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(4096)

        var track: AudioTrack? = null
        var enhancer: LoudnessEnhancer? = null
        return try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setChannelMask(chMask)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(minBuf * 2)
                .build()

            activeTrack = track
            enhancer = runCatching {
                LoudnessEnhancer(track.audioSessionId).apply {
                    setTargetGain(1050) // +10.5 dB ekstra temiz ses yükseltme
                    enabled = true
                }
            }.getOrNull()
            activeEnhancer = enhancer

            speaking.set(true)
            track.play()
            Bridge.log("VoiceEngine: Saat Boost AudioTrack başladı (${sampleRate}Hz, ${pcmCount} örnek)")

            var idx = 0
            val step = 2048
            while (idx < pcmCount && !boostAborted.get()) {
                val len = minOf(step, pcmCount - idx)
                val written = track.write(pcm, idx, len)
                if (written <= 0) break
                idx += written
            }
            if (!boostAborted.get()) {
                runCatching { track.stop() }
            }
            true
        } catch (e: Exception) {
            Bridge.log("VoiceEngine: Saat Boost çalma hatası: ${e.message}")
            false
        } finally {
            activeTrack = null
            activeEnhancer = null
            runCatching { enhancer?.release() }
            runCatching { track?.release() }
        }
    }

    private fun stopBoostTrack() {
        boostAborted.set(true)
        activeBoostUtteranceId = null
        runCatching { activeBoostFile?.delete() }
        activeBoostFile = null
        activeBoostRawText = null
        runCatching {
            activeTrack?.pause()
            activeTrack?.flush()
            activeTrack?.stop()
        }
        runCatching { activeEnhancer?.release() }
        activeEnhancer = null
    }

    /** Vosk'u kendi sesimizi dinlemekten ve yankıdan korumak için. */
    fun isBusy(): Boolean = speaking.get() || System.currentTimeMillis() - lastEnd < 900

    fun stop() {
        stopBoostTrack()
        runCatching { tts?.stop() }
        speaking.set(false)
    }

    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null
        ready.set(false)
        starting.set(false)
        speaking.set(false)
    }

    fun getAvailableVoicesJson(): String {
        val t = tts
        if (t == null || !ready.get()) return "[]"

        val voices = try {
            val voiceSet = t.voices
            voiceSet?.mapNotNull { voice ->
                val locale = voice.locale
                val name = voice.name
                val isLocal = !voice.isNetworkConnectionRequired
                """{"name":"${name.replace("\"", "\\\"")}","lang":"${locale}","localService":$isLocal,"default":${locale.language == "tr"}}"""
            }?.joinToString(",") ?: ""
        } catch (e: Exception) {
            Bridge.log("VoiceEngine: Sesler alınırken hata: ${e.message}")
            ""
        }
        return "[$voices]"
    }
}
