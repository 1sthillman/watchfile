package app.asel.watchmic

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Vosk tabanlı OFFLINE Türkçe konuşma tanıma + Manav Alanı Akıllı Yeniden Puanlama & Öğrenme Sözlüğü.
 * - setMaxAlternatives(5) ile tek hipoteze takılmaz, Manav ürün ve komutlarına göre en mantıklı alternatifi seçer.
 * - Kullanıcının öğrettiği düzeltme çiftlerini kalıcı olarak saklar ve uygular.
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
    private const val PREFS_NAME = "wm"
    private const val KEY_CORRECTIONS = "vosk_custom_corrections"
    private const val KEY_LEXICON = "vosk_domain_lexicon"

    // Manav çekirdek Türkçe alan sözlüğü (normalize/folded halde tutulur)
    private val coreVocabulary = setOf(
        "asel", "yazdir", "yaz", "etiket", "barkod", "fis", "sayim", "sevkiyat", "palet",
        "depo", "siparis", "ozet", "rapor", "hareket", "hareketler", "stok",
        "koli", "kasa", "kilo", "kilogram", "gram", "adet", "tane", "yarim", "bucuk", "ceyrek",
        "ekle", "cikar", "sil", "kaldir", "sifirla", "geri", "al", "bul", "ara", "oku",
        "test", "tekrar", "iptal", "dur", "durdur", "tamam", "evet", "hayir", "onayla",
        "saat", "modu", "mod", "telefon", "mikrofon", "baglan", "yazici", "yapiskanli", "rulo",
        "zebra", "toplu", "qr", "plu", "sonraki", "onceki", "bekleyen", "gorev", "hatirlat",
        "aydinlat", "aydinlik", "karart", "karanlik", "tema", "acik", "koyu", "gece", "gunduz",
        "hizli", "detayli", "uzun", "kisa", "merhaba", "selam", "nasilsin", "yardim",
        "kamera", "fener", "favori", "yedek", "paylas", "excel", "pdf", "whatsapp",
        "fiyat", "lira", "kar", "zarar", "kdv", "not", "urun", "duzenle", "degistir", "gozum"
    )

    private val storeVocabulary = CopyOnWriteArraySet<String>()
    private val customCorrections = ConcurrentHashMap<String, String>()
    @Volatile var lastRawAlternatives: List<String> = emptyList()
        private set
    @Volatile var lastSelectedText: String = ""
        private set

    fun init(ctx: Context, modelPath: String? = null) {
        val appCtx = ctx.applicationContext
        context = appCtx
        loadPersistedLearning(appCtx)

        if (initialized.get()) {
            Bridge.log("VoskRecognizer: Zaten başlatılmış")
            onReady?.invoke()
            return
        }

        Bridge.log("VoskRecognizer: Model yükleniyor...")

        val modelDir = if (modelPath != null) {
            File(modelPath)
        } else {
            val assetsModel = File(appCtx.filesDir, "vosk-model-small-tr-0.3")
            if (!assetsModel.exists()) {
                try {
                    copyAssetsModel(appCtx, assetsModel)
                } catch (e: Exception) {
                    Bridge.log("VoskRecognizer: Assets'tan kopyalama hatası: ${e.message}")
                }
            }
            assetsModel
        }

        if (!modelDir.exists()) {
            val error = "Vosk modeli bulunamadı: ${modelDir.absolutePath}"
            Bridge.log("VoskRecognizer: $error")
            onError?.invoke(error)
            return
        }

        Thread {
            try {
                Bridge.log("VoskRecognizer: Model dizini: ${modelDir.absolutePath}")
                val loadedModel = Model(modelDir.absolutePath)
                model = loadedModel

                val rec = Recognizer(loadedModel, SAMPLE_RATE.toFloat()).apply {
                    runCatching { setMaxAlternatives(5) }
                    runCatching { setWords(true) }
                }
                recognizer = rec

                initialized.set(true)
                Bridge.log("VoskRecognizer: OK Model başarıyla yüklendi (5 alternatifli Türkçe motor)!")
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

    fun processAudioData(audioData: ShortArray, peakRms: Int = 1000, voicedMs: Long = 500L): String? {
        if (!initialized.get() || !recognizing.get()) return null
        val rec = recognizer ?: return null

        try {
            val byteData = ByteArray(audioData.size * 2)
            for (i in audioData.indices) {
                byteData[i * 2] = (audioData[i].toInt() and 0xFF).toByte()
                byteData[i * 2 + 1] = ((audioData[i].toInt() shr 8) and 0xFF).toByte()
            }

            if (rec.acceptWaveForm(byteData, byteData.size)) {
                val rawResult = rec.result
                return handleRawFinalResult(rawResult, peakRms, voicedMs)
            } else {
                val partialJson = JSONObject(rec.partialResult)
                val partial = partialJson.optString("partial", "").trim()
                if (partial.isNotEmpty() && !isNoiseGhost(partial, peakRms, voicedMs)) {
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
     * VAD sessizlik eşiği aşıldığında biriken cümleyi zorla sonlandırıp döndürür.
     */
    fun finalizeUtterance(peakRms: Int, voicedMs: Long): String? {
        if (!initialized.get() || !recognizing.get()) return null
        val rec = recognizer ?: return null
        return try {
            val rawResult = rec.finalResult
            val out = handleRawFinalResult(rawResult, peakRms, voicedMs)
            runCatching { rec.reset() }
            out
        } catch (e: Exception) {
            Bridge.log("VoskRecognizer: finalizeUtterance hatası: ${e.message}")
            null
        }
    }

    /**
     * Geçersiz kısa tıklama / ortam gürültüsünü hiç sonuç üretmeden sıfırlar.
     */
    fun discardUtterance() {
        if (!initialized.get()) return
        runCatching { recognizer?.reset() }
    }

    private fun handleRawFinalResult(rawResult: String, peakRms: Int, voicedMs: Long): String? {
        val best = selectBestAlternativeAndRepair(rawResult)
        if (best.isEmpty()) return null
        if (isNoiseGhost(best, peakRms, voicedMs)) {
            Bridge.log("VoskRecognizer: Hayalet gürültü elendi: '$best' (peak=$peakRms, voiced=${voicedMs}ms)")
            return null
        }
        lastSelectedText = best
        Bridge.log("VoskRecognizer: OK Tanindi: $best (peak=$peakRms, voiced=${voicedMs}ms)")
        onResult?.invoke(best)
        return best
    }

    private fun isNoiseGhost(text: String, peakRms: Int, voicedMs: Long): Boolean {
        val norm = foldTr(text)
        if (norm.isBlank() || norm.length <= 1) return true
        // Vosk küçük modelinin sessizlikte ürettiği klasik dolgu / hayalet kalıplar
        val alwaysNoise = setOf("ee", "eh", "ah", "oh", "uu", "aa", "ii", "hi", "hm", "hmm", "o ne", "ne o", "bu o", "o bu")
        if (alwaysNoise.contains(norm)) return true

        // Çok zayıf enerjide veya anlık çıtırtıda ortaya çıkan 1-2 kelimelik hayaletler ("evet", "ne", "bir", "ve")
        val lowEnergyGhosts = setOf("evet", "ne", "bir", "ve", "bu", "su", "ki", "ya", "da", "de", "mi", "mu", "he", "ha", "ee")
        val words = norm.split(" ")
        if (words.all { lowEnergyGhosts.contains(it) }) {
            if (voicedMs < 240L || peakRms < 520) return true
        }
        // Genel kısa tek kelimelik çok zayıf sinyal koruması
        if (words.size == 1 && norm.length <= 3 && (voicedMs < 190L || peakRms < 450)) {
            return true
        }
        return false
    }

    /**
     * TTS konuşması bittikten sonra recognizer tamponunu temizleyip temiz yeni cümle dinler.
     */
    fun resetAfterTts() {
        if (!initialized.get()) return
        runCatching { recognizer?.reset() }
    }

    fun stop() {
        try {
            recognizing.set(false)
            Bridge.log("VoskRecognizer: Durduruldu")
        } catch (e: Exception) {
            Bridge.log("VoskRecognizer: Stop hatası: ${e.message}")
        }
    }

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

    // ==================== ÖĞRENME SÖZLÜĞÜ & ALAN UYARLAMASI ====================

    fun updateLexicon(ctx: Context, wordsJson: String) {
        try {
            val arr = JSONArray(wordsJson)
            val cleaned = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val w = foldTr(arr.optString(i, ""))
                for (tok in w.split(" ")) {
                    if (tok.length >= 3) cleaned.add(tok)
                }
            }
            if (cleaned.isNotEmpty()) {
                storeVocabulary.clear()
                storeVocabulary.addAll(cleaned)
                ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_LEXICON, JSONArray(cleaned.toList()).toString())
                    .apply()
                Bridge.log("VoskRecognizer: Manav sözlüğü güncellendi (${cleaned.size} kelime)")
            }
        } catch (e: Exception) {
            Bridge.log("VoskRecognizer: Sözlük güncelleme hatası: ${e.message}")
        }
    }

    fun saveCorrection(ctx: Context, wrongPhrase: String, rightPhrase: String): String {
        val w = normSpace(wrongPhrase.lowercase(Locale("tr", "TR")))
        val r = normSpace(rightPhrase.lowercase(Locale("tr", "TR")))
        if (w.isNotEmpty() && r.isNotEmpty()) {
            customCorrections[w] = r
            // Hedef cümledeki kelimeleri de alan sözlüğüne ekle
            for (tok in foldTr(r).split(" ")) {
                if (tok.length >= 3) storeVocabulary.add(tok)
            }
            persistCorrections(ctx.applicationContext)
        }
        return getLearningStateJson(ctx)
    }

    fun removeCorrection(ctx: Context, wrongPhrase: String): String {
        val w = normSpace(wrongPhrase.lowercase(Locale("tr", "TR")))
        customCorrections.remove(w)
        persistCorrections(ctx.applicationContext)
        return getLearningStateJson(ctx)
    }

    fun getLearningStateJson(ctx: Context? = null): String {
        if (customCorrections.isEmpty() && ctx != null) {
            loadPersistedLearning(ctx.applicationContext)
        }
        val corrObj = JSONObject()
        customCorrections.forEach { (k, v) -> corrObj.put(k, v) }
        val altsArr = JSONArray()
        lastRawAlternatives.forEach { altsArr.put(it) }
        return JSONObject().apply {
            put("corrections", corrObj)
            put("lexiconSize", coreVocabulary.size + storeVocabulary.size)
            put("lastText", lastSelectedText)
            put("lastAlternatives", altsArr)
        }.toString()
    }

    private fun loadPersistedLearning(ctx: Context) {
        val sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawCorr = sp.getString(KEY_CORRECTIONS, null)
        if (!rawCorr.isNullOrBlank()) {
            runCatching {
                val obj = JSONObject(rawCorr)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = obj.optString(k, "")
                    if (k.isNotBlank() && v.isNotBlank()) customCorrections[k] = v
                }
            }
        }
        val rawLex = sp.getString(KEY_LEXICON, null)
        if (!rawLex.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(rawLex)
                for (i in 0 until arr.length()) {
                    val tok = arr.optString(i, "")
                    if (tok.length >= 3) storeVocabulary.add(tok)
                }
            }
        }
    }

    private fun persistCorrections(ctx: Context) {
        val obj = JSONObject()
        customCorrections.forEach { (k, v) -> obj.put(k, v) }
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CORRECTIONS, obj.toString())
            .apply()
    }

    // ==================== ALTERNATİF PUANLAMA & TÜRKÇE ONARIM ====================

    private fun selectBestAlternativeAndRepair(rawJson: String): String {
        val json = JSONObject(rawJson)
        val alts = json.optJSONArray("alternatives")
        val candidates = mutableListOf<Pair<String, Double>>()

        if (alts != null && alts.length() > 0) {
            for (i in 0 until alts.length()) {
                val item = alts.optJSONObject(i) ?: continue
                val txt = normSpace(item.optString("text", ""))
                val conf = item.optDouble("confidence", if (i == 0) 1.0 else 0.5)
                if (txt.isNotEmpty()) {
                    candidates.add(txt to conf)
                }
            }
        } else {
            val single = normSpace(json.optString("text", ""))
            if (single.isNotEmpty()) candidates.add(single to 1.0)
        }

        if (candidates.isEmpty()) {
            lastRawAlternatives = emptyList()
            return ""
        }

        lastRawAlternatives = candidates.map { it.first }.distinct()

        // Alternatifleri alan bilgisiyle + morfolojik/fonetik yakınlıkla yeniden puanla
        val maxConf = candidates.maxOfOrNull { it.second }?.coerceAtLeast(1.0) ?: 1.0
        var bestText = candidates[0].first
        var bestScore = Double.NEGATIVE_INFINITY

        for ((idx, pair) in candidates.withIndex()) {
            val repaired = repairTurkishManavText(pair.first)
            val normConf = pair.second / maxConf
            val domainScore = scoreDomainRelevance(repaired)
            // İlk aday ufak bir taban önceliğe sahiptir, ancak alan terimi veya Türkçe kök netse diğer alternatif kazanır
            val totalScore = normConf * 1.15 + domainScore + (if (idx == 0) 0.22 else 0.0)
            if (totalScore > bestScore) {
                bestScore = totalScore
                bestText = repaired
            }
        }

        if (lastRawAlternatives.size > 1 && bestText != repairTurkishManavText(candidates[0].first)) {
            Bridge.log("VoskRecognizer: Alternatif seçildi '${candidates[0].first}' -> '$bestText'")
        }
        return bestText
    }

    private fun trPhoneticKey(tok: String): String {
        return tok
            .replace('p', 'b')
            .replace('t', 'd')
            .replace('g', 'k')
            .replace('c', 's')
            .replace('z', 's')
            .replace('v', 'f')
            .replace(Regex("(.)\\1+"), "$1")
    }

    private fun stripTrSuffix(tok: String): String {
        var s = tok
        val suffixes = listOf(
            "iversin", "iver", "sana", "sene", "yorlar", "iyor", "uyor",
            "larim", "lerim", "lari", "leri", "iniz", "iniz", "imiz",
            "ndan", "nden", "tan", "ten", "dan", "den",
            "ini", "inu", "unu", "lar", "ler", "dir", "tir",
            "im", "in", "un", "yi", "yu", "ya", "ye", "da", "de",
            "i", "u", "a", "e"
        )
        for (suf in suffixes) {
            if (s.length >= suf.length + 3 && s.endsWith(suf)) {
                s = s.dropLast(suf.length)
                break
            }
        }
        return s
    }

    private fun isKnownDomainWord(tok: String): Boolean {
        if (coreVocabulary.contains(tok) || storeVocabulary.contains(tok)) return true
        val stem = stripTrSuffix(tok)
        if (stem.length >= 3 && (coreVocabulary.contains(stem) || storeVocabulary.contains(stem))) return true
        val pk = trPhoneticKey(stem)
        if (pk.length >= 4 && (
                coreVocabulary.any { trPhoneticKey(it) == pk } ||
                storeVocabulary.any { trPhoneticKey(it) == pk }
            )
        ) return true
        return false
    }

    private fun scoreDomainRelevance(text: String): Double {
        val folded = foldTr(text)
        val tokens = folded.split(" ").filter { it.isNotBlank() }
        var score = 0.0
        for (tok in tokens) {
            val stem = stripTrSuffix(tok)
            val pk = trPhoneticKey(stem)
            if (coreVocabulary.contains(tok)) {
                score += 1.4
            } else if (storeVocabulary.contains(tok)) {
                score += 1.6
            } else if (stem.length >= 3 && (coreVocabulary.contains(stem) || storeVocabulary.contains(stem))) {
                score += 1.3
            } else if (coreVocabulary.any { v -> tok.length >= 4 && (v.startsWith(tok.take(4)) || (pk.length >= 4 && trPhoneticKey(v) == pk)) }) {
                score += 0.75
            } else if (storeVocabulary.any { v -> tok.length >= 4 && (v.startsWith(tok.take(4)) || (pk.length >= 4 && trPhoneticKey(v) == pk)) }) {
                score += 0.85
            }
            // Kullanıcının özel öğrettiği kelimeler geçiyorsa ekstra ödül
            if (customCorrections.values.any { v -> foldTr(v).contains(tok) && tok.length >= 3 }) {
                score += 1.6
            }
        }
        return score
    }

    /**
     * Sık görülen vosk-model-small-tr-0.3 telaffuz/hece bölme hatalarını ve
     * kullanıcının öğrettiği düzeltmeleri uygular.
     */
    private fun repairTurkishManavText(raw: String): String {
        var text = normSpace(raw.lowercase(Locale("tr", "TR")))
        if (text.isEmpty()) return ""

        // 1) Kullanıcının öğrettiği tam/kısmi cümle düzeltmelerini uygula (uzun olandan kısaya)
        val sortedUser = customCorrections.entries.sortedByDescending { it.key.length }
        for ((wrong, right) in sortedUser) {
            if (text == wrong) {
                return right
            }
            val regex = Regex("(?<![\\p{L}\\p{N}])${Regex.escape(wrong)}(?![\\p{L}\\p{N}])")
            text = regex.replace(text, Regex.escapeReplacement(right))
        }

        // 2) Bilinen Türkçe küçük-Vosk hece birleştirme / fonetik hata düzeltmeleri
        val phoneticPairs = listOf(
            Regex("\\b(?:yaz di|yaz dir|yaz dur|yaz dır|hazdır|yazdu|yazdıra)\\b") to "yazdır",
            Regex("\\b(?:say ın|sayım ı|say in)\\b") to "sayımı",
            Regex("\\b(?:sev giyat|sevki yat|sevgiliyat|sevk iyat)\\b") to "sevkiyat",
            Regex("\\b(?:eti ket|eti keti|etiket i)\\b") to "etiketi",
            Regex("\\b(?:bar kod|bar kot|barkot)\\b") to "barkod",
            Regex("\\b(?:sipar is|sipariş i|si paris)\\b") to "sipariş",
            Regex("\\b(?:pa let|palet i)\\b") to "paleti",
            Regex("\\b(?:de po|depo yu|depoy u)\\b") to "depoyu",
            Regex("\\b(?:yazı cı|yazı cıyı|yaz ici)\\b") to "yazıcıyı",
            Regex("\\b(?:yapış kanlı|yapışkan lı)\\b") to "yapışkanlı",
            Regex("\\b(?:aydın lat|aydınlatı cı|aydınlatıcı|aydın latıcı|aydın lan|aydın lar)\\b") to "aydınlat",
            Regex("\\b(?:aydın lık|aydin lik)\\b") to "aydınlık",
            Regex("\\b(?:karan lık|ka ranlık|kara rt)\\b") to "karanlık",
            Regex("\\b(?:gün düz|gun duz)\\b") to "gündüz",
            Regex("\\b(?:hız lı|hisli|hızlı ya)\\b") to "hızlı",
            Regex("\\b(?:detay lı|de taylı)\\b") to "detaylı",
            Regex("\\b(?:teşek kür|te şekkür|sağ ol|sa ol)\\b") to "teşekkür",
            Regex("\\b(?:merha ba|mer aba)\\b") to "merhaba",
            Regex("\\b(?:a sel|ah sel|ay sel|hasel)\\b") to "asel"
        )
        for ((rx, rep) in phoneticPairs) {
            text = rx.replace(text, rep)
        }

        // 3) Kısa ürün + yanlış hecelenmiş "yazdır" ("domates yazdı", "biber hazdır") -> "yazdır"
        text = text.replace(
            Regex("^(\\S+(?:\\s+\\S+){0,2})\\s+(?:yazdı|yazdu|yazdur|hazdır)$"),
            "$1 yazdır"
        )

        // 4) Vosk küçük modelinin böldüğü ardışık hece/kelime parçalarını alan sözlüğüyle birleştir
        val parts = normSpace(text).split(" ")
        if (parts.size >= 2) {
            val merged = mutableListOf<String>()
            var idx = 0
            while (idx < parts.size) {
                if (idx + 1 < parts.size && parts[idx].length >= 2 && parts[idx + 1].length >= 2) {
                    val joined = parts[idx] + parts[idx + 1]
                    val foldedJoined = foldTr(joined)
                    if (!isKnownDomainWord(foldTr(parts[idx])) &&
                        !isKnownDomainWord(foldTr(parts[idx + 1])) &&
                        isKnownDomainWord(foldedJoined)
                    ) {
                        merged.add(joined)
                        idx += 2
                        continue
                    }
                }
                merged.add(parts[idx])
                idx++
            }
            text = merged.joinToString(" ")
        }

        return normSpace(text)
    }

    private fun foldTr(s: String): String {
        return s.lowercase(Locale("tr", "TR"))
            .replace('ç', 'c')
            .replace('ğ', 'g')
            .replace('ı', 'i')
            .replace('ö', 'o')
            .replace('ş', 's')
            .replace('ü', 'u')
            .replace(Regex("[^a-z0-9 ]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun normSpace(s: String): String = s.replace(Regex("\\s+"), " ").trim()
}
