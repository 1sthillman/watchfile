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
}

/**
 * Oturum akışı (tanı sürümü):
 *  1) tetik gelir  2) self-managed çağrı ile saat aranır, 1 sn sonra otomatik açılır
 *  3) rota Bluetooth olunca bip çalar  4) 6 sn saat mikrofonundan kayıt  5) kayıt saate geri çalınır
 *  6) çağrı kapanır, servis durur
 */
class TalkService : Service() {

    companion object {
        private const val CH = "watchmic"
        private const val NOTIF_ID = 17
        private const val EXTRA_FROM_WATCH = "fromWatch"
        private const val RATE = 16000

        fun start(ctx: Context, fromWatch: Boolean) {
            val i = Intent(ctx, TalkService::class.java).putExtra(EXTRA_FROM_WATCH, fromWatch)
            try {
                ctx.startForegroundService(i)
            } catch (t: Throwable) {
                Bridge.log("Servis başlatılamadı: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var busy = false
    @Volatile private var ended = false
    @Volatile private var cancelled = false
    @Volatile private var sessionRunning = false
    @Volatile private var forcedAudio = false
    private var attempts = 0
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Bridge.init(applicationContext)
        Talk.service = this
        startFg()
        if (busy) {
            Bridge.log("Zaten aktif bir oturum var")
            return START_NOT_STICKY
        }
        busy = true
        ended = false
        cancelled = false
        attempts = 0
        val fromWatch = intent?.getBooleanExtra(EXTRA_FROM_WATCH, false) == true
        Bridge.log(if (fromWatch) "Oturum: saatten tetiklendi" else "Oturum: elle başlatıldı")
        // İptal edilen çağrıyı Telecom'un bırakması için çok kısa bekleme
        main.postDelayed({ ring() }, if (fromWatch) 100L else 0L)
        // Timeout 10 dakika (sesli asistan için uzun oturum)
        main.postDelayed({ if (busy && !ended) endAll("zaman aşımı (10 dk)") }, 600_000L)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cancelled = true
        if (Talk.service === this) Talk.service = null
        super.onDestroy()
    }

    private fun startFg() {
        if (foreground) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Saat asistanı", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Saat asistanı")
            .setContentText("Saat mikrofonu hazırlanıyor")
            .setOngoing(true)
            .build()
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
        if (sessionRunning || ended) return
        sessionRunning = true
        Thread({ runSession(c) }, "watchmic-session").start()
    }

    private fun scoInput(am: AudioManager): AudioDeviceInfo? =
        am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    private fun describe(d: AudioDeviceInfo?): String =
        if (d == null) "yok" else "${d.productName} (type ${d.type})"

    private fun waitForBluetooth(am: AudioManager, c: TalkConnection) {
        val t0 = SystemClock.elapsedRealtime()
        var asked = false
        var forced = false
        
        // Çağrının ACTIVE olmasını bekle - KULLANICI SAATTE YEŞİL BUTONA BASACAK!
        Bridge.log("⏳ SAATTE YEŞİL BUTONA BASIN - Çağrının açılması bekleniyor...")
        var waitCount = 0
        var reminded = false
        
        while (!cancelled && c.connectionState != Connection.STATE_ACTIVE && waitCount < 300) { // 30 saniye
            Thread.sleep(100)
            waitCount++
            
            // 5 saniyede bir hatırlat
            if (waitCount % 50 == 0) {
                Bridge.log("⌚ Hala bekliyoruz... SAATTE YEŞİL BUTONA BASIN! (${waitCount / 10} saniye)")
                reminded = true
            }
        }
        
        if (c.connectionState != Connection.STATE_ACTIVE) {
            Bridge.log("❌ ${waitCount * 100}ms içinde çağrı açılmadı! Oturum sonlandırılıyor.")
            Bridge.log("⚠️ Lütfen saatte yeşil butona basarak aramayı kabul edin!")
            return
        }
        
        Bridge.log("✅ ÇAĞRI AÇILDI (${waitCount * 100}ms) - Saat mikrofonu aktif!")
        
        while (!cancelled) {
            val dt = SystemClock.elapsedRealtime() - t0
            if (c.route == CallAudioState.ROUTE_BLUETOOTH && scoInput(am) != null) {
                Bridge.log("Rota hazır: Bluetooth ($dt ms)")
                return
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
            if (dt > 10000) { // 10 saniye (eski: 7 saniye)
                Bridge.log("⚠️ Bluetooth rotası 10 saniye içinde kurulamadı; YİNE DE KAYIT DEVAM EDİYOR!")
                return
            }
            Thread.sleep(100)
        }
    }

    private fun runSession(c: TalkConnection) {
        val am = getSystemService(AudioManager::class.java)
        var rec: AudioRecord? = null
        try {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                Bridge.log("HATA: mikrofon izni yok")
                return
            }
            
            // VoiceEngine'i başlat
            VoiceEngine.init(applicationContext)
            
            waitForBluetooth(am, c)
            if (cancelled) return

            val sco = scoInput(am)
            Bridge.log("SCO giriş cihazı: ${describe(sco)}")
            Bridge.log("Ses modu: ${modeName(am.mode)}; iletişim cihazı: ${describe(am.communicationDevice)}")

            // KRİTİK: SCO tam olarak yerleşmesi için ekstra bekle
            Bridge.log("⏳ SCO kanalının tam oturması için bekleniyor...")
            Thread.sleep(1500) // 1.5 saniye bekle
            Bridge.log("✅ SCO kanalı yerleşti, sürekli kayıt başlıyor")
            
            playPcm(tone(880.0, 220))
            if (cancelled) return
            
            // Tekrar kontrol - mikrofon cihazı değişmiş olabilir
            val scoAfter = scoInput(am)
            Bridge.log("Kayıt öncesi SCO kontrolü: ${describe(scoAfter)}")
            if (scoAfter == null) {
                Bridge.log("⚠️ UYARI: SCO giriş cihazı kayboldu!")
            }

            val minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            
            // Farklı audio source'ları dene
            val sources = listOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.MIC,
                MediaRecorder.AudioSource.DEFAULT
            )
            
            var r: AudioRecord? = null
            for (source in sources) {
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
                        break
                    } else {
                        r.release()
                        r = null
                    }
                } catch (t: Throwable) {
                    Bridge.log("AudioSource $source başarısız: ${t.message}")
                    r?.release()
                    r = null
                }
            }
            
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
            
            // Kazanç artırma
            try {
                am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, am.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL), 0)
                Bridge.log("Ses seviyesi maksimuma ayarlandı")
            } catch (t: Throwable) {
                Bridge.log("Ses seviyesi ayarlanamadı: ${t.message}")
            }
            
            // Kayıt başlat
            r.startRecording()
            Thread.sleep(300)
            val routed = r.routedDevice
            Bridge.log("Kayıt başladı; yönlendirilen cihaz: ${describe(routed)}")
            
            // KONTROL: Eğer telefon mikrofonundaysa DURDUR
            if (routed?.type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                r.stop()
                Bridge.log("❌ HATA: Kayıt SAAT mikrofonuna yönlenmedi! Type=${routed?.type}")
                Bridge.log("SAATTE YEŞİL BUTONA BASMANIZ GEREKİYOR! Çağrıyı kapatıp tekrar deneyin.")
                return
            }
            
            Bridge.log("🎤 SÜREKLI KAYIT (10dk) - Vosk offline tanıma aktif")
            
            // Vosk'u başlat
            if (VoskRecognizer.isInitialized()) {
                VoskRecognizer.startRecognition()
                Bridge.log("✅ Vosk offline tanıma başlatıldı")
            } else {
                Bridge.log("⚠️ Vosk henüz hazır değil")
            }
            
            // Sürekli dinleme - 6 saniye değil, kapanana kadar
            val bufSize = 1024
            val buf = ShortArray(bufSize)
            var totalFrames = 0
            var secPeak = 0
            var secSum = 0.0
            var secN = 0
            var allPeak = 0
            var sec = 1
            var lastActivityTime = System.currentTimeMillis()
            
            while (!cancelled) {
                val n = r.read(buf, 0, bufSize)
                if (n <= 0) {
                    Bridge.log("read hatası: $n")
                    break
                }
                
                // Vosk'a ses verisini gönder (TTS konuşurken kendi sesimizi dinlemeyelim)
                if (VoskRecognizer.isInitialized() && !VoiceEngine.isBusy()) {
                    VoskRecognizer.processAudioData(buf.copyOf(n))
                }
                
                // Ses aktivitesi kontrolü
                var hasActivity = false
                for (i in 0 until n) {
                    val v = buf[i].toInt()
                    val a = abs(v)
                    if (a > secPeak) secPeak = a
                    secSum += v.toDouble() * v
                    secN++
                    
                    if (a > 500) hasActivity = true // Ses algılandı
                }
                
                if (hasActivity) {
                    lastActivityTime = System.currentTimeMillis()
                }
                
                totalFrames += n
                
                // Her saniye log
                if (secN >= RATE) {
                    val rms = sqrt(secSum / secN).toInt()
                    Bridge.log("sn $sec: rms=$rms peak=$secPeak")
                    if (secPeak > allPeak) allPeak = secPeak
                    sec++
                    secPeak = 0
                    secSum = 0.0
                    secN = 0
                }
                
                // Sessizlik kontrolü - 5 dakika sessizlik varsa uyar
                val silenceDuration = System.currentTimeMillis() - lastActivityTime
                if (silenceDuration > 300000) {
                    Bridge.log("5 dakika sessizlik algılandı")
                    lastActivityTime = System.currentTimeMillis() // Reset
                }
            }
            
            if (secPeak > allPeak) allPeak = secPeak
            r.stop()
            if (cancelled) return

            val type = routed?.type
            Bridge.log("Oturum sona erdi. Toplam süre: ${totalFrames / RATE} saniye")
            Bridge.log("Maksimum peak değeri: $allPeak (16-bit aralık: 0-32767)")
            
            if (type != AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                Bridge.log("UYARI: Kayıt saat mikrofonundan değildi (type $type)")
            } else if (allPeak < 50) {
                Bridge.log("UYARI: Ses seviyesi çok düşüktü (peak $allPeak)")
            } else {
                Bridge.log("Sesli asistan oturumu tamamlandı")
            }
        } catch (t: Throwable) {
            Bridge.log("Oturum hatası: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            runCatching { rec?.release() }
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
        
        // Ses seviyesini artır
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
            .setBufferSizeInBytes(maxOf(minBuf, RATE)) // ~0,5 sn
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
            Thread.sleep(700) // tamponun boşalmasını bekle
            track.stop()
        } finally {
            track.release()
        }
    }

    // ---------- kapanış ----------

    fun requestStop() {
        main.post { endAll("kullanıcı durdurdu") }
    }

    fun sessionEnded() {
        main.post { endAll("çağrı sona erdi") }
    }

    private fun endAll(reason: String) {
        if (ended) return
        ended = true
        cancelled = true
        Bridge.log("Oturum kapanıyor: $reason")
        main.removeCallbacksAndMessages(null)
        Talk.conn?.finish(DisconnectCause.LOCAL)
        if (forcedAudio) {
            runCatching {
                val am = getSystemService(AudioManager::class.java)
                am.clearCommunicationDevice()
                am.mode = AudioManager.MODE_NORMAL
            }
        }
        busy = false
        sessionRunning = false
        foreground = false
        if (Talk.service === this) Talk.service = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }
}
