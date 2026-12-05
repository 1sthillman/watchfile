package app.asel.watchmic

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Arka planda güvenli Bluetooth termal yazdırma yöneticisi + kuyruk motoru.
 */
object PrinterManager {
    private const val PREFS_NAME = "wm"
    private const val KEY_SETTINGS = "printer_settings_json"

    enum class JobKind { IMAGE_BASE64, TEXT, TEST, PDF_DOC }

    data class PrintJob(
        val id: Long,
        val kind: JobKind,
        val title: String,
        val payload: String,
        val copies: Int,
        val ditherOverride: String? = null
    )

    interface EventListener {
        fun onEvent(type: String, payload: JSONObject)
    }

    @Volatile private var appContext: Context? = null
    @Volatile private var engine: PrinterEngine? = null
    @Volatile private var settings = PrinterEngine.PrinterSettings()
    @Volatile var uiListener: EventListener? = null

    private val queue = ConcurrentLinkedQueue<PrintJob>()
    private val worker = Executors.newSingleThreadExecutor()
    private val workerActive = AtomicBoolean(false)
    private val isPrinting = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var currentJobTitle: String = ""
    @Volatile private var lastJob: PrintJob? = null
    @Volatile private var jobCounter = 1L

    fun init(context: Context) {
        val ctx = context.applicationContext
        if (appContext != null && engine != null) return
        appContext = ctx
        Bridge.init(ctx)
        loadSettings(ctx)

        val eng = PrinterEngine(ctx)
        eng.listener = object : PrinterEngine.Listener {
            override fun onStatusChanged(
                connected: Boolean,
                connecting: Boolean,
                name: String,
                address: String,
                transport: String,
                protocol: String,
                message: String
            ) {
                emitStatus(message)
                updateForegroundNotification()
            }

            override fun onProgress(percent: Int, currentRow: Int, totalRows: Int, title: String) {
                val obj = JSONObject().apply {
                    put("percent", percent)
                    put("currentRow", currentRow)
                    put("totalRows", totalRows)
                    put("title", title)
                    put("queueSize", queue.size)
                }
                dispatchEvent("progress", obj)
                updateForegroundNotification("$title (%$percent)")
            }

            override fun onScanResult(devices: List<PrinterEngine.ScannedPrinter>, scanning: Boolean) {
                val arr = JSONArray()
                devices.forEach { arr.put(it.toJson()) }
                val obj = JSONObject().apply {
                    put("scanning", scanning)
                    put("devices", arr)
                }
                dispatchEvent("scan", obj)
            }

            override fun onLog(message: String) {
                val obj = JSONObject().apply { put("message", message) }
                dispatchEvent("log", obj)
            }
        }
        engine = eng
    }

    private fun requireEngine(): PrinterEngine {
        return engine ?: throw IllegalStateException("PrinterManager.init() çağrılmadı")
    }

