package app.asel.watchmic

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.telecom.CallAudioState
import android.telecom.Connection
import android.telecom.DisconnectCause
import android.telecom.TelecomManager
import kotlin.math.abs
import kotlin.math.sqrt

/** Servis, bağlantı ve yönlendirme servisi arasındaki köprü. */
object Talk {
    @Volatile var service: TalkService? = null
    @Volatile var conn: TalkConnection? = null
    @Volatile var onSessionStopped: ((reason: String, byUser: Boolean) -> Unit)? = null

    fun onConnection(c: TalkConnection) {
        conn = c
    }

    fun onActive(c: TalkConnection) {
        val s = service
        if (s != null) s.beginSession(c) else Bridge.log("Servis yok, oturum başlatılamadı")
    }

    fun onRingFailed() {
        service?.ringFailed()
    }

    fun onEnded(c: TalkConnection) {
        if (conn === c) conn = null
        service?.sessionEnded()
    }

    fun stop() {
        val s = service
        if (s != null) s.requestStop() else conn?.finish(DisconnectCause.LOCAL)
    }

    fun notifyStopped(reason: String, byUser: Boolean) {
        onSessionStopped?.invoke(reason, byUser)
    }
}

/**
 * Oturum akışı:
 *  - Saat modu (`useWatch = true`): self-managed çağrı ile saat aranır, kullanıcı saatte açınca
 *    Bluetooth SCO mikrofonundan Vosk ile sürekli dinleme yapılır.
 *  - Telefon modu (`useWatch = false`): çağrı açılmadan doğrudan telefonun kendi mikrofonundan
 *    Vosk ile sürekli dinleme yapılır.
 */
class TalkService : Service() {

