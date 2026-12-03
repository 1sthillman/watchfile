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
        "depo", "siparis", "ozet", "rapor", "hareket", "hareketler", "stok", "fiyat", "kalori",
        "koli", "kasa", "sandik", "kilo", "kilogram", "gram", "adet", "tane", "yarim", "bucuk", "ceyrek",
        "ekle", "cikar", "sil", "kaldir", "sifirla", "geri", "al", "bul", "ara", "oku", "lira",
        "test", "tekrar", "iptal", "dur", "durdur", "tamam", "evet", "hayir", "onayla", "pardon", "degil", "yerine",
        "saat", "modu", "mod", "telefon", "mikrofon", "baglan", "yazici", "yapiskanli", "rulo",
        "zebra", "toplu", "qr", "plu", "sonraki", "onceki", "bekleyen", "gorev", "hatirlat",
        "aydinlat", "aydinlik", "karart", "karanlik", "tema", "acik", "koyu", "gece", "gunduz",
        "hizli", "detayli", "uzun", "kisa", "merhaba", "selam", "nasilsin", "yardim", "ac", "kapat", "sayfa",
        "kamera", "fener", "favori", "yedek", "paylas", "excel", "pdf", "whatsapp", "eksik", "durum", "tavsiye",
        "fiyat", "lira", "kar", "zarar", "kdv", "not", "urun", "duzenle", "degistir", "gozum",
        "bugun", "yarin", "dun", "hepsi", "tamami", "alis", "satis", "fire", "musteri", "alici", "kalan", "toplam",
        "yukle", "sayima", "sevkiyata", "palete", "dok", "bas", "kritik", "ciro", "deger",
        "sayfasi", "ekrani", "sekmesi", "listesi", "gotur", "basla", "oku", "sayilanlar", "kaldi", "kacti",
        "saat", "kac", "gunlerden", "ayin", "tarih", "stokta", "depoda", "paletten", "sayimdan", "sevkiyattan",
        "gunaydin", "iyiyim", "tesekkur", "sagol", "gorusuruz", "bekle", "devam", "ses", "yukselt", "kis",
        "flas", "okut", "bilgi", "saklama", "ozellik", "yardim"
    )

    // Kapsamlı genel günlük Türkçe sözlük (fiil, sıfat, zaman, soru, hal-hatır, sohbet, dükkan, mekan, iletişim)
    private val generalTurkishVocabulary = setOf(
        "sabah", "oglen", "aksam", "gece", "simdi", "sonra", "once", "hemen", "yavas", "cabuk", "erken", "gec",
        "pazartesi", "sali", "carsamba", "persembe", "cuma", "cumartesi", "pazar", "hafta", "ay", "yil", "dakika", "saniye",
        "ocak", "subat", "mart", "nisan", "mayis", "haziran", "temmuz", "agustos", "eylul", "ekim", "kasim", "aralik",
        "nasil", "neden", "nicin", "nerede", "nereye", "nereden", "hangi", "kim", "kimin", "ne", "kadar", "nicelik",
        "evet", "hayir", "tamam", "olur", "olmaz", "belki", "tabii", "kesin", "mutlaka", "asla", "hala", "artik",
        "guzel", "harika", "super", "mukemmel", "sahane", "kotu", "berbat", "yanlis", "dogru", "eksik", "fazla", "yeter",
        "buyuk", "kucuk", "uzun", "kisa", "kalin", "ince", "agir", "hafif", "sicak", "soguk", "serin", "ilik",
        "temiz", "kirli", "bozuk", "saglam", "taze", "bayat", "olgun", "ham", "curuk", "tatli", "eksi", "aci", "tuzlu",
        "kirmizi", "yesil", "sari", "beyaz", "siyah", "mavi", "turuncu", "mor", "pembe", "kahverengi", "gri",
        "geldi", "gitti", "kaldi", "bitti", "basladi", "durdu", "acti", "kapatti", "verdi", "aldi", "satti", "koydu",
        "getir", "gotur", "birak", "tut", "cek", "it", "kaldir", "indir", "doldur", "bosalt", "degistir", "duzelt",
        "soyle", "konus", "dinle", "anla", "anladim", "anlamadim", "bilmiyorum", "biliyorum", "hatirliyorum", "unuttum",
        "soru", "cevap", "yardim", "destek", "bilgi", "cozum", "sorun", "hata", "sikinti", "problem", "onemli", "kritik",
        "lazim", "gerek", "gerekli", "musait", "mesgul", "hazir", "yorgun", "dinlen", "calis", "is", "isler",
        "hal", "halde", "market", "dukkan", "magaza", "tezgah", "reyon", "raf", "dolap", "sogutucu", "depo", "kamyon",
        "araba", "arac", "sofor", "nakliye", "irsaliye", "fatura", "fis", "makbuz", "poset", "torba", "cuval", "terazi",
        "tarti", "kantar", "ekran", "tus", "dugme", "menu", "ayar", "ayarlar", "baglanti", "bluetooth", "internet", "pil",
        "sarj", "batarya", "sesli", "sessiz", "gurultu", "ortam", "isik", "parlak", "karartma", "yazi", "rakam", "sayi",
        "para", "nakit", "kart", "veresiye", "borc", "alacak", "tahsilat", "odeme", "bakiye", "tutar", "toplam", "miktar",
        "indirim", "zam", "iskonto", "vergi", "maliyet", "kar", "zarar", "ciro", "kazanc", "bereket", "hayirli",
        "kolay", "gelsin", "selam", "aleykum", "hosgeldin", "gulegule", "hoscakal", "aksamlar", "geceler", "sabahlar",
        "efendim", "hocam", "usta", "kardesim", "arkadas", "abi", "abla", "mudur", "patron", "eleman", "kisi", "insan",
        "yemek", "kahvalti", "ogle", "cay", "kahve", "su", "ekmek", "salata", "menemen", "corba", "yagmur", "gunes", "ruzgar"
    )

    private val trNumberWords = setOf(
        "bir", "iki", "uc", "dort", "bes", "alti", "yedi", "sekiz", "dokuz", "on",
        "yirmi", "otuz", "kirk", "elli", "altmis", "yetmis", "seksen", "doksan", "yuz",
        "yarim", "bucuk", "ceyrek"
    )

    private val safeCommonWords = setOf(
        "uzum", "gozum", "urun", "sayin", "yaz", "olan", "icin", "gibi", "daha", "nasil",
        "nerede", "neden", "nicin", "ama", "fakat", "veya", "ile", "kadar", "sonra", "once",
        "benim", "senin", "onun", "bunu", "sunu", "onu", "bana", "sana", "hala", "bile",
        "bugun", "yarin", "dun", "simdi", "hemen", "artik", "lutfen", "acab", "acaba", "peki",
        "guzel", "temiz", "taze", "yeni", "eski", "buyuk", "kucuk", "fazla", "eksik", "kalan",
        "sey", "yani", "iste", "hani", "yahu", "hele", "galiba", "bence", "neyse", "aldi"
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
                    runCatching { setMaxAlternatives(10) }
                    runCatching { setWords(true) }
                }
                recognizer = rec

                initialized.set(true)
                Bridge.log("VoskRecognizer: OK Model başarıyla yüklendi (10 alternatifli Türkçe motor)!")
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

        // Alternatifleri alan bilgisiyle + morfolojik/fonetik yakınlıkla yeniden puanla (min-max ölçekli)
        val minConf = candidates.minOfOrNull { it.second } ?: 0.0
        val maxConf = candidates.maxOfOrNull { it.second } ?: 1.0
        val spanConf = (maxConf - minConf).coerceAtLeast(1e-6)
        var bestText = repairTurkishManavText(candidates[0].first)
        var bestScore = Double.NEGATIVE_INFINITY

        for ((idx, pair) in candidates.withIndex()) {
            val repaired = repairTurkishManavText(pair.first)
            val normConf = if (candidates.size == 1) 1.0 else (pair.second - minConf) / spanConf
            val domainScore = scoreDomainRelevance(repaired)
            val totalScore = normConf * 1.10 + domainScore + (if (idx == 0) 0.20 else 0.0)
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
                if (s.length >= 3) {
                    s = when {
                        s.endsWith("g") -> s.dropLast(1) + "k"
                        s.endsWith("d") -> s.dropLast(1) + "t"
                        s.endsWith("b") -> s.dropLast(1) + "p"
                        else -> s
                    }
                }
                break
            }
        }
        return s
    }

    private fun isKnownDomainWord(tok: String): Boolean {
        if (coreVocabulary.contains(tok) || storeVocabulary.contains(tok) || generalTurkishVocabulary.contains(tok)) return true
        val stem = stripTrSuffix(tok)
        if (stem.length >= 3 && (coreVocabulary.contains(stem) || storeVocabulary.contains(stem) || generalTurkishVocabulary.contains(stem))) return true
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
        for (i in tokens.indices) {
            val tok = tokens[i]
            val stem = stripTrSuffix(tok)
            val pk = trPhoneticKey(stem)
            if (coreVocabulary.contains(tok)) {
                score += 1.4
            } else if (storeVocabulary.contains(tok)) {
                score += 1.6
            } else if (generalTurkishVocabulary.contains(tok)) {
                score += 0.95
            } else if (trNumberWords.contains(tok) || tok.all { it.isDigit() }) {
                score += 0.9
                if (i + 1 < tokens.size && tokens[i + 1] in setOf("koli", "kilo", "kg", "kasa", "adet", "tane", "palet", "lira", "tl")) {
                    score += 0.8
                }
            } else if (stem.length >= 3 && (coreVocabulary.contains(stem) || storeVocabulary.contains(stem))) {
                score += 1.3
            } else if (stem.length >= 3 && generalTurkishVocabulary.contains(stem)) {
                score += 0.85
            } else if (coreVocabulary.any { v -> tok.length >= 4 && (v.startsWith(tok.take(4)) || (pk.length >= 4 && trPhoneticKey(v) == pk)) }) {
                score += 0.75
            } else if (storeVocabulary.any { v -> tok.length >= 4 && (v.startsWith(tok.take(4)) || (pk.length >= 4 && trPhoneticKey(v) == pk)) }) {
                score += 0.85
            } else if (tok.length >= 5) {
                val bestAc = (coreVocabulary + storeVocabulary).minOfOrNull { v ->
                    if (kotlin.math.abs(v.length - tok.length) > 2 || !sameAcousticGroup(v.first(), tok.first())) 99f
                    else trAcousticDistance(tok, v)
                } ?: 99f
                if (bestAc <= 1.15f) {
                    score += 0.9
                }
            }
            // Kullanıcının özel öğrettiği kelimeler geçiyorsa ekstra ödül
            if (customCorrections.values.any { v -> foldTr(v).contains(tok) && tok.length >= 3 }) {
                score += 1.6
            }
        }
        return score
    }

    private fun sameAcousticGroup(a: Char, b: Char): Boolean {
        if (a == b) return true
        val g = arrayOf("bp", "dt", "gk", "csz", "fv", "mn", "iye", "ou", "ae")
        return g.any { it.contains(a) && it.contains(b) }
    }

    /**
     * Türkçe ötümlü/ötümsüz ünsüz (b/p, d/t, g/k, c/s/z, f/v, m/n) ve ünlü benzeşmesine göre
     * ağırlıklı akustik Levenshtein mesafesi döner.
     */
    private fun trAcousticDistance(a: String, b: String): Float {
        if (a == b) return 0f
        val n = a.length
        val m = b.length
        if (n == 0) return m.toFloat()
        if (m == 0) return n.toFloat()
        var prev = FloatArray(m + 1) { it * 0.95f }
        var cur = FloatArray(m + 1)
        for (i in 1..n) {
            cur[0] = i * 0.95f
            val ca = a[i - 1]
            for (j in 1..m) {
                val cb = b[j - 1]
                val subCost = when {
                    ca == cb -> 0f
                    sameAcousticGroup(ca, cb) -> 0.25f
                    else -> 1.0f
                }
                val del = prev[j] + 0.95f
                val ins = cur[j - 1] + 0.95f
                val sub = prev[j - 1] + subCost
                cur[j] = minOf(del, ins, sub)
            }
            val tmp = prev; prev = cur; cur = tmp
        }
        return prev[m]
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

        // 2) Bilinen Türkçe küçük-Vosk hece birleştirme / fonetik hata / bölgesel okunuş düzeltmeleri
        val phoneticPairs = listOf(
            Regex("\\b(?:yaz di|yaz dir|yaz dur|yaz dır|hazdır|yazdu|yazdıra)\\b") to "yazdır",
            Regex("\\b(?:say ın|sayım ı|say in|zayım|sayem|sayum)\\b") to "sayım",
            Regex("\\b(?:sev giyat|sevki yat|sevgiliyat|sevk iyat|sevgiyat|şevket|sefkiyat)\\b") to "sevkiyat",
            Regex("\\b(?:eti ket|eti keti|etiket i|etiged|etiket)\\b") to "etiketi",
            Regex("\\b(?:bar kod|bar kot|barkot|parkod|parkot)\\b") to "barkod",
            Regex("\\b(?:sipar is|sipariş i|si paris|sibaris|siparish)\\b") to "sipariş",
            Regex("\\b(?:pa let|palet i|paled|balet|baled)\\b") to "paleti",
            Regex("\\b(?:de po|depo yu|depoy u|tepo)\\b") to "depoyu",
            Regex("\\b(?:yazı cı|yazı cıyı|yaz ici|yaziciya)\\b") to "yazıcıyı",
            Regex("\\b(?:yapış kanlı|yapışkan lı)\\b") to "yapışkanlı",
            Regex("\\b(?:aydın lat|aydınlatı cı|aydınlatıcı|aydın latıcı|aydın lan|aydın lar)\\b") to "aydınlat",
            Regex("\\b(?:aydın lık|aydin lik|aydinlik)\\b") to "aydınlık",
            Regex("\\b(?:karan lık|ka ranlık|kara rt)\\b") to "karanlık",
            Regex("\\b(?:gün düz|gun duz)\\b") to "gündüz",
            Regex("\\b(?:hız lı|hisli|hızlı ya|hıslı)\\b") to "hızlı",
            Regex("\\b(?:detay lı|de taylı|teytaylı)\\b") to "detaylı",
            Regex("\\b(?:teşek kür|te şekkür|teşekür|sağ ol|sa ol|sağolasın)\\b") to "teşekkür",
            Regex("\\b(?:merha ba|mer aba|maraba)\\b") to "merhaba",
            Regex("\\b(?:selamın aleyküm|selamünaleyküm|selamun aleyküm)\\b") to "selamün aleyküm",
            Regex("\\b(?:gün aydın|tün aydın)\\b") to "günaydın",
            Regex("\\b(?:a sel|ah sel|ay sel|hasel|aselcim)\\b") to "asel",
            Regex("\\b(?:do mates|doma tes|domades|tomades|to mates)\\b") to "domates",
            Regex("\\b(?:pa tates|pata tes|patades|batates)\\b") to "patates",
            Regex("\\b(?:sa latalık|salataluk|hıyar)\\b") to "salatalık",
            Regex("\\b(?:manda lina|mandaline|mantalina)\\b") to "mandalina",
            Regex("\\b(?:porta kal|portagal|bortakal)\\b") to "portakal",
            Regex("\\b(?:pat lıcan|patlican|badılcan)\\b") to "patlıcan",
            Regex("\\b(?:so ğan|sovan|suğan|sugan)\\b") to "soğan",
            Regex("\\b(?:sarı msak|sarmısak)\\b") to "sarımsak",
            Regex("\\b(?:maydonoz|mayda noz)\\b") to "maydanoz",
            Regex("\\b(?:karnıbahar|karnı bahar)\\b") to "karnabahar",
            Regex("\\b(?:kaysı|kay sı)\\b") to "kayısı",
            Regex("\\b(?:avakado|avo kado)\\b") to "avokado",
            Regex("\\b(?:garpuz|karpus)\\b") to "karpuz",
            Regex("\\b(?:gavun|ka vun)\\b") to "kavun",
            Regex("\\b(?:gamera|kamara|kemera)\\b") to "kamera",
            Regex("\\b(?:koster\\w*|gösterir|gostersene)\\b") to "göster",
            Regex("\\b(?:kabat|gapad|kapatsana)\\b") to "kapat",
            Regex("\\b(?:başlad|baslad)\\b") to "başlat",
            Regex("\\b(?:esap|hasap)\\b") to "hesap",
            Regex("\\b(?:fiad|fiyad|fiat)\\b") to "fiyat",
            Regex("\\b(?:korev)\\b") to "görev",
            Regex("\\b(?:hatırlad|atırlat\\w*)\\b") to "hatırlat",
            Regex("\\b(?:cigar|zikar)\\b") to "çıkar",
            Regex("\\b(?:biper)\\b") to "biber",
            Regex("\\b(?:şevtali|sevtali|sev tali)\\b") to "şeftali",
            Regex("\\b(?:limun)\\b") to "limon",
            Regex("\\b(?:prasa)\\b") to "pırasa",
            Regex("\\b(?:gabak|gabağı)\\b") to "kabak",
            Regex("\\b(?:durp)\\b") to "turp",
            Regex("\\b(?:rira)\\b") to "lira",
            Regex("\\b(?:damam|taman)\\b") to "tamam",
            Regex("\\b(?:ebet|eved)\\b") to "evet",
            Regex("\\b(?:bardon|barton|fardon)\\b") to "pardon",
            Regex("\\b(?:brokli)\\b") to "brokoli",
            Regex("\\b(?:dometes|tomates)\\b") to "domates"
        )
        for ((rx, rep) in phoneticPairs) {
            text = rx.replace(text, rep)
        }

        // 2b) Bitişik yazılmış Türkçe sayı + sayı veya sayı + birim kelimelerini ayır ("oniki" -> "on iki", "beşkoli" -> "beş koli")
        val onesNc = "(?:bir|iki|üç|uc|dört|dort|beş|bes|altı|alti|yedi|sekiz|dokuz)"
        val tensNc = "(?:on|yirmi|otuz|kırk|kirk|elli|altmış|altmis|yetmiş|yetmis|seksen|doksan)"
        val unitsRx = "(koli|kasa|sandık|sandik|kilo|kilogram|kg|adet|tane|palet|lira|tl)"
        text = text.replace(Regex("\\b($tensNc)($onesNc)\\b"), "$1 $2")
        text = text.replace(Regex("\\b($tensNc)($onesNc)$unitsRx\\b"), "$1 $2 $3")
        text = text.replace(Regex("\\b($onesNc|$tensNc|yüz|yuz|yarım|yarim)$unitsRx\\b"), "$1 $2")

        // 2c) Birim önündeki yanlış duyulmuş Türkçe sayı ve buçuk/yarım varyasyonlarını onar
        val numBeforeUnit = listOf(
            Regex("\\b(?:bi|pi|pir)\\s+$unitsRx\\b") to "bir $1",
            Regex("\\b(?:igi|eki|igiye)\\s+$unitsRx\\b") to "iki $1",
            Regex("\\b(?:uch|oc|üş|üc)\\s+$unitsRx\\b") to "üç $1",
            Regex("\\b(?:tort|dord|dörtü)\\s+$unitsRx\\b") to "dört $1",
            Regex("\\b(?:pes|biş|beşi)\\s+$unitsRx\\b") to "beş $1",
            Regex("\\b(?:aldı|aldi|altu)\\s+$unitsRx\\b") to "altı $1",
            Regex("\\b(?:yeti)\\s+$unitsRx\\b") to "yedi $1",
            Regex("\\b(?:sekis|segiz)\\s+$unitsRx\\b") to "sekiz $1",
            Regex("\\b(?:doguz|dokus|toguz)\\s+$unitsRx\\b") to "dokuz $1",
            Regex("\\b(?:gırk|girk|kırg|kark)\\s+$unitsRx\\b") to "kırk $1",
            Regex("\\b(?:eli)\\s+$unitsRx\\b") to "elli $1",
            Regex("\\b(?:yarın|yarin)\\s+(kilo|koli|kasa|palet)\\b") to "yarım $1",
            Regex("\\b(\\d+|bir|iki|üç|dört|beş|altı|yedi|sekiz|dokuz|on)\\s+(?:böcük|bocük|puçuk|pucuk|buçuğ|bucug)\\b") to "$1 buçuk"
        )
        for ((rx, rep) in numBeforeUnit) {
            text = rx.replace(text, rep)
        }

        // 3) Kısa ürün + yanlış hecelenmiş "yazdır" ("domates yazdı", "biber hazdır") -> "yazdır"
        text = text.replace(
            Regex("^(\\S+(?:\\s+\\S+){0,2})\\s+(?:yazdı|yazdu|yazdur|hazdır)$"),
            "$1 yazdır"
        )

        // 4) Vosk küçük modelinin böldüğü ardışık hece/kelime parçalarını alan sözlüğüyle birleştir
        var parts = normSpace(text).split(" ").toMutableList()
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
            parts = merged
        }

        // 5) Sayıdan hemen sonra gelen yanlış duyulmuş birim kelimelerini bağlamdan onar
        val unitAfterNumMap = mapOf(
            "gol" to "koli", "goli" to "koli", "kolu" to "koli", "kuli" to "koli", "konu" to "koli", "holi" to "koli", "kole" to "koli", "kolli" to "koli",
            "kilu" to "kilo", "gilo" to "kilo", "kelo" to "kilo", "kila" to "kilo", "killo" to "kilo", "kilosu" to "kilo",
            "adad" to "adet", "aded" to "adet", "adit" to "adet", "adat" to "adet",
            "gasa" to "kasa", "kaza" to "kasa", "gaza" to "kasa",
            "balet" to "palet", "paled" to "palet", "palat" to "palet"
        )
        for (i in 1 until parts.size) {
            val prevFold = foldTr(parts[i - 1])
            val prevIsNum = prevFold.all { it.isDigit() } || trNumberWords.contains(prevFold)
            if (prevIsNum) {
                val curFold = foldTr(parts[i])
                unitAfterNumMap[curFold]?.let { fixedUnit -> parts[i] = fixedUnit }
            }
        }

        // 6) Bilinen manav + genel Türkçe + komut sözlüğüne göre tekil bozuk kelimeleri akustik mesafe ile onar
        val domainPool = (coreVocabulary + storeVocabulary + generalTurkishVocabulary).filter { it.length >= 4 }
        for (i in parts.indices) {
            val orig = parts[i]
            val f = foldTr(orig)
            if (f.length < 5 || f.any { it.isDigit() } || safeCommonWords.contains(f) || trNumberWords.contains(f) || isKnownDomainWord(f)) {
                continue
            }
            var bestWord: String? = null
            var bestDist = 99f
            var secondDist = 99f
            for (cand in domainPool) {
                if (kotlin.math.abs(cand.length - f.length) > 2) continue
                if (!sameAcousticGroup(cand.first(), f.first())) continue
                val d = trAcousticDistance(f, cand)
                if (d < bestDist) {
                    secondDist = bestDist
                    bestDist = d
                    bestWord = cand
                } else if (d < secondDist && cand != bestWord) {
                    secondDist = d
                }
            }
            val maxAllowed = if (f.length >= 7) 1.20f else 0.85f
            if (bestWord != null && bestDist <= maxAllowed && (secondDist - bestDist >= 0.40f || secondDist > 2.5f)) {
                parts[i] = bestWord
            } else {
                val st = stripTrSuffix(f)
                if (st.length >= 5 && st != f) {
                    var stemBest: String? = null
                    var stemDist = 99f
                    for (cand in domainPool) {
                        if (kotlin.math.abs(cand.length - st.length) > 1 || !sameAcousticGroup(cand.first(), st.first())) continue
                        val d = trAcousticDistance(st, cand)
                        if (d < stemDist) {
                            stemDist = d
                            stemBest = cand
                        }
                    }
                    if (stemBest != null && stemDist <= 0.40f) {
                        val suffix = f.drop(st.length)
                        parts[i] = stemBest + suffix
                    }
                }
            }
        }

        // 7) Türkçe özel karakterleri geri kazandır (hem ekrandaki yazıda hem özel notlarda düzgün görünsün)
        val trDisplayMap = mapOf(
            "salatalik" to "salatalık", "sogan" to "soğan", "sarimsak" to "sarımsak", "uzum" to "üzüm",
            "patlican" to "patlıcan", "ispanak" to "ıspanak", "havuc" to "havuç", "seftali" to "şeftali",
            "cilek" to "çilek", "kayisi" to "kayısı", "yesillik" to "yeşillik", "pirasa" to "pırasa",
            "sayim" to "sayım", "sayimi" to "sayımı", "yazdir" to "yazdır", "acik" to "açık",
            "aydinlik" to "aydınlık", "aydinlat" to "aydınlat", "karanlik" to "karanlık",
            "hizli" to "hızlı", "detayli" to "detaylı", "tesekkur" to "teşekkür",
            "gorusuruz" to "görüşürüz", "gunaydin" to "günaydın", "siparis" to "sipariş",
            "gorev" to "görev", "hatirlat" to "hatırlat", "ozet" to "özet", "urun" to "ürün",
            "cikar" to "çıkar", "sifirla" to "sıfırla", "kaldir" to "kaldır", "hazirla" to "hazırla",
            "baglan" to "bağlan", "yapiskanli" to "yapışkanlı", "baslat" to "başlat",
            "goster" to "göster", "yukselt" to "yükselt", "degil" to "değil", "flas" to "flaş"
        )
        for (i in parts.indices) {
            val f = foldTr(parts[i])
            if (parts[i] == f) {
                trDisplayMap[f]?.let { nice -> parts[i] = nice }
            }
        }

        return normSpace(parts.joinToString(" "))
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