    private fun loadSettings(ctx: Context) {
        try {
            val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_SETTINGS, null)
            if (!raw.isNullOrBlank()) {
                settings = PrinterEngine.PrinterSettings.fromJson(JSONObject(raw))
            }
        } catch (e: Exception) {
            Bridge.log("ManavPrinter ayar yükleme hatası: ${e.message}")
        }
    }

    fun getSettings(): PrinterEngine.PrinterSettings = settings

    fun saveSettings(jsonStr: String): PrinterEngine.PrinterSettings {
        val ctx = appContext ?: return settings
        try {
            val incoming = JSONObject(jsonStr)
            val merged = settings.toJson()
            val keys = incoming.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                merged.put(k, incoming.get(k))
            }
            val parsed = PrinterEngine.PrinterSettings.fromJson(merged)
            settings = parsed
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SETTINGS, parsed.toJson().toString())
                .apply()
            emitStatus("Ayarlar kaydedildi")
        } catch (e: Exception) {
            Bridge.log("ManavPrinter ayar kaydetme hatası: ${e.message}")
        }
        return settings
    }

    fun getStatusJson(): JSONObject {
        val eng = engine ?: return JSONObject().put("connected", false)
        return eng.currentStatusJson(
            queueSize = queue.size,
            printing = isPrinting.get(),
            currentJob = currentJobTitle
        ).apply {
            put("settings", settings.toJson())
            put("hasLastJob", lastJob != null)
            put("lastJobTitle", lastJob?.title ?: "")
        }
    }

    fun getPairedDevicesJson(): String {
        val eng = engine ?: return "[]"
        val arr = JSONArray()
        eng.getPairedDevices().forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun startScan(): Boolean {
        val eng = engine ?: return false
        return eng.startScan(10_000L)
    }

    fun startWifiScan(): Boolean {
        val eng = engine ?: return false
        return eng.startWifiScan()
    }

    fun getUsbPrintersJson(): String {
        val eng = engine ?: return "[]"
        val arr = JSONArray()
        eng.getUsbPrinters().forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun queryLiveStatusAsync() {
        val eng = engine ?: return
        worker.execute {
            eng.queryLiveStatus()
        }
    }

    fun isIppConnected(): Boolean {
        val st = getStatusJson()
        return st.optBoolean("connected") && st.optString("protocol") == "ipp_pdf"
    }

    fun stopScan() {
        engine?.stopScan()
    }

    @Volatile private var userStopped = false

    fun connectAsync(address: String, name: String = "", transport: String = "auto") {
        val ctx = appContext ?: return
        val eng = requireEngine()
        userStopped = false
        ensureForegroundService(ctx, "Yazıcıya bağlanılıyor...")
        worker.execute {
            val ok = eng.connect(address, name, transport)
            if (ok) {
                val patched = JSONObject().apply {
                    put("address", address)
                    if (name.isNotBlank()) put("name", name)
                    if (transport.isNotBlank()) put("transport", transport)
                }
                saveSettings(patched.toString())
            }
            emitStatus(if (ok) "Bağlı" else "Bağlanılamadı")
            updateForegroundNotification()
        }
    }

    fun autoConnectIfConfigured() {
        val eng = engine ?: return
        if (!settings.autoConnect || settings.address.isBlank()) return
        if (eng.isConnected()) return
        connectAsync(settings.address, settings.name, settings.transport)
    }

    fun disconnect() {
        userStopped = true
        queue.clear()
        isPrinting.set(false)
        currentJobTitle = ""
        engine?.abortCurrentPrint()
        engine?.disconnect(silent = false)
        forceStopForegroundService()
        emitStatus("Yazıcı durduruldu")
    }

    fun disconnectFromServiceOnly() {
        userStopped = true
        queue.clear()
        isPrinting.set(false)
        currentJobTitle = ""
        engine?.abortCurrentPrint()
        engine?.disconnect(silent = true)
        emitStatus("Yazıcı servisi durduruldu")
    }

    fun enqueueImage(
        base64Png: String,
        title: String = "Manav Fişi",
        copies: Int = settings.defaultCopies,
        ditherOverride: String? = null
    ): Long {
        val job = PrintJob(jobCounter++, JobKind.IMAGE_BASE64, title, base64Png, copies.coerceIn(1, 5), ditherOverride)
        return enqueueJob(job)
    }

    fun enqueueText(text: String, title: String = "Yazıcı Notu", copies: Int = settings.defaultCopies): Long {
        val job = PrintJob(jobCounter++, JobKind.TEXT, title, text, copies.coerceIn(1, 5))
        return enqueueJob(job)
    }

    fun enqueueTest(): Long {
        val job = PrintJob(jobCounter++, JobKind.TEST, "Test Fişi", "", 1)
        return enqueueJob(job)
    }

    fun enqueueIppDocument(docJson: String, format: String, title: String = "Manav Belgesi"): Long {
        val job = PrintJob(jobCounter++, JobKind.PDF_DOC, title, docJson, 1, format)
        return enqueueJob(job)
    }

    fun reprintLast(): Boolean {
        val job = lastJob ?: return false
        enqueueJob(job.copy(id = jobCounter++))
        return true
    }

    fun clearQueue() {
        queue.clear()
        engine?.abortCurrentPrint()
        emitStatus("Kuyruk temizlendi")
        updateForegroundNotification()
    }

    private fun enqueueJob(job: PrintJob): Long {
        val ctx = appContext ?: return -1L
        userStopped = false
        if (job.kind != JobKind.TEST) {
            lastJob = job
        }
        queue.add(job)
        ensureForegroundService(ctx, "Yazdırılıyor: ${job.title}")
        emitStatus("Kuyruğa eklendi: ${job.title}")
        pumpQueue()
        return job.id
    }

    private fun pumpQueue() {
        if (!workerActive.compareAndSet(false, true)) return
        worker.execute {
            val ctx = appContext
            val pm = ctx?.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wl = try {
                pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchMic:PrinterQueue")?.apply {
                    acquire(420_000L)
                }
            } catch (_: Exception) { null }

            try {
                while (true) {
                    val job = queue.poll() ?: break
                    val eng = engine ?: break
                    isPrinting.set(true)
                    currentJobTitle = job.title
                    emitStatus("Yazdırılıyor: ${job.title}")
                    updateForegroundNotification("Yazdırılıyor: ${job.title}")

                    val res: Pair<Boolean, String> = when (job.kind) {
                        JobKind.IMAGE_BASE64 -> eng.printBase64Image(job.payload, settings, job.title, job.copies, job.ditherOverride)
                        JobKind.TEXT -> {
                            val bmp = eng.renderTextToBitmap(job.payload, settings.paperWidth)
                            try {
                                eng.printBitmap(bmp, settings, job.title, job.copies)
                            } finally {
                                if (!bmp.isRecycled) bmp.recycle()
                            }
                        }
                        JobKind.TEST -> eng.printTestPage(settings, settings.shopName.ifBlank { "MANAV" })
                        JobKind.PDF_DOC -> {
                            val fmt = job.ditherOverride ?: "A4"
                            val pdf = DocumentPrintHelper.buildPdfBytes(job.payload, fmt, settings)
                            DocumentPrintHelper.sendIppPdfJob(eng.activeWifiIp, eng.activeWifiPort, job.title, pdf)
                        }
                    }

                    isPrinting.set(false)
                    currentJobTitle = ""

                    if (res.first && settings.beep) {
                        playCompletionChime()
                    }

                    val doneObj = JSONObject().apply {
                        put("id", job.id)
                        put("title", job.title)
                        put("success", res.first)
                        put("message", res.second)
                        put("queueSize", queue.size)
                    }
                    dispatchEvent("jobDone", doneObj)
                    emitStatus(res.second)

                    if (queue.isNotEmpty()) Thread.sleep(250)
                }
            } catch (e: Exception) {
                Bridge.log("PrinterQueue hatası: ${e.message}")
            } finally {
                isPrinting.set(false)
                currentJobTitle = ""
                workerActive.set(false)
                try { if (wl?.isHeld == true) wl.release() } catch (_: Exception) {}
                updateForegroundNotification()
                if (queue.isNotEmpty()) {
                    pumpQueue()
                }
            }
        }
    }

    private fun playCompletionChime() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 85)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 260)
            mainHandler.postDelayed({ runCatching { tg.release() } }, 450)
        } catch (_: Exception) {}
    }

    private fun emitStatus(message: String) {
        val status = getStatusJson().apply { put("message", message) }
        dispatchEvent("status", status)
    }

    private fun dispatchEvent(type: String, payload: JSONObject) {
        if (uiListener == null) return
        mainHandler.post {
            try {
                uiListener?.onEvent(type, payload)
            } catch (_: Exception) {}
        }
    }

    private fun ensureForegroundService(ctx: Context, statusText: String) {
        try {
            val intent = Intent(ctx, PrinterService::class.java).apply {
                action = PrinterService.ACTION_START
                putExtra(PrinterService.EXTRA_STATUS, statusText)
            }
            ctx.startForegroundService(intent)
        } catch (e: Exception) {
            Bridge.log("PrinterService başlatılamadı: ${e.message}")
        }
    }

    private fun updateForegroundNotification(overrideText: String? = null) {
        if (userStopped) return
        val ctx = appContext ?: return
        val eng = engine ?: return
        if (!eng.isConnected() && !isPrinting.get() && queue.isEmpty()) return
        try {
            val text = overrideText ?: when {
                isPrinting.get() -> "Yazdırılıyor: $currentJobTitle"
                eng.isConnected() -> "Bağlı: ${settings.name.ifBlank { settings.address }}"
                else -> "Beklemede"
            }
            val intent = Intent(ctx, PrinterService::class.java).apply {
                action = PrinterService.ACTION_UPDATE
                putExtra(PrinterService.EXTRA_STATUS, text)
            }
            ctx.startService(intent)
        } catch (_: Exception) {}
    }

    private fun forceStopForegroundService() {
        val ctx = appContext ?: return
        try {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm?.cancel(7041)
        } catch (_: Exception) {}
        try {
            val stopIntent = Intent(ctx, PrinterService::class.java).apply {
                action = PrinterService.ACTION_STOP
            }
            ctx.startService(stopIntent)
        } catch (_: Exception) {
            try {
                ctx.stopService(Intent(ctx, PrinterService::class.java))
            } catch (_: Exception) {}
        }
    }

    private fun stopForegroundServiceIfIdle() {
        if (!isPrinting.get() && queue.isEmpty() && engine?.isConnected() != true) {
            forceStopForegroundService()
        }
    }
}

