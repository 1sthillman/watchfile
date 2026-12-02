package app.asel.watchmic

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manav Termal Yazıcı Motoru
 * - MXW01 / Pocket BLE GATT protokolü (AE30 / AE01 / AE03)
 * - Standart BLE ESC/POS fallback (49535343 / E7810A71 / FF00)
 * - Classic Bluetooth SPP RFCOMM ESC/POS (GS v 0)
 * - Arka plan güvenli (WakeLock, MTU 512, HIGH priority, onCharacteristicWrite senkronizasyonu)
 */
class PrinterEngine(private val context: Context) {

    companion object {
        private const val TAG = "ManavPrinter"

        // MXW01 BLE UUIDs
        val MXW_SERVICE_UUID: UUID = UUID.fromString("0000ae30-0000-1000-8000-00805f9b34fb")
        val MXW_CMD_CHAR_UUID: UUID = UUID.fromString("0000ae01-0000-1000-8000-00805f9b34fb")
        val MXW_NOTIFY_CHAR_UUID: UUID = UUID.fromString("0000ae02-0000-1000-8000-00805f9b34fb")
        val MXW_DATA_CHAR_UUID: UUID = UUID.fromString("0000ae03-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        // Yaygın ESC/POS BLE servis UUID'leri
        private val GENERIC_BLE_SERVICES = listOf(
            UUID.fromString("49535343-fe7d-4ae5-8fa9-9fafd205e455"),
            UUID.fromString("e7810a71-73ae-499d-8c15-faa9aef0c3f2"),
            UUID.fromString("0000ff00-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("0000fee7-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("000018f0-0000-1000-8000-00805f9b34fb")
        )

        // Classic Bluetooth SPP
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        // MXW01 hex komutları
        private const val MXW_CMD_RESET = "2221A70000000000"
        private const val MXW_CMD_STATUS = "2221A80000000000"
        private const val MXW_CMD_PREPARE = "2221B10001000000FF"
        private const val MXW_CMD_INIT = "2221A10001000000FF"
        private const val MXW_CMD_END = "2221AD000100000000"
        private const val MXW_CMD_FEED = "2221A40001000000"
        private const val MXW_CMD_CUT = "2221A30001000000"
        private const val MXW_CMD_BEEP = "2221B500020000000100"

        private val PRINTER_NAME_HINTS = listOf(
            "MXW01", "MXW", "MPT", "MTP", "RPP", "POS", "PRINTER", "PRINT",
            "XPRINTER", "ZJIANG", "ZJ-", "BIXOLON", "STAR", "EPSON", "GPRINTER",
            "GOOJPRT", "PERIPAGE", "PAPERANG", "CAT", "THERMAL", "58MM", "80MM", "PT-", "YAZICI"
        )
    }

    data class PrinterSettings(
        val address: String = "",
        val name: String = "",
        val transport: String = "auto", // "auto" | "ble" | "spp"
        val paperWidth: Int = 58,       // 58 -> 384px, 80 -> 576px
        val paperMode: String = "continuous", // "continuous" (sonsuz rulo) | "label" (yapışkanlı kesik etiket)
        val labelHeightMm: Int = 30,    // yapışkanlı etiket yüksekliği (mm)
        val labelGapMm: Int = 4,        // kesik/boşluk beslemesi (mm)
        val intensity: Int = 98,        // 40..120 (MXW01 ısı/koyuluk)
        val contrast: Int = 12,         // -40..40 keskinlik/kontrast ayarı
        val ditherMode: String = "threshold", // "threshold" | "dither" | "atkinson"
        val rowDelayMs: Int = 10,       // 4..35 ms
        val autoConnect: Boolean = true,
        val autoFeedLines: Int = 3,
        val cutPaper: Boolean = false,
        val beep: Boolean = false,
        val defaultCopies: Int = 1
    ) {
        fun paperWidthPx(): Int = if (paperWidth >= 72) 576 else 384

        fun toJson(): JSONObject = JSONObject().apply {
            put("address", address)
            put("name", name)
            put("transport", transport)
            put("paperWidth", paperWidth)
            put("paperMode", paperMode)
            put("labelHeightMm", labelHeightMm)
            put("labelGapMm", labelGapMm)
            put("intensity", intensity)
            put("contrast", contrast)
            put("ditherMode", ditherMode)
            put("rowDelayMs", rowDelayMs)
            put("autoConnect", autoConnect)
            put("autoFeedLines", autoFeedLines)
            put("cutPaper", cutPaper)
            put("beep", beep)
            put("defaultCopies", defaultCopies)
        }

        companion object {
            fun fromJson(json: JSONObject): PrinterSettings {
                val rawDither = json.optString("ditherMode", "threshold")
                val safeDither = when (rawDither) {
                    "dither", "atkinson" -> rawDither
                    else -> "threshold"
                }
                return PrinterSettings(
                    address = json.optString("address", ""),
                    name = json.optString("name", ""),
                    transport = json.optString("transport", "auto"),
                    paperWidth = json.optInt("paperWidth", 58).let { if (it >= 72) 80 else 58 },
                    paperMode = if (json.optString("paperMode", "continuous") == "label") "label" else "continuous",
                    labelHeightMm = json.optInt("labelHeightMm", 30).coerceIn(20, 120),
                    labelGapMm = json.optInt("labelGapMm", 4).coerceIn(0, 16),
                    intensity = json.optInt("intensity", 98).coerceIn(40, 120),
                    contrast = json.optInt("contrast", 12).coerceIn(-40, 40),
                    ditherMode = safeDither,
                    rowDelayMs = json.optInt("rowDelayMs", 10).coerceIn(3, 50),
                    autoConnect = json.optBoolean("autoConnect", true),
                    autoFeedLines = json.optInt("autoFeedLines", 3).coerceIn(0, 8),
                    cutPaper = json.optBoolean("cutPaper", false),
                    beep = json.optBoolean("beep", false),
                    defaultCopies = json.optInt("defaultCopies", 1).coerceIn(1, 5)
                )
            }
        }
    }

    data class ScannedPrinter(
        val address: String,
        val name: String,
        val rssi: Int,
        val transport: String, // "ble" | "spp"
        val paired: Boolean,
        val likelyPrinter: Boolean
    ) {
        fun toJson(): JSONObject = JSONObject().apply {
            put("address", address)
            put("name", name)
            put("rssi", rssi)
            put("transport", transport)
            put("paired", paired)
            put("likelyPrinter", likelyPrinter)
        }
    }

    interface Listener {
        fun onStatusChanged(connected: Boolean, connecting: Boolean, name: String, address: String, transport: String, protocol: String, message: String)
        fun onProgress(percent: Int, currentRow: Int, totalRows: Int, title: String)
        fun onScanResult(devices: List<ScannedPrinter>, scanning: Boolean)
        fun onLog(message: String)
    }

    private val bluetoothManager: BluetoothManager? =
        context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile var listener: Listener? = null

    // Aktif bağlantı durumu
    private val stateLock = Any()
    @Volatile private var connected = false
    @Volatile private var connecting = false
    @Volatile private var activeAddress = ""
    @Volatile private var activeName = ""
    @Volatile private var activeTransport = "" // "ble" | "spp"
    @Volatile private var activeProtocol = ""  // "mxw01" | "ble_escpos" | "spp_escpos"

    // BLE GATT nesneleri
    private var gatt: BluetoothGatt? = null
    private var cmdChar: BluetoothGattCharacteristic? = null
    private var notifyChar: BluetoothGattCharacteristic? = null
    private var dataChar: BluetoothGattCharacteristic? = null
    private var bleWriteChar: BluetoothGattCharacteristic? = null
    @Volatile private var currentMtu = 23
    private var pendingConnectFuture: CompletableFuture<Boolean>? = null
    private var pendingWriteFuture: CompletableFuture<Int>? = null
    private var pendingDescriptorFuture: CompletableFuture<Int>? = null

    // MXW01 AE02 bildirim / akış kontrol durumu
    @Volatile private var printerPausedOrHot = false
    @Volatile private var lastNotifyHex = ""
    @Volatile private var lastNotifyAt = 0L
    @Volatile private var activeNotifyPrintLatch: CompletableFuture<String>? = null

    // Classic SPP nesneleri
    private var sppSocket: BluetoothSocket? = null
    private var sppOut: OutputStream? = null

    // Tarama durumu
    private var leScanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private val isScanning = AtomicBoolean(false)
    private val discoveredMap = ConcurrentHashMap<String, ScannedPrinter>()
    private var scanTimeoutRunnable: Runnable? = null

    // İptal bayrağı
    private val abortFlag = AtomicBoolean(false)

    // İzin yardımcıları
    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    fun isBluetoothEnabled(): Boolean = bluetoothAdapter?.isEnabled == true

    fun isConnected(): Boolean = connected && ((activeTransport == "ble" && gatt != null) || (activeTransport == "spp" && sppSocket?.isConnected == true))

    fun currentStatusJson(queueSize: Int = 0, printing: Boolean = false, currentJob: String = ""): JSONObject = JSONObject().apply {
        put("connected", isConnected())
        put("connecting", connecting)
        put("bluetoothEnabled", isBluetoothEnabled())
        put("hasPermissions", hasConnectPermission() && hasScanPermission())
        put("address", activeAddress)
        put("name", activeName)
        put("transport", activeTransport)
        put("protocol", activeProtocol)
        put("mtu", currentMtu)
        put("queueSize", queueSize)
        put("printing", printing)
        put("currentJob", currentJob)
    }

    fun abortCurrentPrint() {
        abortFlag.set(true)
    }

    private fun log(msg: String) {
        Bridge.log("$TAG: $msg")
        listener?.onLog(msg)
    }

    private fun notifyStatus(msg: String) {
        listener?.onStatusChanged(
            connected = isConnected(),
            connecting = connecting,
            name = activeName,
            address = activeAddress,
            transport = activeTransport,
            protocol = activeProtocol,
            message = msg
        )
    }

    // ==================== TARAMA & EŞLEŞMİŞ CİHAZLAR ====================

    @SuppressLint("MissingPermission")
    fun getPairedDevices(): List<ScannedPrinter> {
        val result = mutableListOf<ScannedPrinter>()
        if (!hasConnectPermission() || bluetoothAdapter == null) return result
        try {
            val bonded = bluetoothAdapter.bondedDevices ?: emptySet()
            for (d in bonded) {
                val addr = d.address ?: continue
                val devName = safeDeviceName(d)
                val transport = when (d.type) {
                    BluetoothDevice.DEVICE_TYPE_LE -> "ble"
                    BluetoothDevice.DEVICE_TYPE_DUAL -> if (isLikelyPrinterName(devName)) "ble" else "spp"
                    else -> "spp"
                }
                result.add(
                    ScannedPrinter(
                        address = addr,
                        name = devName,
                        rssi = 0,
                        transport = transport,
                        paired = true,
                        likelyPrinter = isLikelyPrinterName(devName)
                    )
                )
            }
        } catch (e: Exception) {
            log("Eşleşmiş cihazlar okunamadı: ${e.message}")
        }
        return result.sortedWith(compareByDescending<ScannedPrinter> { it.likelyPrinter }.thenBy { it.name })
    }

    @SuppressLint("MissingPermission")
    fun startScan(durationMs: Long = 10000L): Boolean {
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            log("Bluetooth kapalı, tarama başlatılamadı")
            return false
        }
        if (!hasScanPermission() || !hasConnectPermission()) {
            log("Bluetooth tarama izni eksik")
            return false
        }

        stopScan()
        discoveredMap.clear()

        // Eşleşmiş olası yazıcıları da listeye başlangıç olarak ekle
        for (paired in getPairedDevices()) {
            if (paired.likelyPrinter || paired.transport == "ble") {
                discoveredMap[paired.address] = paired
            }
        }

        val scanner = bluetoothAdapter.bluetoothLeScanner
        if (scanner == null) {
            log("BLE Scanner kullanılamıyor")
            listener?.onScanResult(sortedScanList(), false)
            return false
        }
        leScanner = scanner

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val addr = dev.address ?: return
                val devName = result.scanRecord?.deviceName ?: safeDeviceName(dev)
                val hasMxwUuid = result.scanRecord?.serviceUuids?.any {
                    it.uuid == MXW_SERVICE_UUID || GENERIC_BLE_SERVICES.contains(it.uuid)
                } == true
                val likely = hasMxwUuid || isLikelyPrinterName(devName)
                // İsmi boş olmayan veya yazıcı adayı olan cihazları al
                if (devName.isBlank() && !likely) return

                val finalName = if (devName.isNotBlank()) devName else "BLE Yazıcı ($addr)"
                val paired = try { dev.bondState == BluetoothDevice.BOND_BONDED } catch (_: Exception) { false }
                val existing = discoveredMap[addr]
                discoveredMap[addr] = ScannedPrinter(
                    address = addr,
                    name = finalName,
                    rssi = result.rssi,
                    transport = "ble",
                    paired = paired || (existing?.paired == true),
                    likelyPrinter = likely || (existing?.likelyPrinter == true)
                )
                listener?.onScanResult(sortedScanList(), true)
            }

            override fun onScanFailed(errorCode: Int) {
                log("BLE tarama hatası: $errorCode")
                isScanning.set(false)
                listener?.onScanResult(sortedScanList(), false)
            }
        }