    companion object {
        private const val CH = "watchmic"
        private const val NOTIF_ID = 17
        private const val EXTRA_FROM_WATCH = "fromWatch"
        private const val EXTRA_USE_WATCH = "useWatch"
        private const val RATE = 16000

        fun start(ctx: Context, fromWatch: Boolean, useWatch: Boolean = true) {
            val i = Intent(ctx, TalkService::class.java)
                .putExtra(EXTRA_FROM_WATCH, fromWatch)
                .putExtra(EXTRA_USE_WATCH, useWatch)
            try {
                ctx.startForegroundService(i)
            } catch (t: Throwable) {
                Bridge.log("Servis başlatılamadı: ${t.javaClass.simpleName}: ${t.message}")
                Talk.notifyStopped("Servis başlatılamadı: ${t.message}", false)
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var busy = false
    @Volatile private var ended = false
    @Volatile private var cancelled = false
    @Volatile private var sessionRunning = false
    @Volatile private var forcedAudio = false
    @Volatile private var useWatch = true
    @Volatile private var userRequestedStop = false
    @Volatile private var sessionThread: Thread? = null
    private var attempts = 0
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Bridge.init(applicationContext)
        Talk.service = this
        val fromWatch = intent?.getBooleanExtra(EXTRA_FROM_WATCH, false) == true
        val requestedUseWatch = intent?.getBooleanExtra(EXTRA_USE_WATCH, true) != false
        startFg(requestedUseWatch)

        if (busy) {
            if (!cancelled && useWatch == requestedUseWatch) {
                Bridge.log("Zaten aktif bir oturum var (useWatch=$useWatch)")
                return START_NOT_STICKY
            }
            Bridge.log("Mevcut oturum kapatılıp yeni moda geçiliyor (useWatch=$requestedUseWatch)")
            endAll("mod değiştirildi", stopService = false, notify = false)
            runCatching { sessionThread?.join(500) }
        }

        busy = true
        ended = false
        cancelled = false
        userRequestedStop = false
        sessionRunning = false
        useWatch = requestedUseWatch
        attempts = 0
        main.removeCallbacksAndMessages(null)

        if (useWatch) {
            Bridge.log(if (fromWatch) "Oturum: saatten tetiklendi (Saat modu)" else "Oturum: elle başlatıldı (Saat modu)")
            // İptal edilen çağrıyı Telecom'un bırakması için çok kısa bekleme
            main.postDelayed({ ring() }, if (fromWatch) 100L else 0L)
        } else {
            Bridge.log("Oturum: Telefon mikrofonu modu başlatılıyor (saat aranmayacak)")
            beginPhoneSession()
        }

        // Timeout 10 dakika (sesli asistan için uzun oturum)
        main.postDelayed({ if (busy && !ended) endAll("zaman aşımı (10 dk)") }, 600_000L)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cancelled = true
        sessionThread?.interrupt()
        if (Talk.service === this) Talk.service = null
        super.onDestroy()
    }

    private fun startFg(forWatch: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Saat asistanı", NotificationManager.IMPORTANCE_LOW))
        val contentText = if (forWatch) "Saat mikrofonu hazırlanıyor" else "Telefon mikrofonu dinleniyor"
        val n = Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Asel sesli asistan")
            .setContentText(contentText)
            .setOngoing(true)
            .build()
        if (foreground) {
            runCatching { nm.notify(NOTIF_ID, n) }
            return
        }
        try {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            foreground = true
        } catch (t: Throwable) {
            Bridge.log("startForeground(mikrofon) reddedildi: ${t.javaClass.simpleName}: ${t.message}")
            try {
                startForeground(NOTIF_ID, n)
                foreground = true
            } catch (t2: Throwable) {
                Bridge.log("startForeground tamamen başarısız: ${t2.message}")
            }
        }
    }

    // ---------- saati arama ----------

    private fun ring() {
        if (ended) return
        attempts++
        try {
            Phone.register(applicationContext)
            val tm = getSystemService(TelecomManager::class.java)
            val extras = Bundle().apply { putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS, Phone.address) }
            Bridge.log("Ring-back: addNewIncomingCall (deneme $attempts)")
            tm.addNewIncomingCall(Phone.handle(applicationContext), extras)
        } catch (t: Throwable) {
            Bridge.log("addNewIncomingCall hatası: ${t.javaClass.simpleName}: ${t.message}")
            retryOrGiveUp()
        }
    }

    fun ringFailed() {
        main.post { retryOrGiveUp() }
    }

    private fun retryOrGiveUp() {
        if (ended) return
        if (attempts < 5) {
            main.postDelayed({ ring() }, 1000L)
        } else {
            Bridge.log("Ring-back 5 denemede de kurulamadı")
            endAll("ring-back başarısız")
        }
    }

    // ---------- oturum ----------

    fun beginSession(c: TalkConnection) {
        if (sessionRunning || ended || !useWatch) return
        sessionRunning = true
        sessionThread = Thread({ runSession(c) }, "watchmic-session").also { it.start() }
    }

    private fun beginPhoneSession() {
        if (sessionRunning || ended) return
        sessionRunning = true
        sessionThread = Thread({ runPhoneSession() }, "watchmic-phone-session").also { it.start() }
    }

    private fun scoInput(am: AudioManager): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    private fun phoneMicInput(am: AudioManager): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    private fun describe(d: AudioDeviceInfo?): String =
        if (d == null) "yok" else "${d.productName} (type ${d.type})"

    private fun createAudioRecord(sources: List<Int>): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        for (source in sources) {
            var r: AudioRecord? = null
            try {
                Bridge.log("AudioSource deneniyor: $source")
                r = AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(minBuf, RATE) * 2)
                    .build()

                if (r.state == AudioRecord.STATE_INITIALIZED) {
                    Bridge.log("AudioRecord başarıyla oluşturuldu, source: $source")
                    return r
                }
                r.release()
            } catch (t: Throwable) {
                Bridge.log("AudioSource $source başarısız: ${t.message}")
                runCatching { r?.release() }
            }
        }
        return null
    }

    private fun runVoskReadLoop(r: AudioRecord, isWatch: Boolean, routedType: Int?) {
        if (VoskRecognizer.isInitialized()) {
            VoskRecognizer.startRecognition()
            Bridge.log("✅ Vosk akıllı VAD + offline tanıma başlatıldı (${if (isWatch) "Saat" else "Telefon"})")
        } else {
            Bridge.log("⚠️ Vosk henüz hazır değil, hazır olunca otomatik başlayacak")
        }

        val bufSize = 1024 // ~64ms (16kHz)
        val buf = ShortArray(bufSize)
        val preRoll = ArrayDeque<ShortArray>(6)
        var totalFrames = 0
        var secPeak = 0
        var secSum = 0.0
        var secN = 0
        var allPeak = 0
        var sec = 1
        var lastActivityTime = System.currentTimeMillis()
        var wasTtsBusy = false

        // Akıllı uyarlamalı VAD (Vosk'un sessizlikte "o", "evet", "o ne" hayal görmesini tamamen engeller)
        var noiseRms = if (isWatch) 45.0 else 28.0
        var speechActive = false
        var lastSpeechAt = 0L
        var voicedChunks = 0
        var utterancePeak = 0

        while (!cancelled) {
            val n = r.read(buf, 0, bufSize)
            if (n <= 0) {
                if (!cancelled) Bridge.log("read hatası: $n")
                break
            }

            var chunkPeak = 0
            var chunkSum = 0.0
            for (i in 0 until n) {
                val v = buf[i].toInt()
                val a = abs(v)
                if (a > chunkPeak) chunkPeak = a
                if (a > secPeak) secPeak = a
                chunkSum += v.toDouble() * v
                secSum += v.toDouble() * v
                secN++
            }
            val chunkRms = sqrt(chunkSum / n)
            val now = System.currentTimeMillis()
            totalFrames += n

            val minTriggerRms = if (isWatch) 105.0 else 135.0
            val minTriggerPeak = if (isWatch) 340 else 420
            val triggerRms = maxOf(minTriggerRms, noiseRms * 2.65)
            val isVoicedNow = chunkRms >= triggerRms && chunkPeak >= minTriggerPeak

            if (isVoicedNow) lastActivityTime = now

            if (VoskRecognizer.isInitialized()) {
                if (!VoskRecognizer.isRecognizing()) {
                    VoskRecognizer.startRecognition()
                }
                val ttsBusy = VoiceEngine.isBusy()
                if (ttsBusy) {
                    if (!wasTtsBusy) {
                        wasTtsBusy = true
                        speechActive = false
                        voicedChunks = 0
                        utterancePeak = 0
                        preRoll.clear()
                        VoskRecognizer.discardUtterance()
                    }
                } else {
                    if (wasTtsBusy) {
                        wasTtsBusy = false
                        preRoll.clear()
                        VoskRecognizer.resetAfterTts()
                    }

                    val chunk = buf.copyOf(n)
                    if (isVoicedNow) {
                        if (!speechActive) {
                            speechActive = true
                            voicedChunks = 0
                            utterancePeak = 0
                            // İlk hecenin kesilmemesi için ön-tamponu (pre-roll) Vosk'a ver
                            while (preRoll.isNotEmpty()) {
                                VoskRecognizer.processAudioData(preRoll.removeFirst(), chunkPeak, 120L)
                            }
                        }
                        lastSpeechAt = now
                        voicedChunks++
                        if (chunkPeak > utterancePeak) utterancePeak = chunkPeak
                        VoskRecognizer.processAudioData(chunk, utterancePeak, voicedChunks * 64L)
                    } else if (speechActive) {
                        // Konuşma arası doğal esneme penceresi (1100ms hangover)
                        if (now - lastSpeechAt < 1100L) {
                            VoskRecognizer.processAudioData(chunk, utterancePeak, voicedChunks * 64L)
                        } else {
                            // Konuşma bitti: en az ~190ms (3 kare) ses varsa cümleyi sonuçlandır, aksi halde çıtırtıyı çöpe at
                            if (voicedChunks >= 3) {
                                VoskRecognizer.finalizeUtterance(utterancePeak, voicedChunks * 64L)
                            } else {
                                VoskRecognizer.discardUtterance()
                            }
                            speechActive = false
                            voicedChunks = 0
                            utterancePeak = 0
                            preRoll.clear()
                        }
                    } else {
                        // Saf sessizlik: gürültü tabanını uyarlamalı güncelle ve SADECE son 5 kareyi pre-roll'da tut; Vosk'a ASLA boş gürültü besleme!
                        noiseRms = (noiseRms * 0.94 + chunkRms * 0.06).coerceIn(15.0, 380.0)
                        if (preRoll.size >= 5) preRoll.removeFirst()
                        preRoll.addLast(chunk)
                    }
                }
            }

            if (secN >= RATE) {
                val rms = sqrt(secSum / secN).toInt()
                Bridge.log("sn $sec: rms=$rms peak=$secPeak noise=${noiseRms.toInt()} vad=$speechActive")
                if (secPeak > allPeak) allPeak = secPeak
                sec++
                secPeak = 0
                secSum = 0.0
                secN = 0
            }

            if (now - lastActivityTime > 300000) {
                Bridge.log("5 dakika sessizlik algılandı")
                lastActivityTime = now
            }
        }

        if (secPeak > allPeak) allPeak = secPeak
        runCatching { r.stop() }
        if (cancelled) return

        Bridge.log("Oturum sona erdi. Toplam süre: ${totalFrames / RATE} saniye")
        Bridge.log("Maksimum peak değeri: $allPeak (16-bit aralık: 0-32767)")

        if (isWatch && routedType != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            Bridge.log("UYARI: Kayıt saat mikrofonundan değildi (type $routedType)")
        } else if (allPeak < 50) {
            Bridge.log("UYARI: Ses seviyesi çok düşüktü (peak $allPeak)")
        } else {
            Bridge.log("Sesli asistan oturumu tamamlandı")
        }
    }

    private fun runPhoneSession() {
        val am = getSystemService(AudioManager::class.java)
        var rec: AudioRecord? = null
        try {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Bridge.log("HATA: mikrofon izni yok")
                return
            }

            VoiceEngine.init(applicationContext)

            // Önceki bir saat oturumundan kalabilecek iletişim cihazı/modunu temizle
            runCatching {
                am.clearCommunicationDevice()
                if (am.mode != AudioManager.MODE_NORMAL) {
                    am.mode = AudioManager.MODE_NORMAL
                }
            }

            val phoneMic = phoneMicInput(am)
            Bridge.log("Telefon mikrofonu: ${describe(phoneMic)}")

            val r = createAudioRecord(
                listOf(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC,
                    MediaRecorder.AudioSource.DEFAULT
                )
            )
            if (r == null) {
                Bridge.log("HATA: Telefon mikrofonu için AudioRecord başlatılamadı")
                return
            }
            rec = r

            if (phoneMic != null) {
                val setResult = r.setPreferredDevice(phoneMic)
                Bridge.log("setPreferredDevice(BUILTIN_MIC): $setResult")
            }

            r.startRecording()
            Thread.sleep(150)
            if (cancelled) return

            val routed = r.routedDevice
            Bridge.log("📱 Telefon kaydı başladı; yönlendirilen cihaz: ${describe(routed)}")
            Bridge.log("🎤 TELEFON MİKROFONU (10dk) - Vosk offline tanıma aktif")

            runVoskReadLoop(r, isWatch = false, routedType = routed?.type)
        } catch (_: InterruptedException) {
            if (!cancelled) Bridge.log("Telefon oturumu kesildi")
        } catch (t: Throwable) {
            Bridge.log("Telefon oturum hatası: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { rec?.stop() }
            runCatching { rec?.release() }
            VoskRecognizer.stop()
            if (!ended) main.post { endAll("telefon oturumu sona erdi") }
        }
    }

    private fun waitForBluetooth(am: AudioManager, c: TalkConnection): Boolean {
        val t0 = SystemClock.elapsedRealtime()
        var asked = false
        var forced = false

        // Çağrının ACTIVE olmasını bekle - KULLANICI SAATTE YEŞİL BUTONA BASACAK!
        Bridge.log("⏳ SAATTE YEŞİL BUTONA BASIN - Çağrının açılması bekleniyor...")
        var waitCount = 0

        while (!cancelled && c.connectionState != Connection.STATE_ACTIVE && waitCount < 300) { // 30 saniye
            Thread.sleep(100)
            waitCount++

            // 5 saniyede bir hatırlat
            if (waitCount % 50 == 0) {
                Bridge.log("⌚ Hala bekliyoruz... SAATTE YEŞİL BUTONA BASIN! (${waitCount / 10} saniye)")
            }
        }

        if (cancelled || c.connectionState != Connection.STATE_ACTIVE) {
            if (!cancelled) {
                Bridge.log("❌ ${waitCount * 100}ms içinde çağrı açılmadı! Oturum sonlandırılıyor.")
                Bridge.log("⚠️ Lütfen saatte yeşil butona basarak aramayı kabul edin!")
            }
            return false
        }

        Bridge.log("✅ ÇAĞRI AÇILDI (${waitCount * 100}ms) - Saat mikrofonu aktif!")

        while (!cancelled) {
            val dt = SystemClock.elapsedRealtime() - t0
            if (c.route == CallAudioState.ROUTE_BLUETOOTH && scoInput(am) != null) {
                Bridge.log("Rota hazır: Bluetooth ($dt ms)")
                return true
            }
            if (!asked && dt > 1500) {
                asked = true
                Bridge.log("Rota Bluetooth değil (${routeName(c.route)}); Telecom'dan isteniyor")
                try {
                    @Suppress("DEPRECATION")
                    c.setAudioRoute(CallAudioState.ROUTE_BLUETOOTH)
                } catch (t: Throwable) {
                    Bridge.log("setAudioRoute hatası: ${t.message}")
                }
            }
            if (!forced && dt > 3500) {
                forced = true
                Bridge.log("Yedek yol: setCommunicationDevice(SCO)")
                try {
                    val dev = am.availableCommunicationDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
                    if (dev == null) {
                        Bridge.log("Kullanılabilir iletişim cihazları arasında SCO yok")
                    } else {
                        am.mode = AudioManager.MODE_IN_COMMUNICATION
                        forcedAudio = true
                        Bridge.log("setCommunicationDevice sonucu: ${am.setCommunicationDevice(dev)}")
                    }
                } catch (t: Throwable) {
                    Bridge.log("setCommunicationDevice hatası: ${t.message}")
                }
            }
            if (dt > 10000) {
                Bridge.log("⚠️ Bluetooth rotası 10 saniye içinde kurulamadı; YİNE DE KAYIT DEVAM EDİYOR!")
                return true
            }
            Thread.sleep(100)
        }
        return false
    }

    private fun runSession(c: TalkConnection) {
        val am = getSystemService(AudioManager::class.java)
        var rec: AudioRecord? = null
        try {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Bridge.log("HATA: mikrofon izni yok")
                return
            }

            VoiceEngine.init(applicationContext)

            if (!waitForBluetooth(am, c) || cancelled) return

            val sco = scoInput(am)
            Bridge.log("SCO giriş cihazı: ${describe(sco)}")
            Bridge.log("Ses modu: ${modeName(am.mode)}; iletişim cihazı: ${describe(am.communicationDevice)}")

            // KRİTİK: SCO tam olarak yerleşmesi için ekstra bekle
            Bridge.log("⏳ SCO kanalının tam oturması için bekleniyor...")
            Thread.sleep(1500)
            if (cancelled) return
            Bridge.log("✅ SCO kanalı yerleşti, sürekli kayıt başlıyor")

            playPcm(tone(880.0, 220))
            if (cancelled) return

            val scoAfter = scoInput(am)
            Bridge.log("Kayıt öncesi SCO kontrolü: ${describe(scoAfter)}")
            if (scoAfter == null) {
                Bridge.log("⚠️ UYARI: SCO giriş cihazı kayboldu!")
            }

            val r = createAudioRecord(
                listOf(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    MediaRecorder.AudioSource.MIC,
                    MediaRecorder.AudioSource.DEFAULT
                )
            )
            if (r == null) {
                Bridge.log("HATA: Hiçbir AudioSource ile kayıt başlatılamadı")
                return
            }

            rec = r
            if (sco != null) {
                val setResult = r.setPreferredDevice(sco)
                Bridge.log("setPreferredDevice(SCO): $setResult")
                if (!setResult) {
                    Bridge.log("⚠️ setPreferredDevice başarısız!")
                }
            }

            try {
                am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 0)
                Bridge.log("Ses seviyesi maksimuma ayarlandı")
            } catch (t: Throwable) {
                Bridge.log("Ses seviyesi ayarlanamadı: ${t.message}")
            }

            r.startRecording()
            Thread.sleep(300)
            if (cancelled) return

            val routed = r.routedDevice
            Bridge.log("Kayıt başladı; yönlendirilen cihaz: ${describe(routed)}")

            if (routed?.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                r.stop()
                Bridge.log("❌ HATA: Kayıt SAAT mikrofonuna yönlenmedi! Type=${routed?.type}")
                Bridge.log("SAATTE YEŞİL BUTONA BASMANIZ GEREKİYOR! Çağrıyı kapatıp tekrar deneyin.")
                return
            }

            Bridge.log("🎤 SÜREKLI KAYIT (10dk) - Vosk offline tanıma aktif")
            runVoskReadLoop(r, isWatch = true, routedType = routed.type)
        } catch (_: InterruptedException) {
            if (!cancelled) Bridge.log("Saat oturumu kesildi")
        } catch (t: Throwable) {
            Bridge.log("Oturum hatası: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { rec?.stop() }
            runCatching { rec?.release() }
            VoskRecognizer.stop()
            main.post { c.finish(DisconnectCause.LOCAL) }
        }
    }

    private fun tone(freq: Double, ms: Int): ShortArray {
        val n = RATE * ms / 1000
        return ShortArray(n) { i ->
            val env = minOf(1.0, minOf(i, n - 1 - i) / (RATE * 0.01))
            (Math.sin(2 * Math.PI * freq * i / RATE) * 9000 * env).toInt().toShort()
        }
    }

    private fun playPcm(pcm: ShortArray) {
        if (pcm.isEmpty()) return

        val am = getSystemService(AudioManager::class.java)
        try {
            am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 0)
        } catch (t: Throwable) {
            Bridge.log("Çalma ses seviyesi ayarlanamadı: ${t.message}")
        }

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val fmt = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuf = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(fmt)
            .setBufferSizeInBytes(maxOf(minBuf, RATE))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try {
            track.play()
            var off = 0
            while (off < pcm.size && !cancelled) {
                val w = track.write(pcm, off, minOf(2048, pcm.size - off))
                if (w <= 0) break
                off += w
            }
            Thread.sleep(700)
            track.stop()
        } finally {
            track.release()
        }
    }

    // ---------- kapanış ----------

    fun requestStop() {
        userRequestedStop = true
        cancelled = true
        sessionThread?.interrupt()
        main.post { endAll("kullanıcı durdurdu") }
    }

    fun sessionEnded() {
        main.post { endAll("çağrı sona erdi") }
    }

    private fun endAll(reason: String, stopService: Boolean = true, notify: Boolean = true) {
        if (ended) return
        ended = true
        cancelled = true
        sessionThread?.interrupt()
        Bridge.log("Oturum kapanıyor: $reason")
        main.removeCallbacksAndMessages(null)
        Talk.conn?.finish(DisconnectCause.LOCAL)
        if (forcedAudio) {
            forcedAudio = false
            runCatching {
                val am = getSystemService(AudioManager::class.java)
                am.clearCommunicationDevice()
                am.mode = AudioManager.MODE_NORMAL
            }
        }
        busy = false
        sessionRunning = false
        if (stopService) {
            foreground = false
            if (Talk.service === this) Talk.service = null
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            stopSelf()
        }
        if (notify) {
            Talk.notifyStopped(reason, userRequestedStop)
        }
    }
}