/**
 * Arka planda ekran kapalıyken bile Bluetooth bağlantısını ve yazdırma kuyruğunu koruyan Foreground Service.
 */
class PrinterService : Service() {

    companion object {
        const val ACTION_START = "app.asel.watchmic.PRINTER_START"
        const val ACTION_UPDATE = "app.asel.watchmic.PRINTER_UPDATE"
        const val ACTION_STOP = "app.asel.watchmic.PRINTER_STOP"
        const val EXTRA_STATUS = "status_text"
        private const val CHANNEL_ID = "manav_printer_channel"
        private const val NOTIF_ID = 7041
    }

    override fun onCreate() {
        super.onCreate()
        PrinterManager.init(this)
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            PrinterManager.disconnectFromServiceOnly()
            stopAndRemoveNotification()
            stopSelf()
            return START_NOT_STICKY
        }

        val text = intent?.getStringExtra(EXTRA_STATUS) ?: "Termal yazıcı arka plan servisi aktif"
        val notif = buildNotification(text)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val hasBt = checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                val fgsType = if (hasBt) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                }
                startForeground(NOTIF_ID, notif, fgsType)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (e: SecurityException) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIF_ID, notif)
                }
            } catch (_: Exception) {
                Bridge.log("PrinterService foreground hatası: ${e.message}")
            }
        }

        val nm = getSystemService(NotificationManager::class.java)
        nm?.notify(NOTIF_ID, notif)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        PrinterManager.disconnectFromServiceOnly()
        stopAndRemoveNotification()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        PrinterManager.disconnectFromServiceOnly()
        stopAndRemoveNotification()
        super.onDestroy()
    }

    private fun stopAndRemoveNotification() {
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching {
            getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Manav Termal Yazıcı",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Arka plan fiş ve etiket yazdırma servisi"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, ManavActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, PrinterService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Manav Termal Yazıcı")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .setContentIntent(pi)
            .addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Durdur",
                    stopPi
                ).build()
            )
            .build()
    }
}