        scanCallback = cb
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        return try {
            isScanning.set(true)
            scanner.startScan(null, settings, cb)
            log("BLE tarama başladı (${durationMs}ms)")
            listener?.onScanResult(sortedScanList(), true)
            val r = Runnable { stopScan() }
            scanTimeoutRunnable = r
            mainHandler.postDelayed(r, durationMs)
            true
        } catch (e: Exception) {
            isScanning.set(false)
            log("Tarama başlatma hatası: ${e.message}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        scanTimeoutRunnable = null
        val cb = scanCallback
        scanCallback = null
        if (cb != null && hasScanPermission()) {
            try {
                leScanner?.stopScan(cb)
            } catch (_: Exception) {}
        }
        if (isScanning.getAndSet(false)) {
            log("BLE tarama durduruldu (${discoveredMap.size} cihaz)")
            listener?.onScanResult(sortedScanList(), false)
        }
    }

    private fun sortedScanList(): List<ScannedPrinter> {
        return discoveredMap.values.sortedWith(
            compareByDescending<ScannedPrinter> { it.likelyPrinter }
                .thenByDescending { it.paired }
                .thenByDescending { if (it.rssi == 0) -999 else it.rssi }
        )
    }

    // ==================== BAĞLANTI ====================

    @SuppressLint("MissingPermission")
    fun connect(address: String, preferredName: String = "", preferredTransport: String = "auto"): Boolean {
        if (address.isBlank()) return false
        if (bluetoothAdapter == null || !bluetoothAdapter.isEnabled) {
            log("Bluetooth açık değil")
            notifyStatus("Bluetooth açık değil")
            return false
        }
        if (!hasConnectPermission()) {
            log("BLUETOOTH_CONNECT izni yok")
            notifyStatus("Bluetooth izni gerekli")
            return false
        }

        stopScan()

        if (isConnected() && activeAddress.equals(address, ignoreCase = true)) {
            notifyStatus("Bağlı")
            return true
        }

        disconnect(silent = true)

        synchronized(stateLock) {
            connecting = true
            activeAddress = address
            if (preferredName.isNotBlank()) activeName = preferredName
        }
        notifyStatus("Bağlanıyor...")

        val device = try {
            bluetoothAdapter.getRemoteDevice(address)
        } catch (e: Exception) {
            synchronized(stateLock) { connecting = false }
            log("Geçersiz Bluetooth adresi: $address")
            notifyStatus("Geçersiz adres")
            return false
        }

        val devName = safeDeviceName(device).ifBlank { preferredName.ifBlank { "Termal Yazıcı" } }
        synchronized(stateLock) { activeName = devName }

        // Transport seçimi: auto ise BLE yazıcılar için önce BLE dene, başarısızsa ve bonded classic ise SPP dene
        val deviceType = try { device.type } catch (_: Exception) { BluetoothDevice.DEVICE_TYPE_UNKNOWN }
        val isBonded = try { device.bondState == BluetoothDevice.BOND_BONDED } catch (_: Exception) { false }

        val order = when (preferredTransport) {
            "spp" -> listOf("spp", "ble")
            "ble" -> listOf("ble", "spp")
            else -> when {
                deviceType == BluetoothDevice.DEVICE_TYPE_CLASSIC -> listOf("spp")
                deviceType == BluetoothDevice.DEVICE_TYPE_LE -> listOf("ble")
                isLikelyPrinterName(devName) && !isBonded -> listOf("ble")
                isBonded && deviceType == BluetoothDevice.DEVICE_TYPE_DUAL -> listOf("ble", "spp")
                else -> listOf("ble", "spp")
            }
        }

        for (mode in order) {
            val ok = if (mode == "ble") connectBleWithRetry(device) else connectSpp(device)
            if (ok) {
                synchronized(stateLock) {
                    connecting = false
                    connected = true
                    activeTransport = mode
                }
                log("Yazıcıya bağlanıldı: $activeName ($activeAddress) [$mode / $activeProtocol]")
                notifyStatus("Bağlı")
                return true
            }
        }

        synchronized(stateLock) {
            connecting = false
            connected = false
            activeTransport = ""
            activeProtocol = ""
        }
        notifyStatus("Bağlanılamadı")
        return false
    }

    private fun connectBleWithRetry(device: BluetoothDevice): Boolean {
        for (attempt in 1..2) {
            if (attempt > 1) {
                log("BLE yeniden bağlanma denemesi $attempt/2...")
                Thread.sleep(600)
            }
            if (connectBleOnce(device)) return true
        }
        return false
    }

    @SuppressLint("MissingPermission")
    private fun connectBleOnce(device: BluetoothDevice): Boolean {
        closeGattInternal()
        val future = CompletableFuture<Boolean>()
        pendingConnectFuture = future
        currentMtu = 23
        cmdChar = null
        notifyChar = null
        dataChar = null
        bleWriteChar = null
        printerPausedOrHot = false
        lastNotifyHex = ""
        lastNotifyAt = 0L
        activeNotifyPrintLatch = null

        val gattCallback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    log("GATT bağlandı, MTU ve servis keşfi başlatılıyor...")
                    try {
                        g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                    } catch (_: Exception) {}
                    try {
                        if (!g.requestMtu(512)) {
                            g.discoverServices()
                        }
                    } catch (_: Exception) {
                        g.discoverServices()
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    log("GATT bağlantısı kesildi (status=$status)")
                    val wasConnecting = connecting
                    connected = false
                    cmdChar = null
                    notifyChar = null
                    dataChar = null
                    bleWriteChar = null
                    pendingWriteFuture?.complete(BluetoothGatt.GATT_FAILURE)
                    pendingDescriptorFuture?.complete(BluetoothGatt.GATT_FAILURE)
                    activeNotifyPrintLatch?.complete("DISCONNECTED")
                    if (!future.isDone) {
                        future.complete(false)
                    } else if (!wasConnecting) {
                        notifyStatus("Bağlantı kesildi")
                    }
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) {
                    currentMtu = mtu
                    log("MTU güncellendi: $mtu")
                }
                try {
                    g.discoverServices()
                } catch (_: Exception) {
                    if (!future.isDone) future.complete(false)
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    log("Servis keşfi hatası: $status")
                    if (!future.isDone) future.complete(false)
                    return
                }

                // 1) Öncelik: MXW01 servisi (AE30 / AE01 / AE02 / AE03)
                val mxwService = g.getService(MXW_SERVICE_UUID)
                if (mxwService != null) {
                    val charSummary = mxwService.characteristics.orEmpty().joinToString(", ") { ch ->
                        val shortUuid = ch.uuid.toString().substring(4, 8).uppercase()
                        val props = ch.properties
                        val pList = buildList {
                            if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) add("W")
                            if ((props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) add("WNR")
                            if ((props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) add("N")
                            if ((props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) add("I")
                            if ((props and BluetoothGattCharacteristic.PROPERTY_READ) != 0) add("R")
                        }.joinToString("+")
                        "$shortUuid($pList)"
                    }
                    log("MXW01 AE30 karakteristikleri: $charSummary")

                    val cmd = mxwService.getCharacteristic(MXW_CMD_CHAR_UUID)
                    val data = mxwService.getCharacteristic(MXW_DATA_CHAR_UUID)
                    val notify = mxwService.getCharacteristic(MXW_NOTIFY_CHAR_UUID)
                    if (cmd != null && data != null) {
                        cmdChar = cmd
                        notifyChar = notify
                        dataChar = data
                        activeProtocol = "mxw01"
                        if (notify != null && enableMxwNotifications(g, notify)) {
                            // Descriptor write tamamlanınca veya 900ms güvenlik zaman aşımında bağlantıyı tamamla
                            mainHandler.postDelayed({
                                if (!future.isDone) future.complete(true)
                            }, 900)
                        } else {
                            log("MXW01 BLE servisi hazır (AE30/AE01/AE03, AE02 notify yok)")
                            if (!future.isDone) future.complete(true)
                        }
                        return
                    }
                }

                // 2) Bilinen BLE ESC/POS servisleri veya yazılabilir karakteristik arama
                for (svcUuid in GENERIC_BLE_SERVICES) {
                    val svc = g.getService(svcUuid) ?: continue
                    val writable = svc.characteristics?.firstOrNull { isWritableChar(it) }
                    if (writable != null) {
                        bleWriteChar = writable
                        activeProtocol = "ble_escpos"
                        log("ESC/POS BLE servisi bulundu (${svc.uuid})")
                        if (!future.isDone) future.complete(true)
                        return
                    }
                }

                // 3) Herhangi bir non-standard yazılabilir servis (son çare)
                for (svc in g.services.orEmpty()) {
                    val u = svc.uuid.toString().lowercase()
                    if (u.startsWith("00001800") || u.startsWith("00001801") || u.startsWith("0000180a")) continue
                    val writable = svc.characteristics?.firstOrNull { isWritableChar(it) }
                    if (writable != null) {
                        bleWriteChar = writable
                        activeProtocol = "ble_escpos"
                        log("Genel BLE yazıcı servisi bulundu (${svc.uuid})")
                        if (!future.isDone) future.complete(true)
                        return
                    }
                }

                log("Yazdırılabilir BLE servisi bulunamadı")
                if (!future.isDone) future.complete(false)
            }

            override fun onDescriptorWrite(
                g: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                pendingDescriptorFuture?.complete(status)
                if (descriptor.characteristic?.uuid == MXW_NOTIFY_CHAR_UUID) {
                    log("MXW01 AE02 bildirim kanalı aktif (status=$status)")
                    if (!future.isDone) future.complete(true)
                }
            }

            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                handleMxwNotify(characteristic.uuid, value)
            }

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                @Suppress("DEPRECATION")
                val value = characteristic.value ?: return
                handleMxwNotify(characteristic.uuid, value)
            }

            override fun onCharacteristicWrite(
                g: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                pendingWriteFuture?.complete(status)
            }
        }

