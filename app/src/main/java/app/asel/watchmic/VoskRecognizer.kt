package app.asel.watchmic

import android.content.Context
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Vosk tabanlı OFFLINE Türkçe konuşma tanıma
 * İnternet bağlantısı gerektirmez!
 * 
 * NOT: Bu basitleştirilmiş versiyon. AudioRecord entegrasyonu TalkService'de yapılacak.
 */
object VoskRecognizer {
    
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var context: Context? = null
    
    private val initialized = AtomicBoolean(false)
    private val recognizing = AtomicBoolean(false)
    
    // Callback'ler
    var onResult: ((String) -> Unit)? = null
    var onPartialResult: ((String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    var onReady: (() -> Unit)? = null
    
    private const val SAMPLE_RATE = 16000
    
    /**
     * Vosk modelini yükle (assets'tan veya harici depodan)
     */
    fun init(ctx: Context, modelPath: String? = null) {
        if (initialized.get()) {
            Bridge.log("VoskRecognizer: Zaten başlatılmış")
            onReady?.invoke()
            return
        }
        
        context = ctx.applicationContext
        Bridge.log("VoskRecognizer: Model yükleniyor...")
        
        // Model yolunu belirle
        val modelDir = if (modelPath != null) {
            File(modelPath)
        } else {
            // Önce assets'tan dene
            val assetsModel = File(ctx.filesDir, "vosk-model-small-tr-0.3")
            if (!assetsModel.exists()) {
                // Assets'tan kopyala
                try {
                    copyAssetsModel(ctx, assetsModel)
                } catch (e: Exception) {
                    Bridge.log("VoskRecognizer: Assets'tan kopyalama hatası: ${e.message}")
                }
            }
            assetsModel
        }
        
        // Model dosyasını kontrol et
        if (!modelDir.exists()) {
            val error = "Vosk modeli bulunamadı: ${modelDir.absolutePath}"
            Bridge.log("VoskRecognizer: $error")
            onError?.invoke(error)
            return
        }
        
        // Model yükle (arka planda)
        Thread {
            try {
                Bridge.log("VoskRecognizer: Model dizini: ${modelDir.absolutePath}")
                model = Model(modelDir.absolutePath)
                
                // Recognizer oluştur
                recognizer = Recognizer(model, SAMPLE_RATE.toFloat())
                
                initialized.set(true)
                Bridge.log("VoskRecognizer: OK Model başarıyla yüklendi!")
                onReady?.invoke()
            } catch (e: IOException) {
                val error = "Vosk model yükleme hatası: ${e.message}"
                Bridge.log("VoskRecognizer: $error")
                onError?.invoke(error)
            } catch (e: Exception) {
                val error = "Vosk hatası: ${e.message}"
                Bridge.log("VoskRecognizer: $error")
                onError?.invoke(error)
            }
        }.start()
    }
    
    private fun copyAssetsModel(ctx: Context, targetDir: File) {
        // Assets'tan model dosyalarını kopyala
        val assetManager = ctx.assets
        val modelFiles = assetManager.list("vosk-model-small-tr-0.3") ?: return
        
        targetDir.mkdirs()
        
        for (filename in modelFiles) {
            val outFile = File(targetDir, filename)
            assetManager.open("vosk-model-small-tr-0.3/$filename").use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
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
        }
        
        Bridge.log("VoskRecognizer: Assets'tan model kopyalandı")
    }
    
    /**
     * Manuel ses verisi işle (AudioRecord'tan raw PCM için)
     */
    fun processAudioData(audioData: ShortArray): String? {
        if (!initialized.get() || !recognizing.get()) return null
        if (recognizer == null) return null
        
        try {
            // Short array'i byte array'e çevir
            val byteData = ByteArray(audioData.size * 2)
            for (i in audioData.indices) {
                byteData[i * 2] = (audioData[i].toInt() and 0xFF).toByte()
                byteData[i * 2 + 1] = ((audioData[i].toInt() shr 8) and 0xFF).toByte()
            }
            
            if (recognizer!!.acceptWaveForm(byteData, byteData.size)) {
                // Final result
                val result = recognizer!!.result
                val json = JSONObject(result)
                val text = json.optString("text", "")
                if (text.isNotEmpty()) {
                    Bridge.log("VoskRecognizer: OK Tanindi: $text")
                    onResult?.invoke(text)
                    return text
                }
            } else {
                // Partial result
                val partialResult = recognizer!!.partialResult
                val json = JSONObject(partialResult)
                val partial = json.optString("partial", "")
                if (partial.isNotEmpty()) {
                    onPartialResult?.invoke(partial)
                }
            }
            return null
        } catch (e: Exception) {
            Bridge.log("VoskRecognizer: Audio işleme hatası: ${e.message}")
            return null
        }
    }
    
    /**
     * Tanımayı durdur
     */
    fun stop() {
        try {
            recognizing.set(false)
            Bridge.log("VoskRecognizer: Durduruldu")
        } catch (e: Exception) {
            Bridge.log("VoskRecognizer: Stop hatası: ${e.message}")
        }
    }
    
    /**
     * Modeli bellekten kaldır
     */
    fun shutdown() {
        try {
            stop()
            recognizer?.close()
            recognizer = null
            model?.close()
            model = null
            initialized.set(false)
            Bridge.log("VoskRecognizer: Kapatıldı")
        } catch (e: Exception) {
            Bridge.log("VoskRecognizer: Shutdown hatası: ${e.message}")
        }
    }
    
    fun isInitialized(): Boolean = initialized.get()
    fun isRecognizing(): Boolean = recognizing.get()
    
    fun startRecognition() {
        if (!initialized.get()) {
            Bridge.log("VoskRecognizer: Model henüz yüklenmedi!")
            return
        }
        runCatching { recognizer?.reset() }
        recognizing.set(true)
        Bridge.log("VoskRecognizer: OK Tanima baslatildi (Offline Mode)")
    }
}
