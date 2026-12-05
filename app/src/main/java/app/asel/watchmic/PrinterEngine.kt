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
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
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
            UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("0000fee7-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("000018f0-0000-1000-8000-00805f9b34fb"),
            UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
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
            "GOOJPRT", "PERIPAGE", "PAPERANG", "CAT", "THERMAL", "58MM", "80MM", "PT-", "YAZICI",
            "RONGTA", "SUNMI", "HPRT", "UROVO", "SEWOO", "CITIZEN", "TSC", "ZEBRA",
            "GODEX", "ARGOX", "SNBC", "POSBANK", "SAM4S", "CUSTOM", "NIIMBOT", "PHOMEMO",
            "HP", "CANON", "BROTHER", "KYOCERA", "LEXMARK", "XEROX", "RICOH", "PANTUM"
        )
    }

    data class PrinterSettings(
        val address: String = "",
        val name: String = "",
        val transport: String = "auto", // "auto" | "ble" | "spp" | "wifi"
        val paperWidth: Int = 58,       // 58 -> 384px, 80 -> 576px
        val paperMode: String = "continuous", // "continuous" (sonsuz rulo) | "label" (yapışkanlı kesik etiket)
        val paperFormat: String = "auto",     // "auto" | "58mm" | "80mm" | "label" | "A5" | "A4"
        val labelHeightMm: Int = 30,    // yapışkanlı etiket yüksekliği (mm)
        val labelGapMm: Int = 4,        // kesik/boşluk beslemesi (mm)
        val intensity: Int = 98,        // 40..175 (MXW01 + ESC/POS kafa ısısı/koyuluk)
        val contrast: Int = 12,         // -40..40 keskinlik/kontrast ayarı
        val stickerBoost: Boolean = true, // Yapışkanlı kalın kağıtta otomatik yüksek ısı + yavaş akış
        val ditherMode: String = "threshold", // "threshold" | "dither" | "atkinson"
        val rowDelayMs: Int = 10,       // 4..35 ms
        val autoConnect: Boolean = true,
        val autoFeedLines: Int = 3,
        val cutPaper: Boolean = false,
        val beep: Boolean = false,
        val defaultCopies: Int = 1,
        val shopName: String = "",
        val shopPhone: String = "",
        val shopAddress: String = "",
        val receiptFooter: String = "",
        val showPrices: Boolean = false,
        val shopLogoBase64: String = "",
        val printerLang: String = "auto" // "auto" | "escpos" | "tspl" | "cpcl" | "zpl"
    ) {
        fun paperWidthPx(): Int = if (paperWidth >= 72) 576 else 384
        fun isStickerBoostActive(): Boolean = stickerBoost && paperMode == "label"
        fun effectiveIntensity(): Int = if (isStickerBoostActive()) {
            maxOf(intensity + 28, 138).coerceIn(40, 175)
        } else {
            intensity.coerceIn(40, 175)
        }

        fun toJson(): JSONObject = JSONObject().apply {
            put("address", address)
            put("name", name)
            put("transport", transport)
            put("paperWidth", paperWidth)
            put("paperMode", paperMode)
            put("paperFormat", paperFormat)
            put("labelHeightMm", labelHeightMm)
            put("labelGapMm", labelGapMm)
            put("intensity", intensity)
            put("contrast", contrast)
            put("stickerBoost", stickerBoost)
            put("ditherMode", ditherMode)
            put("rowDelayMs", rowDelayMs)
            put("autoConnect", autoConnect)
            put("autoFeedLines", autoFeedLines)
            put("cutPaper", cutPaper)
            put("beep", beep)
            put("defaultCopies", defaultCopies)
            put("shopName", shopName)
            put("shopPhone", shopPhone)
            put("shopAddress", shopAddress)
            put("receiptFooter", receiptFooter)
            put("showPrices", showPrices)
            put("shopLogoBase64", shopLogoBase64)
            put("printerLang", printerLang)
        }

        companion object {
            fun fromJson(json: JSONObject): PrinterSettings {
                val rawDither = json.optString("ditherMode", "threshold")
                val safeDither = when (rawDither) {
                    "dither", "atkinson" -> rawDither
                    else -> "threshold"
                }
                val rawFmt = json.optString("paperFormat", "auto")
                val safeFmt = if (rawFmt in listOf("auto", "58mm", "80mm", "label", "A5", "A4")) rawFmt else "auto"
                val rawLang = json.optString("printerLang", "auto").lowercase()
                val safeLang = if (rawLang in listOf("auto", "escpos", "tspl", "cpcl", "zpl")) rawLang else "auto"
                return PrinterSettings(
                    address = json.optString("address", ""),
                    name = json.optString("name", ""),
                    transport = json.optString("transport", "auto"),
                    paperWidth = json.optInt("paperWidth", 58).let { if (it >= 72) 80 else 58 },
                    paperMode = if (json.optString("paperMode", "continuous") == "label") "label" else "continuous",
                    paperFormat = safeFmt,
                    labelHeightMm = json.optInt("labelHeightMm", 30).coerceIn(20, 120),
                    labelGapMm = json.optInt("labelGapMm", 4).coerceIn(0, 16),
                    intensity = json.optInt("intensity", 98).coerceIn(40, 175),
                    contrast = json.optInt("contrast", 12).coerceIn(-40, 40),
                    stickerBoost = json.optBoolean("stickerBoost", true),
                    ditherMode = safeDither,
                    rowDelayMs = json.optInt("rowDelayMs", 10).coerceIn(3, 50),
                    autoConnect = json.optBoolean("autoConnect", true),
                    autoFeedLines = json.optInt("autoFeedLines", 3).coerceIn(0, 8),
                    cutPaper = json.optBoolean("cutPaper", false),
                    beep = json.optBoolean("beep", false),
                    defaultCopies = json.optInt("defaultCopies", 1).coerceIn(1, 5),
                    shopName = json.optString("shopName", "").take(64),
                    shopPhone = json.optString("shopPhone", "").take(32),
                    shopAddress = json.optString("shopAddress", "").take(96),
                    receiptFooter = json.optString("receiptFooter", "").take(96),
                    showPrices = json.optBoolean("showPrices", false),
                    shopLogoBase64 = json.optString("shopLogoBase64", ""),
                    printerLang = safeLang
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
    @Volatile private var activeTransport = "" // "ble" | "spp" | "wifi"
    @Volatile private var activeProtocol = ""  // "mxw01" | "ble_escpos" | "spp_escpos" | "wifi_escpos" | "ipp_pdf"

    // Canlı yazıcı telemetri durumu (Pil, Kağıt, Kapak, Sıcaklık)
    @Volatile var batteryPercent: Int? = null
    @Volatile var paperOk: Boolean = true
    @Volatile var coverOpen: Boolean = false
    @Volatile var overheated: Boolean = false

    // Wi-Fi / LAN TCP & IPP durumu
    @Volatile var activeWifiIp: String = ""
    @Volatile var activeWifiPort: Int = 9100
    private var tcpSocket: Socket? = null
    private var tcpOut: OutputStream? = null
    private val wifiScanning = AtomicBoolean(false)
    private var nsdManager: NsdManager? = null
    private val nsdListeners = mutableListOf<NsdManager.DiscoveryListener>()
    private var multicastLock: WifiManager.MulticastLock? = null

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

    // Doğrudan USB-OTG nesneleri
    private val usbManager: UsbManager? = context.getSystemService(Context.USB_SERVICE) as? UsbManager
    private var usbConnection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var usbOutEndpoint: UsbEndpoint? = null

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

    fun isConnected(): Boolean = connected && (
        (activeTransport == "ble" && gatt != null) ||
        (activeTransport == "spp" && sppSocket?.isConnected == true) ||
        (activeTransport == "wifi" && (activeProtocol == "ipp_pdf" || tcpSocket?.isConnected == true)) ||
        (activeTransport == "usb" && usbConnection != null && usbOutEndpoint != null)
    )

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
        put("batteryPercent", batteryPercent ?: JSONObject.NULL)
        put("paperOk", paperOk)
        put("coverOpen", coverOpen)
        put("overheated", overheated)
        put("wifiIp", activeWifiIp)
        put("wifiPort", activeWifiPort)
        put("localWifiIp", getLocalIpv4Address() ?: "")
        put("scanningWifi", wifiScanning.get())
    }

    fun abortCurrentPrint() {
        abortFlag.set(true)
        activeNotifyPrintLatch?.complete("ABORTED")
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
        stopWifiScan()
        if (isScanning.getAndSet(false)) {
            log("Tarama durduruldu (${discoveredMap.size} cihaz)")
            listener?.onScanResult(sortedScanList(), false)
        }
    }

    /**
     * Cihazın yerel Wi-Fi / LAN IPv4 adresini döndürür (internetsiz kapalı ağlarda çalışır).
     */
    fun getLocalIpv4Address(): String? {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val net = cm?.activeNetwork
            val lp: LinkProperties? = if (net != null) cm.getLinkProperties(net) else null
            lp?.linkAddresses?.forEach { la ->
                val addr = la.address
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    return addr.hostAddress
                }
            }
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) return a.hostAddress
                }
            }
        } catch (_: Exception) {}
        return null
    }

    /**
     * Wi-Fi / LAN Yazıcı Taraması (NsdManager mDNS + Kapalı Ağ /24 Alt Ağ Port 9100 & 631 Probe).
     * İnternet gerektirmeyen mağaza/depo ağlarında tüm termal & IPP A4/A5 yazıcıları bulur.
     */
    fun startWifiScan(): Boolean {
        stopWifiScan()
        val localIp = getLocalIpv4Address() ?: run {
            log("Wi-Fi / LAN bağlantısı bulunamadı")
            return false
        }
        wifiScanning.set(true)
        isScanning.set(true)
        listener?.onScanResult(sortedScanList(), true)
        log("Wi-Fi LAN taraması başladı (Yerel IP: $localIp)")

        // 1) MulticastLock al + mDNS (NsdManager) başlat
        runCatching {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("watchmic_mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        val nm = (context.getSystemService(Context.NSD_SERVICE) as? NsdManager)?.also { nsdManager = it }
        if (nm != null) {
            listOf("_pdl-datastream._tcp.", "_ipp._tcp.", "_printer._tcp.").forEach { srvType ->
                val dl = object : NsdManager.DiscoveryListener {
                    override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                    override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
                    override fun onDiscoveryStarted(serviceType: String) {}
                    override fun onDiscoveryStopped(serviceType: String) {}
                    override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                    override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                        runCatching {
                            @Suppress("DEPRECATION")
                            nm.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                                override fun onResolveFailed(si: NsdServiceInfo, code: Int) {}
                                override fun onServiceResolved(si: NsdServiceInfo) {
                                    @Suppress("DEPRECATION")
                                    val host = si.host?.hostAddress ?: return
                                    val port = if (si.port > 0) si.port else if (srvType.contains("ipp")) 631 else 9100
                                    val key = "$host:$port"
                                    val kindTag = if (port == 631) "Wi-Fi IPP (A4/A5)" else "Wi-Fi RAW"
                                    discoveredMap[key] = ScannedPrinter(
                                        address = key,
                                        name = "${si.serviceName} [$kindTag]",
                                        rssi = -30,
                                        transport = "wifi",
                                        paired = false,
                                        likelyPrinter = true
                                    )
                                    listener?.onScanResult(sortedScanList(), true)
                                }
                            })
                        }
                    }
                }
                runCatching {
                    nm.discoverServices(srvType, NsdManager.PROTOCOL_DNS_SD, dl)
                    nsdListeners.add(dl)
                }
            }
        }

        // 2) Kapalı ağ / router engelleri için hızlı /24 port 9100 & 631 taraması
        val prefix = localIp.substringBeforeLast('.', "")
        if (prefix.isNotBlank()) {
            val pool = Executors.newFixedThreadPool(28)
            val myLast = localIp.substringAfterLast('.').toIntOrNull() ?: -1
            for (hostNum in 1..254) {
                if (hostNum == myLast) continue
                pool.execute {
                    if (!wifiScanning.get()) return@execute
                    val ip = "$prefix.$hostNum"
                    for (port in intArrayOf(9100, 631)) {
                        if (!wifiScanning.get()) break
                        try {
                            Socket().use { sock ->
                                sock.connect(InetSocketAddress(ip, port), 260)
                            }
                            val key = "$ip:$port"
                            val label = if (port == 631) "Ağ Yazıcısı A4/A5 ($ip)" else "Ağ Termal Yazıcı ($ip)"
                            if (!discoveredMap.containsKey(key)) {
                                discoveredMap[key] = ScannedPrinter(
                                    address = key,
                                    name = label,
                                    rssi = -35,
                                    transport = "wifi",
                                    paired = false,
                                    likelyPrinter = true
                                )
                                listener?.onScanResult(sortedScanList(), true)
                            }
                        } catch (_: Exception) {}
                    }
                }
            }
            pool.shutdown()
            Thread {
                runCatching { pool.awaitTermination(5, TimeUnit.SECONDS) }
                mainHandler.post {
                    stopWifiScan()
                    if (isScanning.getAndSet(false)) {
                        listener?.onScanResult(sortedScanList(), false)
                    }
                }
            }.start()
        } else {
            mainHandler.postDelayed({
                stopWifiScan()
                if (isScanning.getAndSet(false)) listener?.onScanResult(sortedScanList(), false)
            }, 4500L)
        }
        return true
    }

    fun stopWifiScan() {
        wifiScanning.set(false)
        val nm = nsdManager
        if (nm != null) {
            nsdListeners.forEach { dl -> runCatching { nm.stopServiceDiscovery(dl) } }
            nsdListeners.clear()
        }
        runCatching {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        }
        multicastLock = null
    }

    private fun isWifiAddress(address: String): Boolean {
        val clean = address.trim().removePrefix("tcp://").removePrefix("ipp://").removePrefix("http://")
        return clean.matches(Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d{1,5})?$"))
    }

    private fun connectWifi(rawAddress: String, preferredName: String = ""): Boolean {
        val clean = rawAddress.trim().removePrefix("tcp://").removePrefix("ipp://").removePrefix("http://")
        val parts = clean.split(":")
        val ip = parts[0].trim()
        val explicitPort = parts.getOrNull(1)?.toIntOrNull()
        val portsToTry = if (explicitPort != null) listOf(explicitPort) else listOf(9100, 631)

        disconnect(silent = true)
        synchronized(stateLock) {
            connecting = true
            activeAddress = clean
            activeName = preferredName.ifBlank { "Wi-Fi Yazıcı ($ip)" }
        }
        notifyStatus("Wi-Fi yazıcıya bağlanıyor...")

        for (port in portsToTry) {
            try {
                if (port == 631) {
                    Socket().use { s -> s.connect(InetSocketAddress(ip, 631), 2500) }
                    synchronized(stateLock) {
                        connecting = false
                        connected = true
                        activeTransport = "wifi"
                        activeProtocol = "ipp_pdf"
                        activeWifiIp = ip
                        activeWifiPort = 631
                        activeAddress = "$ip:631"
                        if (activeName.isBlank()) activeName = "Wi-Fi IPP ($ip)"
                    }
                    log("Wi-Fi IPP yazıcı bağlandı: $ip:631")
                    notifyStatus("Bağlı (Wi-Fi A4/A5 IPP)")
                    return true
                } else {
                    val sock = Socket()
                    sock.connect(InetSocketAddress(ip, port), 2500)
                    sock.soTimeout = 1500
                    tcpSocket = sock
                    tcpOut = sock.getOutputStream()
                    synchronized(stateLock) {
                        connecting = false
                        connected = true
                        activeTransport = "wifi"
                        activeProtocol = "wifi_escpos"
                        activeWifiIp = ip
                        activeWifiPort = port
                        activeAddress = "$ip:$port"
                        if (activeName.isBlank()) activeName = "Wi-Fi Termal ($ip)"
                    }
                    log("Wi-Fi RAW TCP yazıcı bağlandı: $ip:$port")
                    queryEscPosStatusInternal(sock)
                    notifyStatus("Bağlı (Wi-Fi $ip:$port)")
                    return true
                }
            } catch (e: Exception) {
                log("Wi-Fi bağlantı denemesi başarısız ($ip:$port): ${e.message}")
            }
        }
        synchronized(stateLock) {
            connecting = false
            connected = false
            activeTransport = ""
            activeProtocol = ""
        }
        notifyStatus("Wi-Fi yazıcıya bağlanılamadı")
        return false
    }

    private fun sortedScanList(): List<ScannedPrinter> {
        return discoveredMap.values.sortedWith(
            compareByDescending<ScannedPrinter> { it.transport == "wifi" && it.likelyPrinter }
                .thenByDescending { it.likelyPrinter }
                .thenByDescending { it.paired }
                .thenByDescending { if (it.rssi == 0) -999 else it.rssi }
        )
    }

    // ==================== USB-OTG YAZICI KEŞFİ & BAĞLANTI ====================

    fun getUsbPrinters(): List<ScannedPrinter> {
        val um = usbManager ?: return emptyList()
        val list = mutableListOf<ScannedPrinter>()
        try {
            for (dev in um.deviceList.values) {
                var hasPrinterOrBulk = dev.deviceClass == UsbConstants.USB_CLASS_PRINTER
                for (i in 0 until dev.interfaceCount) {
                    val intf = dev.getInterface(i)
                    if (intf.interfaceClass == UsbConstants.USB_CLASS_PRINTER ||
                        intf.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA ||
                        intf.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC
                    ) {
                        for (e in 0 until intf.endpointCount) {
                            val ep = intf.getEndpoint(e)
                            if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                                ep.direction == UsbConstants.USB_DIR_OUT
                            ) {
                                hasPrinterOrBulk = true
                                break
                            }
                        }
                    }
                }
                if (!hasPrinterOrBulk) continue
                val label = (dev.productName ?: dev.manufacturerName ?: "USB Yazıcı (${dev.vendorId}:${dev.productId})").trim()
                val sp = ScannedPrinter(
                    address = "usb:${dev.deviceId}",
                    name = label.ifBlank { "USB Yazıcı" },
                    rssi = 0,
                    transport = "usb",
                    paired = um.hasPermission(dev),
                    likelyPrinter = dev.deviceClass == UsbConstants.USB_CLASS_PRINTER || isLikelyPrinterName(label)
                )
                list.add(sp)
                discoveredMap[sp.address] = sp
            }
        } catch (e: Exception) {
            log("USB tarama hatası: ${e.message}")
        }
        return list
    }

    private fun findUsbEndpoint(dev: UsbDevice): Pair<UsbInterface, UsbEndpoint>? {
        val candidates = mutableListOf<Pair<UsbInterface, UsbEndpoint>>()
        for (i in 0 until dev.interfaceCount) {
            val intf = dev.getInterface(i)
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    ep.direction == UsbConstants.USB_DIR_OUT
                ) {
                    if (intf.interfaceClass == UsbConstants.USB_CLASS_PRINTER) {
                        return Pair(intf, ep)
                    }
                    candidates.add(Pair(intf, ep))
                }
            }
        }
        return candidates.firstOrNull()
    }

    private fun connectUsb(rawAddress: String, preferredName: String = ""): Boolean {
        val um = usbManager ?: run {
            notifyStatus("USB Host desteklenmiyor")
            return false
        }
        val devId = rawAddress.removePrefix("usb:").toIntOrNull()
        val dev = um.deviceList.values.firstOrNull { devId == null || it.deviceId == devId } ?: run {
            notifyStatus("USB yazıcı bulunamadı")
            return false
        }
        val devLabel = (preferredName.ifBlank { dev.productName ?: "USB Yazıcı" }).trim()
        if (!um.hasPermission(dev)) {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pi = PendingIntent.getBroadcast(context, dev.deviceId, Intent("${context.packageName}.USB_PERMISSION"), flags)
            um.requestPermission(dev, pi)
            notifyStatus("USB izni istendi — onaylayıp tekrar Bağlan'a basın")
            log("USB yazıcı izni istendi: $devLabel")
            return false
        }

        val target = findUsbEndpoint(dev) ?: run {
            notifyStatus("USB yazıcı çıkış ucu (Bulk OUT) bulunamadı")
            return false
        }

        disconnect(silent = true)
        val conn = um.openDevice(dev) ?: run {
            notifyStatus("USB bağlantısı açılamadı")
            return false
        }
        if (!conn.claimInterface(target.first, true)) {
            conn.close()
            notifyStatus("USB arayüzü kilitlenemedi")
            return false
        }
        usbConnection = conn
        usbInterface = target.first
        usbOutEndpoint = target.second
        synchronized(stateLock) {
            connecting = false
            connected = true
            activeTransport = "usb"
            activeProtocol = "usb_raw"
            activeAddress = "usb:${dev.deviceId}"
            activeName = devLabel
        }
        log("USB-OTG yazıcı bağlandı: $devLabel (${dev.vendorId}:${dev.productId})")
        notifyStatus("Bağlı (USB $devLabel)")
        return true
    }

    private fun closeUsbInternal() {
        try {
            val conn = usbConnection
            val intf = usbInterface
            if (conn != null && intf != null) {
                runCatching { conn.releaseInterface(intf) }
            }
            conn?.close()
        } catch (_: Exception) {
        } finally {
            usbConnection = null
            usbInterface = null
            usbOutEndpoint = null
        }
    }

    // ==================== BAĞLANTI ====================

    @SuppressLint("MissingPermission")
    fun connect(address: String, preferredName: String = "", preferredTransport: String = "auto"): Boolean {
        if (address.isBlank()) return false
        if (preferredTransport == "usb" || address.startsWith("usb:")) {
            stopScan()
            return connectUsb(address, preferredName)
        }
        if (preferredTransport == "wifi" || preferredTransport == "tcp" || preferredTransport == "ipp" || isWifiAddress(address)) {
            stopScan()
            return connectWifi(address, preferredName)
        }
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
        closeTcpInternal()
        closeUsbInternal()
        synchronized(stateLock) {
            connected = false
            connecting = false
            activeTransport = ""
            activeProtocol = ""
            activeWifiIp = ""
            batteryPercent = null
            paperOk = true
            coverOpen = false
            overheated = false
        }
        if (!silent) {
            log("Yazıcı bağlantısı kesildi")
            notifyStatus("Bağlı değil")
        }
    }

    /**
     * Bağlı yazıcıdan canlı pil, kağıt ve kapak durumunu sorgular (MXW01 + ESC/POS SPP/Wi-Fi).
     */
    fun queryLiveStatus() {
        if (!isConnected()) return
        when (activeProtocol) {
            "mxw01" -> {
                val cmd = cmdChar ?: return
                sendMxwCommand(cmd, MXW_CMD_STATUS, 0L)
            }
            "spp_escpos" -> sppSocket?.let { queryEscPosStatusInternal(it) }
            "wifi_escpos" -> tcpSocket?.let { queryEscPosStatusInternal(it) }
        }
    }

    private fun queryEscPosStatusInternal(sock: Any) {
        try {
            val out: OutputStream
            val inp: InputStream
            when (sock) {
                is BluetoothSocket -> { out = sock.outputStream; inp = sock.inputStream }
                is Socket -> { out = sock.getOutputStream(); inp = sock.getInputStream() }
                else -> return
            }
            // DLE EOT 1 (Yazıcı çevrim/kapak) + DLE EOT 4 (Kağıt sensörü)
            out.write(byteArrayOf(0x10, 0x04, 0x01, 0x10, 0x04, 0x04))
            out.flush()
            Thread.sleep(160)
            val avail = inp.available()
            if (avail > 0) {
                val buf = ByteArray(avail.coerceAtMost(8))
                val n = inp.read(buf)
                if (n >= 1) {
                    val b1 = buf[0].toInt() and 0xFF
                    coverOpen = (b1 and 0x20) != 0
                }
                if (n >= 2) {
                    val b4 = buf[1].toInt() and 0xFF
                    // Bit 5/6 (0x60): kağıt bitti
                    paperOk = (b4 and 0x60) == 0
                }
                notifyStatus("Durum güncellendi")
            }
        } catch (_: Exception) {}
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

        // MXW01 çerçeve formatı: 22 21 <CMD> 00 <LEN_LO> <LEN_HI> ...
        if (bytes.size >= 4 && (bytes[0].toInt() and 0xFF) == 0x22 && (bytes[1].toInt() and 0xFF) == 0x21) {
            val cmd = bytes[2].toInt() and 0xFF
            when (cmd) {
                0xA9 -> {
                    // Print komutu yanıtı (0 = kabul edildi)
                    val okCode = bytes.getOrNull(6)?.toInt()?.and(0xFF) ?: 0
                    if (okCode != 0) {
                        log("MXW01 A9 print yanıtı uyarı kodu: $okCode")
                    }
                }
                0xAA -> {
                    // Yazdırma fiziksel olarak tamamlandı bildirimi
                    printerPausedOrHot = false
                    activeNotifyPrintLatch?.complete("AA:$hex")
                }
                0xAE -> {
                    // Termal/Kağıt/Hata uyarısı: 0x00 normal, != 0x00 meşgul veya sıcak/kağıt yok
                    val code = bytes.getOrNull(6)?.toInt()?.and(0xFF) ?: 0
                    printerPausedOrHot = code != 0
                    overheated = (code and 0x02) != 0 || code == 0xAE
                    paperOk = (code and 0x01) == 0 && (code and 0x04) == 0
                    coverOpen = (code and 0x08) != 0
                    notifyStatus(if (!paperOk) "Kağıt bitti" else if (coverOpen) "Kapak açık" else if (overheated) "Yazıcı sıcak" else "Hazır")
                }
                0xA1, 0xA8 -> {
                    // Durum sorgusu yanıtı: Pil, Kağıt, Kapak/Isı telemetrisi parse et
                    printerPausedOrHot = false
                    if (bytes.size >= 8) {
                        val b6 = bytes[6].toInt() and 0xFF
                        val b7 = bytes[7].toInt() and 0xFF
                        val batt = bytes.getOrNull(9)?.toInt()?.and(0xFF)
                            ?: if (b7 in 1..100) b7 else null
                        if (batt != null && batt in 1..100) batteryPercent = batt
                        paperOk = (b6 and 0x01) == 0
                        overheated = (b6 and 0x04) != 0
                        coverOpen = (b6 and 0x08) != 0
                        notifyStatus("Bağlı")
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

    private fun closeTcpInternal() {
        try { tcpOut?.close() } catch (_: Exception) {}
        try { tcpSocket?.close() } catch (_: Exception) {}
        tcpOut = null
        tcpSocket = null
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
                    "spp_escpos" -> writeEscPosStream(sppOut, "SPP", scaled, settings, copyLabel)
                    "wifi_escpos" -> writeEscPosStream(tcpOut, "Wi-Fi TCP", scaled, settings, copyLabel)
                    "usb_raw" -> writeUsbStream(scaled, settings, copyLabel)
                    "ipp_pdf" -> printBitmapIppPdf(source, settings, copyLabel)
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

    private fun mxwCrc8(payload: ByteArray): Byte {
        var crc = 0
        for (b in payload) {
            crc = crc xor (b.toInt() and 0xFF)
            for (bit in 0 until 8) {
                crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc.toByte()
    }

    private fun makeMxwFrame(cmdId: Int, payload: ByteArray): ByteArray {
        val len = payload.size
        val out = ByteArray(6 + len + 2)
        out[0] = 0x22
        out[1] = 0x21
        out[2] = (cmdId and 0xFF).toByte()
        out[3] = 0x00
        out[4] = (len and 0xFF).toByte()
        out[5] = ((len ushr 8) and 0xFF).toByte()
        if (len > 0) System.arraycopy(payload, 0, out, 6, len)
        out[6 + len] = mxwCrc8(payload)
        out[7 + len] = 0xFF.toByte()
        return out
    }

    private fun sendMxwFrame(cmd: BluetoothGattCharacteristic, cmdId: Int, payload: ByteArray, delayMs: Long): Boolean {
        val frame = makeMxwFrame(cmdId, payload)
        val ok = writeBleBytes(cmd, frame, preferNoResponse = true)
        if (ok && delayMs > 0) Thread.sleep(delayMs)
        return ok
    }

    private fun printBitmapMxw01(bmp: Bitmap, settings: PrinterSettings, title: String): Pair<Boolean, String> {
        val cmd = cmdChar ?: return Pair(false, "MXW01 komut karakteristiği yok")
        val data = dataChar ?: return Pair(false, "MXW01 veri karakteristiği yok")

        val width = bmp.width
        val height = bmp.height
        val bytesPerRow = (width + 7) / 8
        val boostDark = settings.isStickerBoostActive() || settings.effectiveIntensity() >= 132
        val monoBytes = convertBitmapToMonoBytes(
            bmp,
            settings.ditherMode,
            lsbFirst = true,
            contrast = settings.contrast,
            boostDark = boostDark
        )
        val totalDots = (width * height).coerceAtLeast(1)

        var totalDarkBits = 0L
        for (b in monoBytes) {
            totalDarkBits += Integer.bitCount(b.toInt() and 0xFF).toLong()
        }
        val avgJobDensity = totalDarkBits.toFloat() / totalDots.toFloat()
        val effIntensity = settings.effectiveIntensity()

        log(
            "MXW01 yazdırma başlıyor: ${width}x$height, $bytesPerRow B/satır, " +
                "ortYoğ=${(avgJobDensity * 100).toInt()}%, mode=${settings.paperMode}, " +
                "ısı=$effIntensity (boost=${settings.isStickerBoostActive()}), " +
                "dither=${settings.ditherMode}, mtu=$currentMtu, notify=${notifyChar != null}"
        )

        printerPausedOrHot = false
        val startMs = System.currentTimeMillis()
        val prevNotifyAt = lastNotifyAt

        // 1) MXW01 resmi protokol sırası:
        //    - GetStatus (0xA1): 22 21 A1 00 01 00 00 00 FF
        //    - SetIntensity (0xA2): 22 21 A2 00 01 00 [intensity] [CRC8] FF
        //    - Print (0xA9): 22 21 A9 00 04 00 [height_lo] [height_hi] 30 00 [CRC8] FF
        sendMxwFrame(cmd, 0xA1, byteArrayOf(0x00), 90)
        val intensityByte = effIntensity.coerceIn(40, 175).toByte()
        if (!sendMxwFrame(cmd, 0xA2, byteArrayOf(intensityByte), 90)) {
            return Pair(false, "Koyuluk (0xA2) komutu başarısız")
        }
        val printPayload = byteArrayOf(
            (height and 0xFF).toByte(),
            ((height ushr 8) and 0xFF).toByte(),
            0x30,
            0x00
        )
        if (!sendMxwFrame(cmd, 0xA9, printPayload, 160)) {
            return Pair(false, "Yazdırma başlatma (0xA9) komutu başarısız")
        }

        // 2) Kesintisiz, sabit ritimli piksel veri akışı:
        //    Yapışkanlı kalın kağıtta kafa ısısının kağıda geçmesi için satır aralığı biraz daha yavaş tutulur.
        val payloadLimit = (currentMtu - 3).coerceAtLeast(20)
        val isDenseOrTall = height > 320 || avgJobDensity > 0.16f
        val smoothRowIntervalNs = when {
            settings.isStickerBoostActive() -> settings.rowDelayMs.toLong().coerceIn(15L, 24L) * 1_000_000L
            isDenseOrTall -> settings.rowDelayMs.toLong().coerceIn(13L, 20L) * 1_000_000L
            else -> settings.rowDelayMs.toLong().coerceIn(8L, 14L) * 1_000_000L
        }

        var rowIndex = 0
        var nextDeadlineNs = System.nanoTime()
        while (rowIndex < height) {
            if (abortFlag.get()) {
                sendMxwCommand(cmd, MXW_CMD_RESET, 100)
                return Pair(false, "Yazdırma iptal edildi")
            }
            if (!isConnected()) {
                return Pair(false, "Yazdırma sırasında bağlantı kesildi")
            }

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

            rowIndex++
            nextDeadlineNs += smoothRowIntervalNs
            val remainNs = nextDeadlineNs - System.nanoTime()
            if (remainNs > 500_000L) {
                val ms = remainNs / 1_000_000L
                val ns = (remainNs % 1_000_000L).toInt()
                Thread.sleep(ms, ns)
            } else if (remainNs < -50_000_000L) {
                // BLE gecikmesi olduysa faz birikmesini sıfırla, hız patlaması yapma
                nextDeadlineNs = System.nanoTime()
            }

            if (rowIndex % 24 == 0 || rowIndex >= height) {
                val pct = ((rowIndex * 96f) / height).toInt().coerceIn(0, 96)
                listener?.onProgress(pct, rowIndex, height, title)
            }
        }

        // 3) FlushData (0xAD) gönder ve AE02 üzerinden PrintComplete (0xAA) bildirimi gelene kadar bekle!
        val latch = CompletableFuture<String>()
        activeNotifyPrintLatch = latch
        sendMxwFrame(cmd, 0xAD, byteArrayOf(0x00), 120)

        val printerRespondsOnAe02 = notifyChar != null && lastNotifyAt > prevNotifyAt
        if (printerRespondsOnAe02) {
            val maxWaitMs = ((height * 32L) + 3500L).coerceIn(5000L, 32000L)
            try {
                val notifyReason = latch.get(maxWaitMs, TimeUnit.MILLISECONDS)
                log("MXW01 fiziksel tamamlanma sinyali (0xAA): $notifyReason")
            } catch (_: Exception) {
                log("MXW01 0xAA bekleme süresi doldu (${maxWaitMs}ms), devam ediliyor")
            }
        } else {
            val fallbackDrainMs = ((height * 8L) + 400L).coerceIn(500L, 4500L)
            if (!sleepInterruptible(fallbackDrainMs)) {
                activeNotifyPrintLatch = null
                sendMxwCommand(cmd, MXW_CMD_RESET, 100)
                return Pair(false, "Yazdırma iptal edildi")
            }
        }
        activeNotifyPrintLatch = null

        val extraLabelFeed = if (settings.paperMode == "label") ((settings.labelGapMm + 1) / 2).coerceIn(1, 6) else 0
        val extraTearFeed = if (settings.cutPaper) 2 else 0
        val feedRepeats = (settings.autoFeedLines + extraLabelFeed + extraTearFeed).coerceIn(0, 10)
        for (i in 0 until feedRepeats) {
            sendMxwCommand(cmd, MXW_CMD_FEED, 90)
        }
        if (settings.beep) sendMxwCommand(cmd, MXW_CMD_BEEP, 80)
        if (settings.cutPaper) sendMxwCommand(cmd, MXW_CMD_CUT, 120)
        Thread.sleep(200)

        val elapsedSec = (System.currentTimeMillis() - startMs) / 1000.0
        val msPerRow = if (height > 0) (System.currentTimeMillis() - startMs) / height else 0L
        log(
            "MXW01 yazdırma tamamlandı: $title ($height satır, ${String.format("%.1f", elapsedSec)}sn, ort ${msPerRow}ms/satır, ae02=$printerRespondsOnAe02)"
        )
        return Pair(true, "Yazdırıldı")
    }

    private fun sendMxwCommand(cmd: BluetoothGattCharacteristic, hex: String, delayMs: Long): Boolean {
        val bytes = hexToBytes(hex)
        val ok = writeBleBytes(cmd, bytes, preferNoResponse = true)
        if (ok && delayMs > 0) Thread.sleep(delayMs)
        return ok
    }

    // ==================== STANDART ESC/POS, TSPL, CPCL, ZPL & USB-OTG ====================

    private fun resolveCommandLanguage(settings: PrinterSettings): String {
        val cfg = settings.printerLang.lowercase()
        if (cfg in listOf("escpos", "tspl", "cpcl", "zpl")) return cfg
        val up = (activeName + " " + settings.name).uppercase()
        return when {
            listOf("TSC", "ARGOX", "GODEX", "TSPL", "XP-3", "XP-2", "GP-").any { up.contains(it) } -> "tspl"
            listOf("ZPL", "ZD2", "ZD4", "GK4", "GX4").any { up.contains(it) } -> "zpl"
            listOf("ZEBRA", "ZQ", "CPCL", "BIXOLON SPP-L").any { up.contains(it) } -> "cpcl"
            else -> "escpos"
        }
    }

    private fun buildLanguagePackets(bmp: Bitmap, settings: PrinterSettings): List<ByteArray> {
        val lang = resolveCommandLanguage(settings)
        log("Yazıcı komut dili: $lang (${activeName.ifBlank { activeProtocol }})")
        return when (lang) {
            "tspl" -> buildTsplLabelPackets(bmp, settings)
            "cpcl" -> buildCpclPackets(bmp, settings)
            "zpl" -> buildZplPackets(bmp, settings)
            else -> buildEscPosRasterPackets(bmp, settings)
        }
    }

    private fun printBitmapBleEscPos(bmp: Bitmap, settings: PrinterSettings, title: String): Pair<Boolean, String> {
        val ch = bleWriteChar ?: return Pair(false, "BLE yazıcı karakteristiği bulunamadı")
        val payloadLimit = (currentMtu - 3).coerceAtLeast(20)
        val packets = buildLanguagePackets(bmp, settings)
        val total = packets.size
        var sent = 0

        for (pkt in packets) {
            if (abortFlag.get()) return Pair(false, "Yazdırma iptal edildi")
            if (!writeBleChunks(ch, pkt, payloadLimit, preferNoResponse = true)) {
                return Pair(false, "BLE veri hatası")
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

    private fun writeEscPosStream(
        out: OutputStream?,
        transportLabel: String,
        bmp: Bitmap,
        settings: PrinterSettings,
        title: String
    ): Pair<Boolean, String> {
        val stream = out ?: return Pair(false, "$transportLabel çıkış akışı açık değil")
        val packets = buildLanguagePackets(bmp, settings)
        val total = packets.size
        var sent = 0
        return try {
            for (pkt in packets) {
                if (abortFlag.get()) return Pair(false, "Yazdırma iptal edildi")
                stream.write(pkt)
                stream.flush()
                sent++
                if (sent % 8 == 0 || sent == total) {
                    val pct = ((sent * 100f) / total).toInt().coerceIn(0, 99)
                    listener?.onProgress(pct, sent, total, title)
                }
                Thread.sleep(if (transportLabel == "SPP") 12L else 4L)
            }
            Pair(true, "Yazdırıldı")
        } catch (e: Exception) {
            log("$transportLabel yazma hatası: ${e.message}")
            disconnect(silent = true)
            Pair(false, "$transportLabel bağlantı hatası: ${e.message}")
        }
    }

    private fun writeUsbStream(bmp: Bitmap, settings: PrinterSettings, title: String): Pair<Boolean, String> {
        val conn = usbConnection ?: return Pair(false, "USB bağlantısı açık değil")
        val ep = usbOutEndpoint ?: return Pair(false, "USB çıkış ucu yok")
        val packets = buildLanguagePackets(bmp, settings)
        val total = packets.size
        var sent = 0
        return try {
            for (pkt in packets) {
                if (abortFlag.get()) return Pair(false, "Yazdırma iptal edildi")
                var offset = 0
                while (offset < pkt.size) {
                    val len = minOf(4096, pkt.size - offset)
                    val chunk = if (offset == 0 && len == pkt.size) pkt else pkt.copyOfRange(offset, offset + len)
                    val written = conn.bulkTransfer(ep, chunk, len, 4000)
                    if (written < 0) {
                        throw IllegalStateException("USB aktarım hatası ($written)")
                    }
                    offset += len
                }
                sent++
                if (sent % 4 == 0 || sent == total) {
                    val pct = ((sent * 100f) / total).toInt().coerceIn(0, 99)
                    listener?.onProgress(pct, sent, total, title)
                }
            }
            Pair(true, "Yazdırıldı")
        } catch (e: Exception) {
            log("USB yazma hatası: ${e.message}")
            disconnect(silent = true)
            Pair(false, "USB bağlantı hatası: ${e.message}")
        }
    }

    private fun buildTsplLabelPackets(bmp: Bitmap, settings: PrinterSettings): List<ByteArray> {
        val width = bmp.width
        val height = bmp.height
        val bytesPerRow = (width + 7) / 8
        val effIntensity = settings.effectiveIntensity()
        val boostDark = settings.isStickerBoostActive() || effIntensity >= 132
        val mono = convertBitmapToMonoBytes(bmp, settings.ditherMode, lsbFirst = false, contrast = settings.contrast, boostDark = boostDark)
        // TSPL BITMAP komutunda 0 = siyah, 1 = beyaz
        val inverted = ByteArray(mono.size) { i -> (mono[i].toInt() xor 0xFF).toByte() }
        val widthMm = if (settings.paperWidth >= 72) 76 else 50
        val heightMm = maxOf((height / 8) + 2, settings.labelHeightMm)
        val gapMm = if (settings.paperMode == "label") settings.labelGapMm.coerceAtLeast(2) else 0
        val density = ((effIntensity - 40) * 14 / 135 + 1).coerceIn(3, 15)
        val speed = if (boostDark) 2 else 4
        val header = buildString {
            append("SIZE $widthMm mm,$heightMm mm\r\n")
            append("GAP $gapMm mm,0\r\n")
            append("DENSITY $density\r\n")
            append("SPEED $speed\r\n")
            append("DIRECTION 1\r\n")
            append("CLS\r\n")
            append("BITMAP 0,0,$bytesPerRow,$height,0,")
        }.toByteArray(Charsets.US_ASCII)
        val footer = "\r\nPRINT 1,1\r\n".toByteArray(Charsets.US_ASCII)
        val full = ByteArray(header.size + inverted.size + footer.size)
        System.arraycopy(header, 0, full, 0, header.size)
        System.arraycopy(inverted, 0, full, header.size, inverted.size)
        System.arraycopy(footer, 0, full, header.size + inverted.size, footer.size)
        return full.toList().chunked(2048).map { it.toByteArray() }
    }

    private fun buildCpclPackets(bmp: Bitmap, settings: PrinterSettings): List<ByteArray> {
        val width = bmp.width
        val height = bmp.height
        val bytesPerRow = (width + 7) / 8
        val effIntensity = settings.effectiveIntensity()
        val boostDark = settings.isStickerBoostActive() || effIntensity >= 132
        val mono = convertBitmapToMonoBytes(bmp, settings.ditherMode, lsbFirst = false, contrast = settings.contrast, boostDark = boostDark)
        val hex = buildString(mono.size * 2) {
            for (b in mono) append("%02X".format(b.toInt() and 0xFF))
        }
        val tone = ((effIntensity - 80) * 2).coerceIn(-99, 200)
        val totalH = height + (if (settings.paperMode == "label") settings.labelGapMm * 8 else 32)
        val cmd = buildString {
            append("! 0 200 200 $totalH 1\r\n")
            append("PW $width\r\n")
            append("TONE $tone\r\n")
            append("EG $bytesPerRow $height 0 0 $hex\r\n")
            if (settings.paperMode == "label") append("FORM\r\n")
            append("PRINT\r\n")
        }.toByteArray(Charsets.US_ASCII)
        return cmd.toList().chunked(2048).map { it.toByteArray() }
    }

    private fun buildZplPackets(bmp: Bitmap, settings: PrinterSettings): List<ByteArray> {
        val width = bmp.width
        val height = bmp.height
        val bytesPerRow = (width + 7) / 8
        val effIntensity = settings.effectiveIntensity()
        val boostDark = settings.isStickerBoostActive() || effIntensity >= 132
        val mono = convertBitmapToMonoBytes(bmp, settings.ditherMode, lsbFirst = false, contrast = settings.contrast, boostDark = boostDark)
        val hex = buildString(mono.size * 2) {
            for (b in mono) append("%02X".format(b.toInt() and 0xFF))
        }
        val md = ((effIntensity - 98) / 3).coerceIn(-10, 30)
        val totalBytes = mono.size
        val zpl = "^XA^PW$width^LL${height + 24}^MD$md^FO0,0^GFA,$totalBytes,$totalBytes,$bytesPerRow,$hex^FS^PQ1^XZ"
            .toByteArray(Charsets.US_ASCII)
        return zpl.toList().chunked(2048).map { it.toByteArray() }
    }

    private fun printBitmapIppPdf(bmp: Bitmap, settings: PrinterSettings, title: String): Pair<Boolean, String> {
        val ip = activeWifiIp
        if (ip.isBlank()) return Pair(false, "Wi-Fi yazıcı IP bulunamadı")
        val pdfBytes = buildBitmapPdfBytes(bmp, settings)
        listener?.onProgress(60, 1, 2, title)
        return DocumentPrintHelper.sendIppPdfJob(ip, activeWifiPort, title, pdfBytes)
    }

    private fun buildBitmapPdfBytes(bmp: Bitmap, settings: PrinterSettings): ByteArray {
        val isA5 = settings.paperFormat.equals("A5", ignoreCase = true)
        val pageW = if (isA5) 420 else 595
        val pageH = if (isA5) 595 else 842
        val margin = 28f
        val doc = android.graphics.pdf.PdfDocument()
        val page = doc.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(pageW, pageH, 1).create())
        val c = page.canvas
        c.drawColor(Color.WHITE)
        val availW = pageW - margin * 2f
        val availH = pageH - margin * 2f
        val scale = minOf(availW / bmp.width.coerceAtLeast(1), availH / bmp.height.coerceAtLeast(1))
        val drawW = bmp.width * scale
        val drawH = bmp.height * scale
        val left = (pageW - drawW) / 2f
        c.drawBitmap(bmp, null, android.graphics.RectF(left, margin, left + drawW, margin + drawH), null)
        doc.finishPage(page)
        val baos = ByteArrayOutputStream()
        doc.writeTo(baos)
        doc.close()
        return baos.toByteArray()
    }

    /**
     * Büyük resimleri printer RAM buffer taşmasını önlemek için şeritler halinde GS v 0 olarak paketler.
     */
    private fun buildEscPosRasterPackets(bmp: Bitmap, settings: PrinterSettings): List<ByteArray> {
        val packets = mutableListOf<ByteArray>()
        val width = bmp.width
        val height = bmp.height
        val bytesPerRow = (width + 7) / 8
        val effIntensity = settings.effectiveIntensity()
        val boostDark = settings.isStickerBoostActive() || effIntensity >= 132
        val mono = convertBitmapToMonoBytes(
            bmp,
            settings.ditherMode,
            lsbFirst = false,
            contrast = settings.contrast,
            boostDark = boostDark
        )

        // ESC @ (Init) + ESC 7 n1 n2 n3 (Kafa ısıtma noktası, yanma süresi ve aralık)
        val heatDots = if (boostDark) 13 else 9
        val heatTime = (effIntensity * 1.32f).toInt().coerceIn(70, 220)
        val heatInterval = if (boostDark) 4 else 2
        packets.add(byteArrayOf(0x1B, 0x40, 0x1B, 0x37, heatDots.toByte(), heatTime.toByte(), heatInterval.toByte()))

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
        contrast: Int = 12,
        boostDark: Boolean = false
    ): ByteArray {
        val w = bmp.width
        val h = bmp.height
        val bytesPerRow = (w + 7) / 8
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        val contrastFactor = (1.0f + contrast / 45.0f).coerceIn(0.45f, 2.1f)
        val darkBias = if (boostDark) 18f else 0f
        val lum = FloatArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val rawLum = 0.299f * r + 0.587f * g + 0.114f * b
            // Beyaza çok yakın arka planı koru, orta/koyu tonları sticker modunda hafifçe koyulaştır
            val shifted = if (boostDark && rawLum < 245f) rawLum - darkBias else rawLum
            lum[i] = ((shifted - 128f) * contrastFactor + 128f).coerceIn(0f, 255f)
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
            // Yüksek kontrast + stickerBoost aktifken eşik yukarı çekilerek ince kenarların erimesi önlenir
            val baseCutoff = if (boostDark) 186f else 158f
            val cutoff = (baseCutoff + contrast * 0.7f).coerceIn(120f, 224f)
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