        val newGatt = try {
            device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: Exception) {
            log("connectGatt hatası: ${e.message}")
            return false
        }

        gatt = newGatt
        if (newGatt == null) return false
        refreshDeviceCache(newGatt)

        return try {
            val ok = future.get(12, TimeUnit.SECONDS)
            if (!ok) closeGattInternal()
            ok
        } catch (e: Exception) {
            log("BLE bağlantı zaman aşımı")
            closeGattInternal()
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectSpp(device: BluetoothDevice): Boolean {
        closeSppInternal()
        try {
            bluetoothAdapter?.cancelDiscovery()
        } catch (_: Exception) {}

        val factories: List<Pair<String, () -> BluetoothSocket?>> = listOf(
            "RFCOMM Secure" to { device.createRfcommSocketToServiceRecord(SPP_UUID) },
            "RFCOMM Insecure" to { device.createInsecureRfcommSocketToServiceRecord(SPP_UUID) },
            "Reflection Port 1" to {
                @Suppress("UNCHECKED_CAST")
                val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                m.invoke(device, 1) as? BluetoothSocket
            },
            "Reflection Insecure Port 1" to {
                val m = device.javaClass.getMethod("createInsecureRfcommSocket", Int::class.javaPrimitiveType)
                m.invoke(device, 1) as? BluetoothSocket
            }
        )

        for ((label, creator) in factories) {
            var socket: BluetoothSocket? = null
            try {
                socket = creator() ?: continue
                socket.connect()
                sppSocket = socket
                sppOut = socket.outputStream
                activeProtocol = "spp_escpos"
                log("Classic SPP bağlandı ($label)")
                return true
            } catch (e: Exception) {
                log("SPP denemesi başarısız ($label): ${e.message}")
                try { socket?.close() } catch (_: Exception) {}
            }
        }
        return false
    }

    fun disconnect(silent: Boolean = false) {
        abortFlag.set(true)
        closeGattInternal()
        closeSppInternal()
        synchronized(stateLock) {
            connected = false
            connecting = false
            activeTransport = ""
            activeProtocol = ""
        }
        if (!silent) {
            log("Yazıcı bağlantısı kesildi")
            notifyStatus("Bağlı değil")
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableMxwNotifications(g: BluetoothGatt, ch: BluetoothGattCharacteristic): Boolean {
        if (!hasConnectPermission()) return false
        return try {
            g.setCharacteristicNotification(ch, true)
            val cccd = ch.getDescriptor(CCCD_UUID) ?: return false
            val value = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 &&
                (ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0
            ) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, value) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                cccd.value = value
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
        } catch (e: Exception) {
            log("AE02 bildirim açma hatası: ${e.message}")
            false
        }
    }

    private fun handleMxwNotify(uuid: UUID, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        val hex = bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }
        lastNotifyHex = hex
        lastNotifyAt = System.currentTimeMillis()
        log("MXW01 bildirimi (${uuid.toString().substring(4, 8).uppercase()}): $hex")

        // MXW01 çerçeve formatı: 22 21 <CMD> <LEN> ...
        if (bytes.size >= 4 && (bytes[0].toInt() and 0xFF) == 0x22 && (bytes[1].toInt() and 0xFF) == 0x21) {
            val cmd = bytes[2].toInt() and 0xFF
            when (cmd) {
                0xAA -> {
                    // Yazdırma tamamlandı bildirimi
                    printerPausedOrHot = false
                    activeNotifyPrintLatch?.complete("AA:$hex")
                }
                0xAE -> {
                    // Termal/Kağıt/Hata uyarısı: 0x00 normal, != 0x00 meşgul veya sıcak
                    val code = bytes.getOrNull(6)?.toInt()?.and(0xFF) ?: 0
                    printerPausedOrHot = code != 0
                }
                0xA8 -> {
                    // Durum sorgusu yanıtı (2221A8...) -> yazıcı boşta ise tamamlanma beklemesini çöz
                    val statusByte = bytes.getOrNull(6)?.toInt()?.and(0xFF) ?: 0
                    val subFlag = bytes.getOrNull(7)?.toInt()?.and(0xFF) ?: 0
                    if (statusByte == 0 && subFlag == 0) {
                        printerPausedOrHot = false
                        activeNotifyPrintLatch?.complete("A8:$hex")
                    }
                }
            }
        } else if ((bytes[0].toInt() and 0xFF) == 0xAA) {
            printerPausedOrHot = false
            activeNotifyPrintLatch?.complete("AA_SHORT:$hex")
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeGattInternal() {
        val g = gatt
        gatt = null
        cmdChar = null
        notifyChar = null
        dataChar = null
        bleWriteChar = null
        pendingWriteFuture?.complete(BluetoothGatt.GATT_FAILURE)
        pendingDescriptorFuture?.complete(BluetoothGatt.GATT_FAILURE)
        activeNotifyPrintLatch?.complete("CLOSED")
        pendingConnectFuture?.complete(false)
        if (g != null) {
            try { g.disconnect() } catch (_: Exception) {}
            try { g.close() } catch (_: Exception) {}
        }
    }

    private fun closeSppInternal() {
        try { sppOut?.close() } catch (_: Exception) {}
        try { sppSocket?.close() } catch (_: Exception) {}
        sppOut = null
        sppSocket = null
    }

    private fun refreshDeviceCache(g: BluetoothGatt) {
        try {
            val method = g.javaClass.getMethod("refresh")
            method.invoke(g)
        } catch (_: Exception) {}
    }

    private fun isWritableChar(c: BluetoothGattCharacteristic): Boolean {
        val p = c.properties
        return (p and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0 ||
            (p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
    }

    // ==================== YAZDIRMA ====================

    /**
     * Base64 PNG/JPEG verisini alır, seçilen kağıt genişliğine ölçekler,
     * eşik/dithering uygular ve aktif yazıcı protokolüne gönderir.
     */
    fun printBase64Image(
        base64Data: String,
        settings: PrinterSettings,
        title: String = "Fiş",
        copies: Int = settings.defaultCopies,
        ditherOverride: String? = null
    ): Pair<Boolean, String> {
        val bitmap = decodeBase64Bitmap(base64Data)
            ?: return Pair(false, "Görüntü verisi çözümlenemedi")
        val effSettings = if (!ditherOverride.isNullOrBlank()) {
            settings.copy(ditherMode = ditherOverride)
        } else {
            settings
        }
        return try {
            printBitmap(bitmap, effSettings, title, copies)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    fun printBitmap(
        source: Bitmap,
        settings: PrinterSettings,
        title: String = "Fiş",
        copies: Int = 1
    ): Pair<Boolean, String> {
        if (!isConnected()) {
            // Kayıtlı cihaza otomatik yeniden bağlanmayı dene
            if (settings.address.isNotBlank()) {
                log("Yazıcı bağlı değil, yeniden bağlanılıyor: ${settings.name} (${settings.address})")
                val reconnected = connect(settings.address, settings.name, settings.transport)
                if (!reconnected) {
                    return Pair(false, "Yazıcıya bağlanılamadı")
                }
            } else {
                return Pair(false, "Önce ayarlardan bir yazıcı seçin ve bağlanın")
            }
        }

        val targetWidth = settings.paperWidthPx()
        val scaled = scaleToWidthOnWhite(source, targetWidth)
        val totalCopies = copies.coerceIn(1, 5)

        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = try {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchMic:PrinterJob")?.apply {
                acquire(360_000L)
            }
        } catch (_: Exception) { null }

        return try {
            abortFlag.set(false)
            for (copyIdx in 1..totalCopies) {
                if (abortFlag.get()) return Pair(false, "Yazdırma iptal edildi")
                val copyLabel = if (totalCopies > 1) "$title ($copyIdx/$totalCopies)" else title
                val ok = when (activeProtocol) {
                    "mxw01" -> printBitmapMxw01(scaled, settings, copyLabel)
                    "ble_escpos" -> printBitmapBleEscPos(scaled, settings, copyLabel)
                    "spp_escpos" -> printBitmapSppEscPos(scaled, settings, copyLabel)
                    else -> Pair(false, "Bilinmeyen yazıcı protokolü")
                }
                if (!ok.first) return ok
                if (copyIdx < totalCopies) {
                    Thread.sleep(500)
                }
            }
            listener?.onProgress(100, scaled.height, scaled.height, title)
            Pair(true, "$title yazdırıldı")
        } catch (e: Exception) {
            log("Yazdırma istisnası: ${e.message}")
            Pair(false, e.message ?: "Yazdırma hatası")
        } finally {
            if (scaled != source && !scaled.isRecycled) scaled.recycle()
            try { if (wakeLock?.isHeld == true) wakeLock.release() } catch (_: Exception) {}
        }
    }

    fun printTestPage(settings: PrinterSettings, customShopName: String = "MANAV"): Pair<Boolean, String> {
        val width = settings.paperWidthPx()
        val height = 430
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)

        val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        val boldTitle = Paint(black).apply {
            textSize = if (width >= 576) 38f else 30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val body = Paint(black).apply {
            textSize = if (width >= 576) 24f else 19f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }
        val bodyBold = Paint(body).apply {
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }

        val cx = width / 2f
        var y = 44f
        canvas.drawText("$customShopName TERMAL YAZICI", cx, y, boldTitle)
        y += 30f
        canvas.drawText("BAĞLANTI TEST FİŞİ", cx, y, bodyBold.apply { textAlign = Paint.Align.CENTER })
        bodyBold.textAlign = Paint.Align.LEFT
        y += 18f
        canvas.drawLine(8f, y, (width - 8).toFloat(), y, black.apply { strokeWidth = 3f })
        y += 32f

        val lines = listOf(
            "Yazıcı  : ${activeName.ifBlank { settings.name.ifBlank { "Bağlı" } }}",
            "Protokol: $activeProtocol ($activeTransport)",
            "Kağıt   : ${settings.paperWidth}mm (${width}px)",
            "Koyuluk : %${settings.intensity} | Mod: ${settings.ditherMode}",
            "Türkçe  : ğüşiöç ĞÜŞİÖÇ",
            "Rakamlar: 0123456789 kg ad kl",
            "Durum   : HAZIR - ARKA PLAN AKTİF"
        )
        for (line in lines) {
            canvas.drawText(line, 10f, y, body)
            y += 28f
        }
        y += 12f
        canvas.drawLine(8f, y, (width - 8).toFloat(), y, black.apply { strokeWidth = 2f })
        y += 32f

        // Kontrast test blokları
        val blockW = (width - 40) / 4f
        for (i in 0..3) {
            val shade = Paint().apply {
                color = when (i) {
                    0 -> Color.BLACK
                    1 -> Color.DKGRAY
                    2 -> Color.GRAY
                    else -> Color.BLACK
                }
            }
            val left = 20f + i * blockW
            canvas.drawRect(left, y, left + blockW - 8f, y + 36f, shade)
        }
        y += 66f
        canvas.drawText("Asel Sesli Asistan ile hazır!", cx, y, bodyBold.apply { textAlign = Paint.Align.CENTER })

        return try {
            printBitmap(bmp, settings, "Test Fişi", 1)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    // ==================== MXW01 BLE PROTOKOLÜ ====================

    private fun sleepInterruptible(ms: Long): Boolean {
        if (ms <= 0L) return !abortFlag.get()
        val deadline = System.currentTimeMillis() + ms
        while (true) {
            if (abortFlag.get() || !isConnected()) return false
            val rem = deadline - System.currentTimeMillis()
            if (rem <= 0L) return true
            Thread.sleep(minOf(rem, 40L))
        }
    }

    private fun printBitmapMxw01(bmp: Bitmap, settings: PrinterSettings, title: String): Pair<Boolean, String> {
        val cmd = cmdChar ?: return Pair(false, "MXW01 komut karakteristiği yok")
        val data = dataChar ?: return Pair(false, "MXW01 veri karakteristiği yok")

        val width = bmp.width
        val height = bmp.height
        val bytesPerRow = (width + 7) / 8
        val monoBytes = convertBitmapToMonoBytes(bmp, settings.ditherMode, lsbFirst = true, contrast = settings.contrast)
        val totalDots = (width * height).coerceAtLeast(1)

        // Satır bazlı siyah yoğunluğu önbelleği + toplam ortalama yoğunluk
        val rowDensities = FloatArray(height)
        var totalDarkBits = 0L
        for (r in 0 until height) {
            val base = r * bytesPerRow
            var dark = 0
            for (b in 0 until bytesPerRow) {
                dark += Integer.bitCount(monoBytes[base + b].toInt() and 0xFF)
            }
            rowDensities[r] = dark.toFloat() / (bytesPerRow * 8f)
            totalDarkBits += dark.toLong()
        }
        val avgJobDensity = totalDarkBits.toFloat() / totalDots.toFloat()

        log(
            "MXW01 yazdırma başlıyor: ${width}x$height, $bytesPerRow B/satır, " +
                "ortYoğ=${(avgJobDensity * 100).toInt()}%, mode=${settings.paperMode}, " +
                "dither=${settings.ditherMode}, mtu=$currentMtu, notify=${notifyChar != null}"
        )

        printerPausedOrHot = false
        val startMs = System.currentTimeMillis()

        // 1) Hazırlık komutları
        if (!sendMxwCommand(cmd, MXW_CMD_RESET, 180)) return Pair(false, "Reset komutu başarısız")
        if (!sendMxwCommand(cmd, MXW_CMD_PREPARE, 180)) return Pair(false, "Hazırlık komutu başarısız")
        if (!sendMxwCommand(cmd, MXW_CMD_INIT, 180)) return Pair(false, "Başlatma komutu başarısız")

        // 2) Koyuluk / ısı komutu
        val hexIntensity = settings.intensity.coerceIn(40, 120).toString(16).padStart(2, '0').uppercase()
        val intensityCmd = "2221A9000400000230${hexIntensity}0000"
        sendMxwCommand(cmd, intensityCmd, 110)

        // 3) Fiziksel termal yakma hızına senkron chunk + satır akışı:
        //    MXW01 SRAM RX FIFO ~4-16 KB tutar. 20 satırlık (960 B) bloklar + gerçek termal
        //    yoğunluk beklemesi sayesinde tampon ASLA taşmaz; 9:16 fotoğrafta yarıda kesilmez.
        val payloadLimit = (currentMtu - 3).coerceAtLeast(20)
        val allowSparseBatch = payloadLimit >= bytesPerRow * 2 &&
            settings.rowDelayMs <= 7 &&
            height <= 260 &&
            avgJobDensity <= 0.16f
        val baseRowDelay = settings.rowDelayMs.toLong().coerceAtLeast(8L)
        val intensityFactor = 0.90f + ((settings.intensity.coerceIn(40, 120) - 65).coerceAtLeast(0) / 100f) * 0.45f
        val chunkRows = 20

        var chunkDarkSum = 0f
        var chunkRowCounter = 0
        var denseCumulative = 0
        var rowIndex = 0

        while (rowIndex < height) {
            if (abortFlag.get()) {
                sendMxwCommand(cmd, MXW_CMD_RESET, 100)
                return Pair(false, "Yazdırma iptal edildi")
            }
            if (!isConnected()) {
                return Pair(false, "Yazdırma sırasında bağlantı kesildi")
            }

            // AE02 üzerinden kafa sıcak/meşgul bildirimi geldiyse soğuma için bekle
            if (printerPausedOrHot) {
                log("MXW01 AE02 meşgul/sıcak sinyali — kısa soğuma bekleniyor")
                val waitEnd = System.currentTimeMillis() + 2500L
                while (printerPausedOrHot && System.currentTimeMillis() < waitEnd) {
                    if (!sleepInterruptible(80L)) {
                        sendMxwCommand(cmd, MXW_CMD_RESET, 100)
                        return Pair(false, "Yazdırma iptal edildi")
                    }
                }
                printerPausedOrHot = false
            }

            if (allowSparseBatch) {
                val maxRowsInChunk = (payloadLimit / bytesPerRow).coerceIn(1, 3).coerceAtMost(height - rowIndex)
                val chunk = ByteArray(maxRowsInChunk * bytesPerRow)
                System.arraycopy(monoBytes, rowIndex * bytesPerRow, chunk, 0, chunk.size)
                if (!writeBleBytes(data, chunk, preferNoResponse = true)) {
                    return Pair(false, "Veri gönderimi başarısız (satır $rowIndex)")
                }
                rowIndex += maxRowsInChunk
                if (!sleepInterruptible(baseRowDelay)) {
                    sendMxwCommand(cmd, MXW_CMD_RESET, 100)
                    return Pair(false, "Yazdırma iptal edildi")
                }
            } else {
                val rowBytes = ByteArray(bytesPerRow)
                System.arraycopy(monoBytes, rowIndex * bytesPerRow, rowBytes, 0, bytesPerRow)
                val sentOk = if (payloadLimit >= bytesPerRow) {
                    writeBleBytes(data, rowBytes, preferNoResponse = true)
                } else {
                    writeBleChunks(data, rowBytes, payloadLimit, preferNoResponse = true)
                }
                if (!sentOk) {
                    return Pair(false, "Satır verisi gönderilemedi ($rowIndex/$height)")
                }

                val density = rowDensities[rowIndex]
                val rowWaitMs = when {
                    density <= 0.001f -> 6L
                    density <= 0.14f -> maxOf(baseRowDelay, 12L)
                    density <= 0.28f -> maxOf(baseRowDelay + 14L, (28f * intensityFactor).toLong())
                    density <= 0.48f -> maxOf(baseRowDelay + 26L, (42f * intensityFactor).toLong())
                    else -> maxOf(baseRowDelay + 36L, (54f * intensityFactor).toLong())
                }
                if (!sleepInterruptible(rowWaitMs)) {
                    sendMxwCommand(cmd, MXW_CMD_RESET, 100)
                    return Pair(false, "Yazdırma iptal edildi")
                }

                chunkDarkSum += density
                chunkRowCounter++
                if (density > 0.22f) denseCumulative++
                rowIndex++

                // Her 20 satırda (960 byte) MXW01 FIFO + step motorunu boşaltma molası
                if (rowIndex < height && chunkRowCounter >= chunkRows) {
                    val chunkAvg = chunkDarkSum / chunkRowCounter.toFloat()
                    val drainPauseMs = when {
                        chunkAvg > 0.30f -> 400L
                        chunkAvg > 0.14f -> 240L
                        chunkAvg > 0.02f -> 45L
                        else -> 15L
                    }
                    chunkDarkSum = 0f
                    chunkRowCounter = 0
                    if (!sleepInterruptible(drainPauseMs)) {
                        sendMxwCommand(cmd, MXW_CMD_RESET, 100)
                        return Pair(false, "Yazdırma iptal edildi")
                    }
                    if (denseCumulative >= 160) {
                        denseCumulative = 0
                        log("MXW01 kafa soğutma & FIFO dengeleme ($rowIndex/$height satır)")
                        if (!sleepInterruptible(650L)) {
                            sendMxwCommand(cmd, MXW_CMD_RESET, 100)
                            return Pair(false, "Yazdırma iptal edildi")
                        }
                    }
                }
            }

            if (rowIndex % 20 == 0 || rowIndex >= height) {
                val pct = ((rowIndex * 98f) / height).toInt().coerceIn(0, 98)
                listener?.onProgress(pct, rowIndex, height, title)
            }
        }

        // 4) Kuyrukta kalan fiziksel yazdırma tamamlanmadan MXW_CMD_END (AD) ve bip gönderme!
        val latch = CompletableFuture<String>()
        activeNotifyPrintLatch = latch

        val tailDrainMs = when {
            height > 420 || avgJobDensity > 0.25f -> 1500L
            height > 200 -> 850L
            else -> 450L
        }
        if (!sleepInterruptible(tailDrainMs)) {
            activeNotifyPrintLatch = null
            sendMxwCommand(cmd, MXW_CMD_RESET, 100)
            return Pair(false, "Yazdırma iptal edildi")
        }

        if (notifyChar != null && !latch.isDone) {
            sendMxwCommand(cmd, MXW_CMD_STATUS, 120)
            try {
                val maxWaitMs = if (height > 420 || avgJobDensity > 0.25f) 2400L else 900L
                val notifyReason = latch.get(maxWaitMs, TimeUnit.MILLISECONDS)
                log("MXW01 fiziksel tamamlanma sinyali: $notifyReason")
            } catch (_: Exception) {
                // Bazı MXW01 klonları A8'e sessiz kalabilir; fiziksel süre beklemesi zaten uygulandı
            }
        }
        activeNotifyPrintLatch = null

        sendMxwCommand(cmd, MXW_CMD_END, 220)
        val extraLabelFeed = if (settings.paperMode == "label") ((settings.labelGapMm + 1) / 2).coerceIn(1, 6) else 0
        val extraTearFeed = if (settings.cutPaper) 2 else 0
        val feedRepeats = (settings.autoFeedLines + extraLabelFeed + extraTearFeed).coerceIn(0, 10)
        for (i in 0 until feedRepeats) {
            sendMxwCommand(cmd, MXW_CMD_FEED, 95)
        }
        if (settings.beep) sendMxwCommand(cmd, MXW_CMD_BEEP, 80)
        if (settings.cutPaper) sendMxwCommand(cmd, MXW_CMD_CUT, 120)
        Thread.sleep(240)

        val elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0
        val msPerRow = if (height > 0) (System.currentTimeMillis() - startMs) / height else 0L
        log(
            "MXW01 yazdırma tamamlandı: $title ($height satır, ${String.format("%.1f", elapsedSec)}sn, ort ${msPerRow}ms/satır)"
        )
        return Pair(true, "Yazdırıldı")
    }

    private fun sendMxwCommand(cmd: BluetoothGattCharacteristic, hex: String, delayMs: Long): Boolean {
        val bytes = hexToBytes(hex)
        val ok = writeBleBytes(cmd, bytes, preferNoResponse = true)
        if (ok && delayMs > 0) Thread.sleep(delayMs)
        return ok
    }

    // ==================== STANDART ESC/POS BLE & SPP ====================

    private fun printBitmapBleEscPos(bmp: Bitmap, settings: PrinterSettings, title: String): Pair<Boolean, String> {
        val ch = bleWriteChar ?: return Pair(false, "BLE yazıcı karakteristiği bulunamadı")
        val payloadLimit = (currentMtu - 3).coerceAtLeast(20)
        val packets = buildEscPosRasterPackets(bmp, settings)
        val total = packets.size
        var sent = 0

        for (pkt in packets) {
            if (abortFlag.get()) return Pair(false, "Yazdırma iptal edildi")
            if (!writeBleChunks(ch, pkt, payloadLimit, preferNoResponse = true)) {
                return Pair(false, "ESC/POS BLE veri hatası")
            }
            sent++
            if (sent % 10 == 0 || sent == total) {
                val pct = ((sent * 100f) / total).toInt().coerceIn(0, 99)
                listener?.onProgress(pct, sent, total, title)
            }
            Thread.sleep(settings.rowDelayMs.toLong().coerceAtLeast(6))
        }
        return Pair(true, "Yazdırıldı")
    }

    private fun printBitmapSppEscPos(bmp: Bitmap, settings: PrinterSettings, title: String): Pair<Boolean, String> {
        val out = sppOut ?: return Pair(false, "SPP çıkış akışı açık değil")
        val packets = buildEscPosRasterPackets(bmp, settings)
        val total = packets.size
        var sent = 0
        return try {
            for (pkt in packets) {
                if (abortFlag.get()) return Pair(false, "Yazdırma iptal edildi")
                out.write(pkt)
                out.flush()
                sent++
                if (sent % 8 == 0 || sent == total) {
                    val pct = ((sent * 100f) / total).toInt().coerceIn(0, 99)
                    listener?.onProgress(pct, sent, total, title)
                }
                Thread.sleep(12)
            }
            Pair(true, "Yazdırıldı")
        } catch (e: Exception) {
            log("SPP yazma hatası: ${e.message}")
            disconnect(silent = true)
            Pair(false, "SPP bağlantı hatası: ${e.message}")
        }
    }

    /**
     * Büyük resimleri printer RAM buffer taşmasını önlemek için şeritler halinde GS v 0 olarak paketler.
     */
    private fun buildEscPosRasterPackets(bmp: Bitmap, settings: PrinterSettings): List<ByteArray> {
        val packets = mutableListOf<ByteArray>()
        val width = bmp.width
        val height = bmp.height
        val bytesPerRow = (width + 7) / 8
        val mono = convertBitmapToMonoBytes(bmp, settings.ditherMode, lsbFirst = false, contrast = settings.contrast)

        // ESC @ (Init)
        packets.add(byteArrayOf(0x1B, 0x40))

        // 24 veya 32 satırlık şeritler (termal yazıcı tamponunu boğmaz)
        val stripRows = 24
        var y = 0
        while (y < height) {
            val h = minOf(stripRows, height - y)
            val dataLen = h * bytesPerRow
            val header = byteArrayOf(
                0x1D, 0x76, 0x30, 0x00,
                (bytesPerRow and 0xFF).toByte(),
                ((bytesPerRow shr 8) and 0xFF).toByte(),
                (h and 0xFF).toByte(),
                ((h shr 8) and 0xFF).toByte()
            )
            val pkt = ByteArray(header.size + dataLen)
            System.arraycopy(header, 0, pkt, 0, header.size)
            System.arraycopy(mono, y * bytesPerRow, pkt, header.size, dataLen)
            packets.add(pkt)
            y += h
        }

        // Kağıt ilerletme + Yapışkanlı etiket boşluk beslemesi + Opsiyonel Buzzer/Kesim
        val feedCount = (settings.autoFeedLines + if (settings.cutPaper) 2 else 0).coerceIn(1, 10).toByte()
        packets.add(byteArrayOf(0x1B, 0x64, feedCount))
        if (settings.paperMode == "label") {
            val dotFeed = (settings.labelGapMm * 8).coerceIn(8, 160).toByte()
            packets.add(byteArrayOf(0x1B, 0x4A, dotFeed))
        }
        if (settings.beep) {
            packets.add(byteArrayOf(0x1B, 0x42, 0x02, 0x02))
        }
        if (settings.cutPaper) {
            packets.add(byteArrayOf(0x1D, 0x56, 0x42, 0x00))
        }
        return packets
    }

    // ==================== BLE YAZMA YARDIMCILARI ====================

    private fun writeBleChunks(
        ch: BluetoothGattCharacteristic,
        bytes: ByteArray,
        chunkSize: Int,
        preferNoResponse: Boolean
    ): Boolean {
        var offset = 0
        while (offset < bytes.size) {
            val len = minOf(chunkSize, bytes.size - offset)
            val slice = bytes.copyOfRange(offset, offset + len)
            if (!writeBleBytes(ch, slice, preferNoResponse)) return false
            offset += len
        }
        return true
    }

    @SuppressLint("MissingPermission")
    private fun writeBleBytes(
        ch: BluetoothGattCharacteristic,
        bytes: ByteArray,
        preferNoResponse: Boolean
    ): Boolean {
        val g = gatt ?: return false
        if (!hasConnectPermission()) return false

        val canNoResp = (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val canWithResp = (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val writeType = when {
            preferNoResponse && canNoResp -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            canWithResp -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }

        for (retry in 0..4) {
            if (!isConnected()) return false
            val future = CompletableFuture<Int>()
            pendingWriteFuture = future

            val started = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val code = g.writeCharacteristic(ch, bytes, writeType)
                    code == android.bluetooth.BluetoothStatusCodes.SUCCESS
                } else {
                    @Suppress("DEPRECATION")
                    ch.writeType = writeType
                    @Suppress("DEPRECATION")
                    ch.value = bytes
                    @Suppress("DEPRECATION")
                    g.writeCharacteristic(ch)
                }
            } catch (e: Exception) {
                log("writeCharacteristic exception: ${e.message}")
                false
            }

            if (started) {
                val status = try {
                    future.get(2000, TimeUnit.MILLISECONDS)
                } catch (_: Exception) {
                    // Bazı telefonlarda WRITE_TYPE_NO_RESPONSE callback geç veya hiç gelmeyebilir; küçük bekleme yeterli
                    if (writeType == BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) {
                        BluetoothGatt.GATT_SUCCESS
                    } else {
                        BluetoothGatt.GATT_FAILURE
                    }
                }
                if (status == BluetoothGatt.GATT_SUCCESS) return true
            }
            Thread.sleep(40L * (retry + 1))
        }
        return false
    }

    // ==================== GÖRÜNTÜ İŞLEME ====================

    private fun decodeBase64Bitmap(raw: String): Bitmap? {
        return try {
            val clean = if (raw.contains(",")) raw.substringAfter(",") else raw
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) {
            log("Base64 decode hatası: ${e.message}")
            null
        }
    }

    private fun scaleToWidthOnWhite(src: Bitmap, targetWidth: Int): Bitmap {
        val ratio = targetWidth.toFloat() / src.width.toFloat()
        val targetHeight = (src.height * ratio).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val scaled = if (src.width == targetWidth && src.height == targetHeight) {
            src
        } else {
            Bitmap.createScaledBitmap(src, targetWidth, targetHeight, true)
        }
        canvas.drawBitmap(scaled, 0f, 0f, null)
        if (scaled != src && scaled != out) scaled.recycle()
        return out
    }

    private fun convertBitmapToMonoBytes(
        bmp: Bitmap,
        ditherMode: String,
        lsbFirst: Boolean,
        contrast: Int = 12
    ): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val bytesPerRow = (w + 7) / 8
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        val contrastFactor = (1.0f + contrast / 45.0f).coerceIn(0.45f, 2.1f)
        val lum = FloatArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val rawLum = 0.299f * r + 0.587f * g + 0.114f * b
            lum[i] = ((rawLum - 128f) * contrastFactor + 128f).coerceIn(0f, 255f)
        }

        val out = ByteArray(bytesPerRow * h)

        if (ditherMode == "atkinson") {
            // Atkinson dithering: fotoğraflar ve meyve/sebze görselleri için yüksek kontrastlı temiz detay
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val idx = y * w + x
                    val oldVal = lum[idx]
                    val newVal = if (oldVal < 128f) 0f else 255f
                    val err = (oldVal - newVal) / 8f

                    if (x + 1 < w) lum[idx + 1] += err
                    if (x + 2 < w) lum[idx + 2] += err
                    if (y + 1 < h) {
                        val r1 = (y + 1) * w
                        if (x - 1 >= 0) lum[r1 + x - 1] += err
                        lum[r1 + x] += err
                        if (x + 1 < w) lum[r1 + x + 1] += err
                    }
                    if (y + 2 < h) {
                        lum[(y + 2) * w + x] += err
                    }

                    if (newVal == 0f) {
                        val bIdx = y * bytesPerRow + (x / 8)
                        val bit = if (lsbFirst) (1 shl (x % 8)) else (0x80 ushr (x % 8))
                        out[bIdx] = (out[bIdx].toInt() or bit).toByte()
                    }
                }
            }
        } else if (ditherMode == "dither") {
            // Floyd-Steinberg dithering: yumuşak fotoğraf tonlaması
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val idx = y * w + x
                    val oldVal = lum[idx]
                    val newVal = if (oldVal < 128f) 0f else 255f
                    val err = oldVal - newVal

                    if (x + 1 < w) lum[idx + 1] += err * (7f / 16f)
                    if (y + 1 < h) {
                        val nextRow = (y + 1) * w
                        if (x - 1 >= 0) lum[nextRow + x - 1] += err * (3f / 16f)
                        lum[nextRow + x] += err * (5f / 16f)
                        if (x + 1 < w) lum[nextRow + x + 1] += err * (1f / 16f)
                    }

                    if (newVal == 0f) {
                        val bIdx = y * bytesPerRow + (x / 8)
                        val bit = if (lsbFirst) (1 shl (x % 8)) else (0x80 ushr (x % 8))
                        out[bIdx] = (out[bIdx].toInt() or bit).toByte()
                    }
                }
            }
        } else {
            // Threshold modu: QR, barkod ve net siyah metinler için keskin siyah/beyaz
            val cutoff = (162f - contrast * 0.5f).coerceIn(115f, 200f)
            for (y in 0 until h) {
                for (x in 0 until w) {
                    if (lum[y * w + x] < cutoff) {
                        val bIdx = y * bytesPerRow + (x / 8)
                        val bit = if (lsbFirst) (1 shl (x % 8)) else (0x80 ushr (x % 8))
                        out[bIdx] = (out[bIdx].toInt() or bit).toByte()
                    }
                }
            }
        }
        return out
    }

    /**
     * Düz metin veya özet yazdırma desteği (Sesli asistan veya hızlı fişler için)
     */
    fun renderTextToBitmap(text: String, paperWidth: Int): Bitmap {
        val width = if (paperWidth >= 72) 576 else 384
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = if (width >= 576) 24f else 20f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }
        val wrapped = mutableListOf<String>()
        val maxChars = if (width >= 576) 38 else 28
        for (rawLine in text.split("\n")) {
            var line = rawLine
            if (line.length <= maxChars) {
                wrapped.add(line)
            } else {
                while (line.length > maxChars) {
                    val splitAt = line.lastIndexOf(' ', maxChars).let { if (it > 4) it else maxChars }
                    wrapped.add(line.substring(0, splitAt).trimEnd())
                    line = line.substring(splitAt).trimStart()
                }
                if (line.isNotEmpty()) wrapped.add(line)
            }
        }
        val lineH = (paint.textSize * 1.4f).toInt()
        val height = (wrapped.size * lineH + 48).coerceAtLeast(120)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        var y = 32f
        for (l in wrapped) {
            canvas.drawText(l, 10f, y, paint)
            y += lineH
        }
        return bmp
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = hex.replace(" ", "")
        val out = ByteArray(clean.length / 2)
        for (i in out.indices) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(d: BluetoothDevice): String {
        return try {
            if (hasConnectPermission()) d.name ?: "" else ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun isLikelyPrinterName(name: String): Boolean {
        if (name.isBlank()) return false
        val upper = name.uppercase()
        return PRINTER_NAME_HINTS.any { upper.contains(it) }
    }
}
