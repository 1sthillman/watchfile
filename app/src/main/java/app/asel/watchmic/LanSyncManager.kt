package app.asel.watchmic

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * İnternetsiz yerel Wi-Fi / Hotspot üzerinden telefondan telefona:
 * - Anında Hotspot oluşturma & QR ile şifresiz/otomatik Wi-Fi bağlantısı (WifiNetworkSpecifier)
 * - Otomatik cihaz keşfi (mDNS NsdManager + UDP Broadcast + /24 LAN & Hotspot Gateway taraması)
 * - Uzak yazdırma isteği ve onay yanıtı ("Bunu yazdıralım mı?")
 * - Çift yönlü & canlı veri senkronizasyonu (Ürünler, Sayım, Sevkiyat, Depo, Ayarlar)
 */
object LanSyncManager {
    private const val PREFS = "wm"
    private const val KEY_ID = "lan_device_id"
    private const val KEY_NAME = "lan_device_name"
    private const val KEY_SAVED = "lan_saved_peers"
    private const val KEY_AUTO_PRINT_PEERS = "lan_auto_print_peers"
    private const val KEY_LIVE_SYNC = "lan_live_sync_enabled"
    private const val KEY_ACTIVE_PEER = "lan_active_peer_id"
    private const val KEY_HS_SSID = "lan_manual_hs_ssid"
    private const val KEY_HS_PASS = "lan_manual_hs_pass"

    const val DEFAULT_PORT = 18765
    private const val UDP_PORT = 18766
    private const val NSD_TYPE = "_watchmic._tcp."

    interface EventListener {
        fun onLanEvent(type: String, payload: JSONObject)
    }

    data class PeerInfo(
        val deviceId: String,
        var name: String,
        var ip: String,
        var port: Int,
        var printerConnected: Boolean = false,
        var printerName: String = "",
        var printerTransport: String = "",
        var lastSeenMs: Long = System.currentTimeMillis(),
        var saved: Boolean = false,
        var snapshotRev: Long = 0L
    ) {
        fun isOnline(): Boolean = System.currentTimeMillis() - lastSeenMs < 20000L

        fun toJson(): JSONObject = JSONObject().apply {
            put("deviceId", deviceId)
            put("name", name)
            put("ip", ip)
            put("port", port)
            put("printerConnected", printerConnected)
            put("printerName", printerName)
            put("printerTransport", printerTransport)
            put("lastSeenMs", lastSeenMs)
            put("saved", saved)
            put("online", isOnline())
        }
    }

    private data class PendingPrintReply(
        val requestId: String,
        val fromDeviceId: String,
        val fromDeviceName: String,
        val replyHost: String,
        val replyPort: Int
    )

    private data class LocalIfaceIp(val iface: String, val ip: String, val isHotspot: Boolean)

    @Volatile private var appContext: Context? = null
    @Volatile var uiListener: EventListener? = null
    @Volatile var deviceId: String = ""
    @Volatile var deviceName: String = ""
    @Volatile var listenPort: Int = DEFAULT_PORT
    @Volatile var liveSyncEnabled: Boolean = false
    @Volatile var activePeerId: String = ""
    @Volatile var latestSnapshotJson: String = ""
    @Volatile var snapshotRev: Long = 1L
    @Volatile private var isScanning = AtomicBoolean(false)

    // Hotspot & WifiNetworkSpecifier state
    @Volatile private var hotspotReservation: WifiManager.LocalOnlyHotspotReservation? = null
    @Volatile var localHotspotActive: Boolean = false
    @Volatile var localHotspotSsid: String = ""
    @Volatile var localHotspotPass: String = ""
    @Volatile var manualHotspotSsid: String = ""
    @Volatile var manualHotspotPass: String = ""
    @Volatile private var boundWifiNetwork: Network? = null
    @Volatile private var wifiNetworkCallback: ConnectivityManager.NetworkCallback? = null

    private val running = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioPool = Executors.newCachedThreadPool()

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var udpSocket: DatagramSocket? = null
    @Volatile private var multicastLock: WifiManager.MulticastLock? = null
    @Volatile private var nsdManager: NsdManager? = null
    @Volatile private var nsdRegListener: NsdManager.RegistrationListener? = null
    @Volatile private var nsdDiscListener: NsdManager.DiscoveryListener? = null

    private val peers = ConcurrentHashMap<String, PeerInfo>()
    private val lastPulledRev = ConcurrentHashMap<String, Long>()
    private val pendingPrintReplies = ConcurrentHashMap<String, PendingPrintReply>()
    private val autoPrintDeviceIds = ConcurrentHashMap.newKeySet<String>()

    fun init(context: Context) {
        val ctx = context.applicationContext
        if (appContext != null && running.get()) return
        appContext = ctx

        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        deviceId = sp.getString(KEY_ID, null)?.takeIf { it.isNotBlank() } ?: run {
            val id = "wm-" + UUID.randomUUID().toString().replace("-", "").take(8)
            sp.edit().putString(KEY_ID, id).apply()
            id
        }
        val defaultName = Build.MODEL?.trim()?.takeIf { it.isNotBlank() } ?: "Android Telefon"
        deviceName = sp.getString(KEY_NAME, null)?.takeIf { it.isNotBlank() } ?: defaultName
        liveSyncEnabled = sp.getBoolean(KEY_LIVE_SYNC, false)
        activePeerId = sp.getString(KEY_ACTIVE_PEER, "") ?: ""
        manualHotspotSsid = sp.getString(KEY_HS_SSID, "") ?: ""
        manualHotspotPass = sp.getString(KEY_HS_PASS, "") ?: ""

        autoPrintDeviceIds.clear()
        runCatching {
            val arr = JSONArray(sp.getString(KEY_AUTO_PRINT_PEERS, "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                arr.optString(i).takeIf { it.isNotBlank() }?.let { autoPrintDeviceIds.add(it) }
            }
        }

        loadSavedPeers(ctx)
        startServer()
    }

    fun startServer() {
        if (running.getAndSet(true)) return
        val ctx = appContext ?: return

        ioPool.execute {
            var ss: ServerSocket? = null
            for (p in DEFAULT_PORT..(DEFAULT_PORT + 10)) {
                try {
                    ss = ServerSocket(p).apply { reuseAddress = true }
                    listenPort = p
                    break
                } catch (_: Exception) {}
            }
            if (ss == null) {
                Bridge.log("❌ LAN Sync TCP sunucusu port bulamadı")
                running.set(false)
                return@execute
            }
            serverSocket = ss
            Bridge.log("📡 LAN Sync sunucusu başlatıldı (port $listenPort)")
            emitStatus()

            registerNsd(ctx, listenPort)
            startUdpResponder()
            startHeartbeatLoop()

            while (running.get() && !ss.isClosed) {
                try {
                    val client = ss.accept()
                    ioPool.execute { handleTcpClient(client) }
                } catch (_: Exception) {
                    if (!running.get()) break
                }
            }
        }
    }

    fun stopServer() {
        running.set(false)
        stopNsd()
        stopLocalHotspotInternal()
        releaseBoundNetwork()
        runCatching { serverSocket?.close() }
        serverSocket = null
        runCatching { udpSocket?.close() }
        udpSocket = null
        runCatching { multicastLock?.release() }
        multicastLock = null
        lastNotifSig = ""
        appContext?.let { LanSyncService.stop(it) }
    }

    fun stopByUser(): JSONObject {
        if (liveSyncEnabled && activePeerId.isNotBlank()) {
            val target = peers[activePeerId]
            if (target != null && target.ip.isNotBlank()) {
                ioPool.execute {
                    val body = JSONObject().apply {
                        put("fromDeviceId", deviceId)
                        put("fromDeviceName", deviceName)
                        put("replyHost", pickIpReachableFor(target.ip))
                        put("replyPort", listenPort)
                        put("enabled", false)
                    }
                    postJson(target.ip, target.port, "/sync-control", body, 2500)
                }
            }
        }
        liveSyncEnabled = false
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putBoolean(KEY_LIVE_SYNC, false)?.apply()
        stopServer()
        val st = getStatusJson()
        dispatchEvent("status", st)
        dispatchEvent("stoppedByUser", st)
        return st
    }

    fun restartByUser(): JSONObject {
        if (!running.get()) {
            startServer()
        }
        val st = getStatusJson()
        emitStatus()
        return st
    }

    fun triggerManualResyncAsync() {
        val pid = activePeerId
        if (pid.isBlank()) return
        val p = peers[pid] ?: return
        ioPool.execute {
            val updated = probeHttpPeer(p.ip, p.port, 2000) ?: p
            val pulled = getJson(updated.ip, updated.port, "/sync-pull?fromId=$deviceId&fromPort=$listenPort", 6000)
            if (pulled != null && pulled.optBoolean("ok", false) && pulled.has("parts")) {
                lastPulledRev[updated.deviceId] = updated.snapshotRev
                pulled.put("isLive", true)
                pulled.put("fromDeviceId", updated.deviceId)
                pulled.put("fromDeviceName", updated.name)
                dispatchEvent("syncPush", pulled)
            }
            dispatchEvent("resyncRequested", JSONObject().put("peerId", pid))
        }
    }

    fun updateSnapshot(jsonStr: String) {
        if (jsonStr.isNotBlank() && jsonStr != latestSnapshotJson) {
            latestSnapshotJson = jsonStr
            snapshotRev++
        }
    }

    fun setDeviceName(name: String): JSONObject {
        val clean = name.trim().take(36).ifBlank { Build.MODEL ?: "Telefon" }
        deviceName = clean
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_NAME, clean)?.apply()
        appContext?.let {
            stopNsd()
            registerNsd(it, listenPort)
        }
        broadcastUdpPresence()
        emitStatus()
        return getStatusJson()
    }

    fun saveHotspotCreds(ssid: String, pass: String): JSONObject {
        manualHotspotSsid = ssid.trim().take(64)
        manualHotspotPass = pass.trim().take(64)
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.apply {
            putString(KEY_HS_SSID, manualHotspotSsid)
            putString(KEY_HS_PASS, manualHotspotPass)
            apply()
        }
        emitStatus()
        return getStatusJson()
    }

    @SuppressLint("MissingPermission")
    fun startLocalHotspot(callback: (JSONObject) -> Unit) {
        val ctx = appContext
        val wm = ctx?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (ctx == null || wm == null) {
            callback(JSONObject().put("ok", false).put("error", "Wi-Fi servisine erişilemedi"))
            return
        }
        if (localHotspotActive && localHotspotSsid.isNotBlank()) {
            val st = getStatusJson()
            callback(JSONObject().apply {
                put("ok", true)
                put("ssid", localHotspotSsid)
                put("password", localHotspotPass)
                put("ip", st.optString("ip"))
                put("port", listenPort)
            })
            return
        }

        mainHandler.post {
            try {
                wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                    override fun onStarted(reservation: WifiManager.LocalOnlyHotspotReservation) {
                        hotspotReservation = reservation
                        localHotspotActive = true
                        val cfg = reservation.softApConfiguration
                        val rawSsid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            @Suppress("DEPRECATION")
                            cfg?.wifiSsid?.bytes?.toString(Charsets.UTF_8) ?: cfg?.ssid
                        } else {
                            @Suppress("DEPRECATION")
                            cfg?.ssid
                        }
                        localHotspotSsid = (rawSsid ?: "").trim('"')
                        localHotspotPass = cfg?.passphrase ?: ""
                        Bridge.log("📶 Anında Hotspot başlatıldı: $localHotspotSsid")

                        mainHandler.postDelayed({
                            emitStatus()
                            val st = getStatusJson()
                            callback(JSONObject().apply {
                                put("ok", true)
                                put("ssid", localHotspotSsid)
                                put("password", localHotspotPass)
                                put("ip", st.optString("ip"))
                                put("port", listenPort)
                            })
                        }, 550L)
                    }

                    override fun onStopped() {
                        localHotspotActive = false
                        localHotspotSsid = ""
                        localHotspotPass = ""
                        hotspotReservation = null
                        emitStatus()
                    }

                    override fun onFailed(reason: Int) {
                        localHotspotActive = false
                        val msg = when (reason) {
                            ERROR_INCOMPATIBLE_MODE ->
                                "Telefonun Sistem Hotspot'u şu an açık. İsterseniz Sistem Hotspot Wi-Fi adı ve şifresini girin ya da Sistem Hotspot'u kapatıp tekrar deneyin."
                            ERROR_NO_CHANNEL -> "Hotspot kanalı meşgul, lütfen tekrar deneyin."
                            ERROR_TETHERING_DISALLOWED -> "Bu cihazda Hotspot başlatma kısıtlı."
                            else -> "Hotspot başlatılamadı (kod $reason). Konum ve Yakındaki Cihazlar izinlerini kontrol edin."
                        }
                        callback(JSONObject().put("ok", false).put("error", msg).put("reason", reason))
                    }
                }, mainHandler)
            } catch (se: SecurityException) {
                callback(JSONObject().put("ok", false).put("error", "Hotspot için Konum / Yakındaki Wi-Fi Cihazlar izni gerekli"))
            } catch (e: Exception) {
                callback(JSONObject().put("ok", false).put("error", "Hotspot hatası: ${e.message}"))
            }
        }
    }

    fun stopLocalHotspot(): JSONObject {
        stopLocalHotspotInternal()
        emitStatus()
        return getStatusJson()
    }

    private fun stopLocalHotspotInternal() {
        runCatching { hotspotReservation?.close() }
        hotspotReservation = null
        localHotspotActive = false
        localHotspotSsid = ""
        localHotspotPass = ""
    }

    fun setLiveSync(enabled: Boolean, peerId: String? = null, notifyPeer: Boolean = true): JSONObject {
        liveSyncEnabled = enabled
        if (!peerId.isNullOrBlank()) {
            activePeerId = peerId
        }
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.apply {
            putBoolean(KEY_LIVE_SYNC, liveSyncEnabled)
            putString(KEY_ACTIVE_PEER, activePeerId)
            apply()
        }
        if (notifyPeer && activePeerId.isNotBlank()) {
            val target = peers[activePeerId]
            if (target != null && target.ip.isNotBlank()) {
                ioPool.execute {
                    val body = JSONObject().apply {
                        put("fromDeviceId", deviceId)
                        put("fromDeviceName", deviceName)
                        put("replyHost", pickIpReachableFor(target.ip))
                        put("replyPort", listenPort)
                        put("enabled", liveSyncEnabled)
                    }
                    postJson(target.ip, target.port, "/sync-control", body, 4000)
                }
            }
        }
        emitStatus()
        return getStatusJson()
    }

    fun selectActivePeer(peerId: String): JSONObject {
        activePeerId = peerId
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_ACTIVE_PEER, peerId)?.apply()
        peers[peerId]?.let { p ->
            savePeerPermanent(p)
            sendPairHelloAsync(p)
        }
        emitStatus()
        return getStatusJson()
    }

    private fun sendPairHelloAsync(peer: PeerInfo) {
        if (peer.ip.isBlank()) return
        ioPool.execute {
            val ps = PrinterManager.getStatusJson()
            val body = JSONObject().apply {
                put("fromDeviceId", deviceId)
                put("fromDeviceName", deviceName)
                put("replyHost", pickIpReachableFor(peer.ip))
                put("replyPort", listenPort)
                put("liveSyncEnabled", liveSyncEnabled)
                put("snapshotRev", snapshotRev)
                put("printer", JSONObject().apply {
                    put("connected", ps.optBoolean("connected", false))
                    put("name", ps.optString("name", ""))
                    put("transport", ps.optString("transport", ""))
                })
            }
            postJson(peer.ip, peer.port, "/pair-hello", body, 4000)
        }
    }

    fun setAutoPrintForPeer(peerDeviceId: String, allow: Boolean) {
        if (peerDeviceId.isBlank()) return
        if (allow) autoPrintDeviceIds.add(peerDeviceId) else autoPrintDeviceIds.remove(peerDeviceId)
        val arr = JSONArray()
        autoPrintDeviceIds.forEach { arr.put(it) }
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_AUTO_PRINT_PEERS, arr.toString())?.apply()
        emitStatus()
    }

    fun isAutoPrintAllowed(peerDeviceId: String): Boolean = autoPrintDeviceIds.contains(peerDeviceId)

    fun removePeer(peerDeviceId: String): JSONObject {
        peers.remove(peerDeviceId)
        if (activePeerId == peerDeviceId) {
            activePeerId = ""
            liveSyncEnabled = false
        }
        persistSavedPeers()
        emitStatus()
        return getStatusJson()
    }

    fun getStatusJson(): JSONObject {
        val localIfaces = getLocalLanIpv4Interfaces()
        val ips = localIfaces.map { it.ip }
        val primaryIp = pickBestLocalIp(localIfaces)
        val hotspotIp = localIfaces.firstOrNull { it.isHotspot }?.ip ?: ""
        val effectiveSsid = if (localHotspotActive && localHotspotSsid.isNotBlank()) localHotspotSsid else manualHotspotSsid
        val effectivePass = if (localHotspotActive && localHotspotSsid.isNotBlank()) localHotspotPass else manualHotspotPass

        val peerArr = JSONArray()
        peers.values
            .sortedWith(compareByDescending<PeerInfo> { it.deviceId == activePeerId }.thenByDescending { it.lastSeenMs })
            .forEach { peerArr.put(it.toJson().apply { put("autoPrint", autoPrintDeviceIds.contains(it.deviceId)) }) }

        val apArr = JSONArray()
        autoPrintDeviceIds.forEach { apArr.put(it) }

        val canMakeQr = primaryIp.isNotBlank() || effectiveSsid.isNotBlank()
        val connectQr = if (canMakeQr) {
            val qrObj = JSONObject().apply {
                put("ip", primaryIp)
                put("port", listenPort)
                put("id", deviceId)
                put("name", deviceName)
                if (effectiveSsid.isNotBlank()) {
                    put("ssid", effectiveSsid)
                    put("pass", effectivePass)
                }
            }
            "WMLAN2|" + Base64.encodeToString(qrObj.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP or Base64.URL_SAFE)
        } else ""

        return JSONObject().apply {
            put("running", running.get())
            put("deviceId", deviceId)
            put("deviceName", deviceName)
            put("ip", primaryIp)
            put("hotspotIp", hotspotIp)
            put("allIps", JSONArray(ips))
            put("port", listenPort)
            put("scanning", isScanning.get())
            put("liveSyncEnabled", liveSyncEnabled)
            put("activePeerId", activePeerId)
            put("autoPrintIds", apArr)
            put("peers", peerArr)
            put("localHotspotActive", localHotspotActive)
            put("localHotspotSsid", localHotspotSsid)
            put("localHotspotPass", localHotspotPass)
            put("manualHotspotSsid", manualHotspotSsid)
            put("manualHotspotPass", manualHotspotPass)
            put("qrHasWifi", effectiveSsid.isNotBlank())
            put("effectiveSsid", effectiveSsid)
            put("connectQr", connectQr)
        }
    }

    fun discoverPeers(): Boolean {
        if (isScanning.getAndSet(true)) return true
        emitStatus()

        ioPool.execute {
            try {
                broadcastUdpPresence()
                triggerNsdDiscovery()

                val ips = getLocalLanIpv4Interfaces().map { it.ip }
                val prefixes = ips.mapNotNull { ip -> ip.substringBeforeLast('.', "").takeIf { it.isNotBlank() } }.distinct()
                val myIps = ips.toSet()

                val hotspotCandidates = mutableListOf("192.168.43.1", "192.168.137.1", "192.168.49.1", "192.168.1.1", "192.168.0.1")
                getBoundGatewayIp()?.let { gw -> if (!hotspotCandidates.contains(gw)) hotspotCandidates.add(0, gw) }

                val pool = Executors.newFixedThreadPool(32)
                peers.values.forEach { p ->
                    if (p.ip.isNotBlank()) pool.execute { probeHttpPeer(p.ip, p.port, 900) }
                }
                hotspotCandidates.forEach { ip ->
                    if (!myIps.contains(ip)) pool.execute { probeHttpPeer(ip, DEFAULT_PORT, 450) }
                }

                for (prefix in prefixes) {
                    val gw = "$prefix.1"
                    if (!myIps.contains(gw)) pool.execute { probeHttpPeer(gw, DEFAULT_PORT, 350) }
                    for (host in 2..254) {
                        val ip = "$prefix.$host"
                        if (myIps.contains(ip)) continue
                        pool.execute { probeHttpPeer(ip, DEFAULT_PORT, 260) }
                    }
                }
                pool.shutdown()
                pool.awaitTermination(3800L, TimeUnit.MILLISECONDS)
            } catch (e: Exception) {
                Bridge.log("⚠️ LAN tarama hatası: ${e.message}")
            } finally {
                isScanning.set(false)
                emitStatus()
            }
        }
        return true
    }

    fun connectByIpOrQr(rawInput: String): JSONObject {
        val raw = rawInput.trim()
        var host = ""
        var port = DEFAULT_PORT
        var ssid = ""
        var pass = ""

        when {
            raw.startsWith("WMLAN2|", ignoreCase = true) -> {
                val b64 = raw.substringAfter("|").trim()
                val jsonStr = runCatching {
                    String(Base64.decode(b64, Base64.URL_SAFE or Base64.NO_WRAP), Charsets.UTF_8)
                }.recoverCatching {
                    String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                }.getOrNull()
                val obj = jsonStr?.let { runCatching { JSONObject(it) }.getOrNull() }
                if (obj == null) {
                    return JSONObject().put("ok", false).put("error", "Bağlantı QR kodu okunamadı")
                }
                host = obj.optString("ip", "").trim()
                port = obj.optInt("port", DEFAULT_PORT)
                ssid = obj.optString("ssid", "").trim()
                pass = obj.optString("pass", "")
            }

            raw.startsWith("WMLAN|", ignoreCase = true) -> {
                val parts = raw.split("|")
                host = parts.getOrNull(1)?.trim() ?: ""
                port = parts.getOrNull(2)?.toIntOrNull() ?: DEFAULT_PORT
                ssid = parts.getOrNull(5)?.trim() ?: ""
                pass = parts.getOrNull(6) ?: ""
            }

            raw.contains(":") -> {
                host = raw.substringBefore(":").trim()
                port = raw.substringAfter(":").trim().toIntOrNull() ?: DEFAULT_PORT
            }

            else -> {
                host = raw
            }
        }

        fun completePair(p: PeerInfo, wifiJoined: Boolean): JSONObject {
            savePeerPermanent(p)
            setLiveSync(true, p.deviceId, notifyPeer = false)
            selectActivePeer(p.deviceId)
            return JSONObject().apply {
                put("ok", true)
                put("peer", p.toJson())
                put("liveSyncEnabled", true)
                if (wifiJoined) {
                    put("wifiJoined", true)
                    put("ssid", ssid)
                }
            }
        }

        // 1) Eğer hedef IP halihazırda doğrudan erişilebilir durumdaysa anında bağlan
        if (host.isNotBlank() && !isCarrierOrVpnIp(host)) {
            val direct = probeHttpPeer(host, port, 1200)
            if (direct != null) {
                return completePair(direct, false)
            }
        }

        // 2) QR içinde Wi-Fi / Hotspot SSID bilgisi varsa WifiNetworkSpecifier ile otomatik bağlan
        if (ssid.isNotBlank()) {
            val wifiResult = connectViaWifiSpecifierAndProbe(ssid, pass, host, port)
            if (wifiResult != null) {
                return completePair(wifiResult, true)
            }
            return JSONObject().put("ok", false).put(
                "error",
                "\"$ssid\" Wi-Fi ağına bağlanıldı ancak WatchMic uygulaması yanıt vermedi. Karşı telefonda uygulamanın açık ve Hotspot'un aktif olduğundan emin olun."
            )
        }

        if (host.isBlank()) {
            return JSONObject().put("ok", false).put("error", "Karşı cihazda Wi-Fi veya Hotspot IP'si görünmüyor. Hotspot'u açıp QR'ı yenileyin.")
        }

        val info = probeHttpPeer(host, port, 2500)
        return if (info != null) {
            completePair(info, false)
        } else {
            JSONObject().put("ok", false).put(
                "error",
                "$host:$port adresindeki WatchMic uygulamasına ulaşılamadı. İki cihaz aynı Wi-Fi/Hotspot ağında olmalı veya QR'ı Hotspot Wi-Fi bilgisiyle oluşturun."
            )
        }
    }

    private fun connectViaWifiSpecifierAndProbe(ssid: String, pass: String, hintIp: String, hintPort: Int): PeerInfo? {
        val ctx = appContext ?: return null
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null

        releaseBoundNetwork()
        val specBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
        if (pass.isNotBlank()) {
            specBuilder.setWpa2Passphrase(pass)
        }
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specBuilder.build())
            .build()

        val latch = CountDownLatch(1)
        val connectedNet = AtomicReference<Network?>(null)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                connectedNet.set(network)
                boundWifiNetwork = network
                Bridge.log("📶 Hotspot Wi-Fi ağına bağlanıldı: $ssid")
                latch.countDown()
            }

            override fun onUnavailable() {
                Bridge.log("❌ Wi-Fi ağ bağlantısı kullanıcı tarafından reddedildi veya bulunamadı: $ssid")
                latch.countDown()
            }
        }
        wifiNetworkCallback = cb
        runCatching { cm.requestNetwork(req, cb, 25000) }.onFailure { return null }

        runCatching { latch.await(26, TimeUnit.SECONDS) }
        val net = connectedNet.get() ?: return null

        // Bağlanılan Wi-Fi ağının ağ geçidini (Hotspot telefon IP'si) bul ve yokla
        val candidates = linkedSetOf<String>()
        getGatewayIpsForNetwork(cm, net).forEach { candidates.add(it) }
        if (hintIp.isNotBlank() && !isCarrierOrVpnIp(hintIp)) candidates.add(hintIp)
        candidates.add("192.168.43.1")
        candidates.add("192.168.137.1")
        candidates.add("192.168.49.1")

        // DHCP rotalarının tam oturması için kısa bekleme ile birkaç kez dene
        for (attempt in 0 until 4) {
            if (attempt > 0) Thread.sleep(450L)
            getGatewayIpsForNetwork(cm, net).forEach { candidates.add(it) }
            for (cand in candidates) {
                val p = probeHttpPeer(cand, hintPort, 1200)
                if (p != null) {
                    emitStatus()
                    return p
                }
            }
        }
        return null
    }

    private fun releaseBoundNetwork() {
        val ctx = appContext ?: return
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        wifiNetworkCallback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        wifiNetworkCallback = null
        boundWifiNetwork = null
    }

    private fun getGatewayIpsForNetwork(cm: ConnectivityManager, net: Network): List<String> {
        val out = mutableListOf<String>()
        runCatching {
            val lp = cm.getLinkProperties(net) ?: return@runCatching
            lp.dhcpServerAddress?.hostAddress?.let { ip -> if (ip.contains('.')) out.add(ip) }
            for (route in lp.routes) {
                val gw = route.gateway
                if (gw is Inet4Address && !gw.isAnyLocalAddress && !gw.isLoopbackAddress) {
                    gw.hostAddress?.let { ip -> if (!out.contains(ip)) out.add(ip) }
                }
            }
            for (la in lp.linkAddresses) {
                val addr = la.address
                if (addr is Inet4Address && !addr.isLoopbackAddress) {
                    val prefix = addr.hostAddress?.substringBeforeLast('.', "") ?: ""
                    if (prefix.isNotBlank()) {
                        val gw1 = "$prefix.1"
                        if (!out.contains(gw1)) out.add(gw1)
                    }
                }
            }
        }
        return out
    }

    private fun getBoundGatewayIp(): String? {
        val ctx = appContext ?: return null
        val net = boundWifiNetwork ?: return null
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        return getGatewayIpsForNetwork(cm, net).firstOrNull()
    }

    /**
     * B telefonundan A telefonuna yazdırma isteği gönderir.
     */
    fun sendPrintRequest(peerId: String, jobJsonStr: String): JSONObject {
        val peer = resolveTargetPeer(peerId)
            ?: return JSONObject().put("ok", false).put("error", "Hedef cihaz seçili değil veya çevrimdışı")
        val requestId = "pr-" + UUID.randomUUID().toString().replace("-", "").take(10)
        val myIp = pickIpReachableFor(peer.ip)
        val body = JSONObject().apply {
            put("requestId", requestId)
            put("fromDeviceId", deviceId)
            put("fromDeviceName", deviceName)
            put("replyHost", myIp)
            put("replyPort", listenPort)
            put("sentAt", System.currentTimeMillis())
            put("job", JSONObject(jobJsonStr))
        }
        val res = postJson(peer.ip, peer.port, "/print-request", body, 6000)
        return if (res != null && res.optBoolean("ok", false)) {
            JSONObject().apply {
                put("ok", true)
                put("requestId", requestId)
                put("peerName", peer.name)
                put("autoAccepted", res.optBoolean("autoAccepted", false))
            }
        } else {
            JSONObject().apply {
                put("ok", false)
                put("error", res?.optString("error")?.ifBlank { null } ?: "${peer.name} cihazına ulaşılamadı (${peer.ip}:${peer.port})")
            }
        }
    }

    /**
     * A telefonu gelen yazdırma isteğini onaylar veya reddeder; B telefonuna anında yanıt gönderir.
     */
    fun respondPrintRequest(requestId: String, accepted: Boolean, message: String = "") {
        val pending = pendingPrintReplies.remove(requestId) ?: return
        ioPool.execute {
            val host = pending.replyHost.takeIf { it.isNotBlank() }
                ?: peers[pending.fromDeviceId]?.ip
                ?: return@execute
            val port = if (pending.replyPort > 0) pending.replyPort else (peers[pending.fromDeviceId]?.port ?: DEFAULT_PORT)
            val body = JSONObject().apply {
                put("requestId", requestId)
                put("accepted", accepted)
                put("fromDeviceId", deviceId)
                put("fromDeviceName", deviceName)
                put("message", message.ifBlank { if (accepted) "Yazıcıya gönderildi" else "İstek reddedildi" })
            }
            postJson(host, port, "/print-response", body, 4000)
        }
    }

    /**
     * Verileri karşı telefona gönderir (manuel Push veya canlı auto-sync).
     */
    fun pushSyncData(peerId: String, payloadJsonStr: String): JSONObject {
        val peer = resolveTargetPeer(peerId)
            ?: return JSONObject().put("ok", false).put("error", "Eşleşmiş cihaz bulunamadı")
        val payload = runCatching { JSONObject(payloadJsonStr) }.getOrNull()
            ?: return JSONObject().put("ok", false).put("error", "Geçersiz veri paketi")
        val myIp = pickIpReachableFor(peer.ip)
        payload.put("fromDeviceId", deviceId)
        payload.put("fromDeviceName", deviceName)
        payload.put("replyHost", myIp)
        payload.put("replyPort", listenPort)
        payload.put("sentAt", System.currentTimeMillis())

        val res = postJson(peer.ip, peer.port, "/sync-push", payload.apply { put("senderRev", snapshotRev) }, 12000)
        return if (res != null && res.optBoolean("ok", false)) {
            peer.lastSeenMs = System.currentTimeMillis()
            emitStatus()
            JSONObject().put("ok", true).put("peerName", peer.name)
        } else {
            JSONObject().put("ok", false).put("error", res?.optString("error")?.ifBlank { null } ?: "${peer.name} cihazına veri gönderilemedi")
        }
    }

    /**
     * Karşı telefondaki verileri çeker (Pull).
     */
    fun pullSyncData(peerId: String): JSONObject {
        val peer = resolveTargetPeer(peerId)
            ?: return JSONObject().put("ok", false).put("error", "Hedef cihaz seçili değil")
        val res = getJson(peer.ip, peer.port, "/sync-pull?fromId=$deviceId&fromPort=$listenPort", 12000)
        return if (res != null && res.optBoolean("ok", false)) {
            peer.lastSeenMs = System.currentTimeMillis()
            val rev = res.optLong("snapshotRev", 0L)
            if (rev > 0L) {
                peer.snapshotRev = rev
                lastPulledRev[peer.deviceId] = rev
            }
            emitStatus()
            res
        } else {
            JSONObject().put("ok", false).put("error", res?.optString("error")?.ifBlank { null } ?: "${peer.name} cihazından veri alınamadı")
        }
    }

    // ==================== HTTP SUNUCU İŞLEME ====================

    private fun handleTcpClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 12000
            val remoteIp = sock.inetAddress?.hostAddress ?: ""
            val inp = BufferedInputStream(sock.getInputStream())
            val req = readHttpRequest(inp) ?: return

            val path = req.path.substringBefore('?')
            var status = "200 OK"
            val respJson = JSONObject()

            when {
                req.method == "GET" && path == "/ping" -> {
                    fillSelfInfo(respJson)
                    respJson.put("ok", true)
                }

                req.method == "POST" && path == "/print-request" -> {
                    val body = runCatching { JSONObject(req.body) }.getOrNull()
                    if (body == null || !body.has("job")) {
                        status = "400 Bad Request"
                        respJson.put("ok", false).put("error", "Eksik yazdırma verisi")
                    } else {
                        val reqId = body.optString("requestId").ifBlank { UUID.randomUUID().toString() }
                        val fromId = body.optString("fromDeviceId")
                        val fromName = body.optString("fromDeviceName").ifBlank { remoteIp }
                        val replyHost = body.optString("replyHost").ifBlank { remoteIp }
                        val replyPort = body.optInt("replyPort", DEFAULT_PORT)

                        rememberPeerFromMeta(fromId, fromName, replyHost, replyPort)
                        val auto = isAutoPrintAllowed(fromId)
                        if (!auto) {
                            pendingPrintReplies[reqId] = PendingPrintReply(reqId, fromId, fromName, replyHost, replyPort)
                        }
                        notifyAttentionSound()
                        val ev = JSONObject().apply {
                            put("requestId", reqId)
                            put("fromDeviceId", fromId)
                            put("fromDeviceName", fromName)
                            put("fromIp", replyHost)
                            put("autoAccepted", auto)
                            put("job", body.getJSONObject("job"))
                        }
                        dispatchEvent("printRequest", ev)
                        respJson.put("ok", true).put("autoAccepted", auto).put("requestId", reqId)
                    }
                }

                req.method == "POST" && path == "/print-response" -> {
                    val body = runCatching { JSONObject(req.body) }.getOrNull()
                    if (body != null) {
                        dispatchEvent("printResponse", body)
                    }
                    respJson.put("ok", true)
                }

                req.method == "POST" && path == "/pair-hello" -> {
                    val body = runCatching { JSONObject(req.body) }.getOrNull()
                    if (body == null) {
                        status = "400 Bad Request"
                        respJson.put("ok", false)
                    } else {
                        val fromId = body.optString("fromDeviceId")
                        val fromName = body.optString("fromDeviceName").ifBlank { remoteIp }
                        val replyHost = body.optString("replyHost").ifBlank { remoteIp }
                        val replyPort = body.optInt("replyPort", DEFAULT_PORT)
                        val pr = body.optJSONObject("printer")
                        rememberPeerFromMeta(
                            fromId, fromName, replyHost, replyPort,
                            pr?.optBoolean("connected"), pr?.optString("name"), pr?.optString("transport")
                        )
                        peers[fromId]?.let { p ->
                            p.snapshotRev = body.optLong("snapshotRev", p.snapshotRev)
                            savePeerPermanent(p)
                        }
                        if (fromId.isNotBlank() && (activePeerId.isBlank() || peers[activePeerId] == null)) {
                            activePeerId = fromId
                            appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_ACTIVE_PEER, activePeerId)?.apply()
                        }
                        if (body.optBoolean("liveSyncEnabled", false) && fromId.isNotBlank() && (activePeerId == fromId || activePeerId.isBlank())) {
                            setLiveSync(true, fromId, notifyPeer = false)
                        } else {
                            emitStatus()
                        }
                        fillSelfInfo(respJson)
                        respJson.put("ok", true)
                    }
                }

                req.method == "POST" && path == "/sync-control" -> {
                    val body = runCatching { JSONObject(req.body) }.getOrNull()
                    if (body != null) {
                        val fromId = body.optString("fromDeviceId")
                        val fromName = body.optString("fromDeviceName").ifBlank { remoteIp }
                        val replyHost = body.optString("replyHost").ifBlank { remoteIp }
                        val replyPort = body.optInt("replyPort", DEFAULT_PORT)
                        rememberPeerFromMeta(fromId, fromName, replyHost, replyPort)
                        val en = body.optBoolean("enabled", false)
                        if (fromId.isNotBlank()) {
                            setLiveSync(en, fromId, notifyPeer = false)
                            dispatchEvent("liveControl", JSONObject().apply {
                                put("enabled", en)
                                put("fromDeviceId", fromId)
                                put("fromDeviceName", fromName)
                            })
                        }
                    }
                    respJson.put("ok", true)
                }

                req.method == "POST" && path == "/sync-push" -> {
                    val body = runCatching { JSONObject(req.body) }.getOrNull()
                    if (body == null || !body.has("parts")) {
                        status = "400 Bad Request"
                        respJson.put("ok", false).put("error", "Eksik veri paketi")
                    } else {
                        val fromId = body.optString("fromDeviceId")
                        val fromName = body.optString("fromDeviceName").ifBlank { remoteIp }
                        val replyHost = body.optString("replyHost").ifBlank { remoteIp }
                        val replyPort = body.optInt("replyPort", DEFAULT_PORT)
                        rememberPeerFromMeta(fromId, fromName, replyHost, replyPort)
                        val senderRev = body.optLong("senderRev", 0L)
                        if (fromId.isNotBlank() && senderRev > 0L) {
                            lastPulledRev[fromId] = senderRev
                        }

                        if (!body.optBoolean("isLive", false)) {
                            notifyAttentionSound(light = true)
                        }
                        dispatchEvent("syncPush", body)
                        respJson.put("ok", true)
                            .put("deviceId", deviceId)
                            .put("deviceName", deviceName)
                            .put("snapshotRev", snapshotRev)
                    }
                }

                req.method == "GET" && path == "/sync-pull" -> {
                    val snap = runCatching { JSONObject(latestSnapshotJson) }.getOrNull()
                    if (snap == null) {
                        status = "503 Service Unavailable"
                        respJson.put("ok", false).put("error", "Bu cihazda veriler henüz hazırlanıyor")
                    } else {
                        fillSelfInfo(respJson)
                        respJson.put("ok", true)
                        respJson.put("parts", snap)
                    }
                }

                else -> {
                    status = "404 Not Found"
                    respJson.put("ok", false).put("error", "Bilinmeyen uç nokta")
                }
            }

            val bytes = respJson.toString().toByteArray(Charsets.UTF_8)
            val header = ("HTTP/1.1 $status\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
            val out = sock.getOutputStream()
            out.write(header)
            out.write(bytes)
            out.flush()
        }
    }

    private data class HttpRequest(val method: String, val path: String, val body: String)

    private fun readHttpRequest(inp: InputStream): HttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var prev3 = 0; var prev2 = 0; var prev1 = 0
        var totalHeader = 0
        while (totalHeader < 32768) {
            val b = inp.read()
            if (b < 0) return null
            headerBytes.write(b)
            totalHeader++
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
            prev3 = prev2; prev2 = prev1; prev1 = b
        }
        val headerStr = headerBytes.toString("UTF-8")
        val lines = headerStr.split("\r\n")
        val reqLine = lines.firstOrNull()?.split(" ") ?: return null
        if (reqLine.size < 2) return null
        val method = reqLine[0].uppercase()
        val path = reqLine[1]
        var contentLen = 0
        for (line in lines.drop(1)) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                contentLen = line.substring(idx + 1).trim().toIntOrNull()?.coerceIn(0, 16 * 1024 * 1024) ?: 0
            }
        }
        val bodyBytes = ByteArray(contentLen)
        var read = 0
        while (read < contentLen) {
            val n = inp.read(bodyBytes, read, contentLen - read)
            if (n <= 0) break
            read += n
        }
        return HttpRequest(method, path, String(bodyBytes, 0, read, Charsets.UTF_8))
    }

    private fun openBoundSocket(ip: String, port: Int, connectTimeoutMs: Int): Socket {
        val net = boundWifiNetwork
        if (net != null) {
            val s = runCatching { net.socketFactory.createSocket() }.getOrNull()
            if (s != null) {
                try {
                    s.connect(InetSocketAddress(ip, port), connectTimeoutMs)
                    return s
                } catch (e: Exception) {
                    runCatching { s.close() }
                }
            }
        }
        return Socket().apply {
            connect(InetSocketAddress(ip, port), connectTimeoutMs)
        }
    }

    private fun probeHttpPeer(ip: String, port: Int, timeoutMs: Int): PeerInfo? {
        if (ip.isBlank() || isCarrierOrVpnIp(ip)) return null
        val res = getJson(ip, port, "/ping", timeoutMs) ?: return null
        if (!res.optBoolean("ok", false)) return null
        val pid = res.optString("deviceId").takeIf { it.isNotBlank() } ?: return null
        if (pid == deviceId) return null
        val pr = res.optJSONObject("printer")
        val old = peers[pid]
        val info = PeerInfo(
            deviceId = pid,
            name = res.optString("deviceName").ifBlank { ip },
            ip = ip,
            port = res.optInt("port", port),
            printerConnected = pr?.optBoolean("connected", false) == true,
            printerName = pr?.optString("name", "") ?: "",
            printerTransport = pr?.optString("transport", "") ?: "",
            lastSeenMs = System.currentTimeMillis(),
            saved = old?.saved == true,
            snapshotRev = res.optLong("snapshotRev", old?.snapshotRev ?: 0L)
        )
        val changed = old == null || old.ip != info.ip || old.name != info.name ||
            old.printerConnected != info.printerConnected || old.printerName != info.printerName
        peers[pid] = info
        if (changed) emitStatus()
        return info
    }

    private fun getJson(ip: String, port: Int, path: String, timeoutMs: Int): JSONObject? {
        return try {
            openBoundSocket(ip, port, timeoutMs).use { sock ->
                sock.soTimeout = maxOf(timeoutMs, 6000)
                val req = ("GET $path HTTP/1.1\r\nHost: $ip:$port\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
                val out = sock.getOutputStream()
                out.write(req)
                out.flush()
                parseHttpJsonResponse(BufferedInputStream(sock.getInputStream()))
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun postJson(ip: String, port: Int, path: String, body: JSONObject, timeoutMs: Int): JSONObject? {
        return try {
            val bodyBytes = body.toString().toByteArray(Charsets.UTF_8)
            openBoundSocket(ip, port, 3000).use { sock ->
                sock.soTimeout = timeoutMs
                val hdr = ("POST $path HTTP/1.1\r\n" +
                    "Host: $ip:$port\r\n" +
                    "Content-Type: application/json; charset=utf-8\r\n" +
                    "Content-Length: ${bodyBytes.size}\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(Charsets.UTF_8)
                val out = sock.getOutputStream()
                out.write(hdr)
                out.write(bodyBytes)
                out.flush()
                parseHttpJsonResponse(BufferedInputStream(sock.getInputStream()))
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun parseHttpJsonResponse(inp: InputStream): JSONObject? {
        val headerBytes = ByteArrayOutputStream()
        var prev3 = 0; var prev2 = 0; var prev1 = 0
        var total = 0
        while (total < 16384) {
            val b = inp.read()
            if (b < 0) break
            headerBytes.write(b)
            total++
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
            prev3 = prev2; prev2 = prev1; prev1 = b
        }
        val hdr = headerBytes.toString("UTF-8")
        var contentLen = -1
        for (line in hdr.split("\r\n")) {
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                contentLen = line.substring(idx + 1).trim().toIntOrNull() ?: -1
            }
        }
        val bodyBuf = ByteArrayOutputStream()
        if (contentLen >= 0) {
            val buf = ByteArray(4096)
            var rem = contentLen
            while (rem > 0) {
                val n = inp.read(buf, 0, minOf(buf.size, rem))
                if (n <= 0) break
                bodyBuf.write(buf, 0, n)
                rem -= n
            }
        } else {
            inp.copyTo(bodyBuf)
        }
        val text = bodyBuf.toString("UTF-8").trim()
        return if (text.isNotEmpty()) runCatching { JSONObject(text) }.getOrNull() else null
    }

    // ==================== UDP BROADCAST + mDNS + KALP ATIŞI ====================

    private fun startUdpResponder() {
        ioPool.execute {
            try {
                val sock = DatagramSocket(UDP_PORT).apply {
                    reuseAddress = true
                    broadcast = true
                }
                udpSocket = sock
                val buf = ByteArray(2048)
                while (running.get() && !sock.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    val obj = runCatching { JSONObject(msg) }.getOrNull() ?: continue
                    if (obj.optString("proto") != "wm-lan-1") continue
                    val pid = obj.optString("deviceId")
                    if (pid.isBlank() || pid == deviceId) continue
                    val senderIp = pkt.address?.hostAddress ?: continue
                    if (isCarrierOrVpnIp(senderIp)) continue
                    val port = obj.optInt("port", DEFAULT_PORT)
                    rememberPeerFromMeta(
                        pid,
                        obj.optString("deviceName").ifBlank { senderIp },
                        senderIp,
                        port,
                        obj.optBoolean("printerConnected", false),
                        obj.optString("printerName", ""),
                        obj.optString("printerTransport", "")
                    )
                    if (obj.optString("type") == "discover") {
                        val reply = buildUdpPresenceBytes("hello")
                        runCatching { sock.send(DatagramPacket(reply, reply.size, pkt.address, UDP_PORT)) }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun buildUdpPresenceBytes(type: String): ByteArray {
        val ps = PrinterManager.getStatusJson()
        val obj = JSONObject().apply {
            put("proto", "wm-lan-1")
            put("type", type)
            put("deviceId", deviceId)
            put("deviceName", deviceName)
            put("port", listenPort)
            put("printerConnected", ps.optBoolean("connected", false))
            put("printerName", ps.optString("name", ""))
            put("printerTransport", ps.optString("transport", ""))
        }
        return obj.toString().toByteArray(Charsets.UTF_8)
    }

    private fun broadcastUdpPresence() {
        ioPool.execute {
            try {
                val bytes = buildUdpPresenceBytes("discover")
                DatagramSocket().use { s ->
                    s.broadcast = true
                    runCatching { s.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("255.255.255.255"), UDP_PORT)) }
                    val ifaces = NetworkInterface.getNetworkInterfaces()
                    while (ifaces != null && ifaces.hasMoreElements()) {
                        val ni = ifaces.nextElement()
                        if (!ni.isUp || ni.isLoopback || isIgnoredInterface(ni.name)) continue
                        for (ia in ni.interfaceAddresses) {
                            val bc = ia.broadcast ?: continue
                            runCatching { s.send(DatagramPacket(bytes, bytes.size, bc, UDP_PORT)) }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun registerNsd(ctx: Context, port: Int) {
        try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("watchmic_lan_sync")?.apply {
                setReferenceCounted(false)
                acquire()
            }
            val nm = (ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager)?.also { nsdManager = it } ?: return
            val info = NsdServiceInfo().apply {
                serviceName = "WatchMic-${deviceId.takeLast(4)}"
                serviceType = NSD_TYPE
                setPort(port)
            }
            val reg = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(nsdServiceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                override fun onServiceUnregistered(arg0: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            nsdRegListener = reg
            nm.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg)
        } catch (_: Exception) {}
    }

    private fun triggerNsdDiscovery() {
        val nm = nsdManager ?: return
        runCatching { nsdDiscListener?.let { nm.stopServiceDiscovery(it) } }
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
                        override fun onResolveFailed(si: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(si: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val ip = si.host?.hostAddress ?: return
                            val port = if (si.port > 0) si.port else DEFAULT_PORT
                            ioPool.execute { probeHttpPeer(ip, port, 1200) }
                        }
                    })
                }
            }
        }
        nsdDiscListener = dl
        runCatching { nm.discoverServices(NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, dl) }
    }

    private fun stopNsd() {
        val nm = nsdManager ?: return
        runCatching { nsdRegListener?.let { nm.unregisterService(it) } }
        runCatching { nsdDiscListener?.let { nm.stopServiceDiscovery(it) } }
        nsdRegListener = null
        nsdDiscListener = null
    }

    private fun startHeartbeatLoop() {
        ioPool.execute {
            while (running.get()) {
                try {
                    val delayMs = if (liveSyncEnabled && activePeerId.isNotBlank()) 1200L else 6000L
                    Thread.sleep(delayMs)
                    if (!running.get()) break
                    val targets = peers.values.filter {
                        (it.deviceId == activePeerId || it.saved || System.currentTimeMillis() - it.lastSeenMs < 45000L) &&
                            it.ip.isNotBlank() && !isCarrierOrVpnIp(it.ip)
                    }
                    targets.forEach { p ->
                        val updated = probeHttpPeer(p.ip, p.port, 1200)
                        if (updated != null && liveSyncEnabled && updated.deviceId == activePeerId && updated.snapshotRev > 0L) {
                            val prevRev = lastPulledRev[updated.deviceId] ?: 0L
                            if (updated.snapshotRev != prevRev) {
                                val pulled = getJson(updated.ip, updated.port, "/sync-pull?fromId=$deviceId&fromPort=$listenPort", 6000)
                                if (pulled != null && pulled.optBoolean("ok", false) && pulled.has("parts")) {
                                    lastPulledRev[updated.deviceId] = updated.snapshotRev
                                    pulled.put("isLive", true)
                                    pulled.put("fromDeviceId", updated.deviceId)
                                    pulled.put("fromDeviceName", updated.name)
                                    dispatchEvent("syncPush", pulled)
                                }
                            }
                        }
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {}
            }
        }
    }

    // ==================== YEREL IP & ARAYÜZ FİLTRESİ ====================

    private fun isIgnoredInterface(name: String?): Boolean {
        val n = (name ?: "").lowercase()
        return n.startsWith("rmnet") ||
            n.startsWith("ccmni") ||
            n.startsWith("wwan") ||
            n.startsWith("tun") ||
            n.startsWith("ppp") ||
            n.startsWith("dummy") ||
            n.startsWith("v4-") ||
            n.startsWith("clat") ||
            n.startsWith("r_rmnet")
    }

    private fun isHotspotInterface(name: String?, ip: String): Boolean {
        val n = (name ?: "").lowercase()
        return n.startsWith("ap") ||
            n.startsWith("swlan") ||
            n.startsWith("softap") ||
            n == "wlan1" ||
            n == "wlan2" ||
            n.startsWith("p2p") ||
            ip.startsWith("192.168.43.") ||
            ip.startsWith("192.168.137.") ||
            ip.startsWith("192.168.49.")
    }

    private fun isCarrierOrVpnIp(ip: String): Boolean {
        val ifaces = runCatching { NetworkInterface.getNetworkInterfaces() }.getOrNull() ?: return false
        while (ifaces.hasMoreElements()) {
            val ni = ifaces.nextElement()
            val addrs = ni.inetAddresses
            while (addrs.hasMoreElements()) {
                val a = addrs.nextElement()
                if (a is Inet4Address && a.hostAddress == ip && isIgnoredInterface(ni.name)) {
                    return true
                }
            }
        }
        return false
    }

    private fun getLocalLanIpv4Interfaces(): List<LocalIfaceIp> {
        val out = mutableListOf<LocalIfaceIp>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback || isIgnoredInterface(ni.name)) continue
                val addrs = ni.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) {
                        val ip = a.hostAddress ?: continue
                        val isLan = ip.startsWith("192.168.") || ip.startsWith("10.") || isRfc172Private(ip)
                        if (isLan && out.none { it.ip == ip }) {
                            out.add(LocalIfaceIp(ni.name ?: "", ip, isHotspotInterface(ni.name, ip)))
                        }
                    }
                }
            }
        }
        return out
    }

    private fun isRfc172Private(ip: String): Boolean {
        if (!ip.startsWith("172.")) return false
        val second = ip.split('.').getOrNull(1)?.toIntOrNull() ?: return false
        return second in 16..31
    }

    private fun pickBestLocalIp(list: List<LocalIfaceIp>): String {
        return list.firstOrNull { it.isHotspot }?.ip
            ?: list.firstOrNull { it.iface.startsWith("wlan", ignoreCase = true) && it.ip.startsWith("192.168.") }?.ip
            ?: list.firstOrNull { it.ip.startsWith("192.168.") }?.ip
            ?: list.firstOrNull { it.iface.startsWith("wlan", ignoreCase = true) || it.iface.startsWith("eth", ignoreCase = true) }?.ip
            ?: list.firstOrNull()?.ip
            ?: ""
    }

    private fun pickIpReachableFor(targetIp: String): String {
        val list = getLocalLanIpv4Interfaces()
        val prefix = targetIp.substringBeforeLast('.', "")
        if (prefix.isNotBlank()) {
            list.firstOrNull { it.ip.startsWith("$prefix.") }?.ip?.let { return it }
        }
        return pickBestLocalIp(list)
    }

    private fun resolveTargetPeer(peerId: String): PeerInfo? {
        val id = peerId.ifBlank { activePeerId }
        return if (id.isNotBlank()) peers[id] else peers.values.maxByOrNull { it.lastSeenMs }
    }

    private fun rememberPeerFromMeta(
        id: String,
        name: String,
        ip: String,
        port: Int,
        printerConn: Boolean? = null,
        printerName: String? = null,
        printerTr: String? = null
    ) {
        if (id.isBlank() || ip.isBlank() || id == deviceId || isCarrierOrVpnIp(ip)) return
        val old = peers[id]
        val info = PeerInfo(
            deviceId = id,
            name = name.ifBlank { old?.name ?: ip },
            ip = ip,
            port = if (port > 0) port else (old?.port ?: DEFAULT_PORT),
            printerConnected = printerConn ?: old?.printerConnected ?: false,
            printerName = printerName ?: old?.printerName ?: "",
            printerTransport = printerTr ?: old?.printerTransport ?: "",
            lastSeenMs = System.currentTimeMillis(),
            snapshotRev = old?.snapshotRev ?: 0L,
            saved = old?.saved == true
        )
        peers[id] = info
        if (printerConn == null && old == null) {
            ioPool.execute { probeHttpPeer(ip, info.port, 1200) }
        } else {
            emitStatus()
        }
    }

    private fun savePeerPermanent(peer: PeerInfo) {
        peer.saved = true
        peers[peer.deviceId] = peer
        persistSavedPeers()
    }

    private fun persistSavedPeers() {
        val arr = JSONArray()
        peers.values.filter { it.saved && it.ip.isNotBlank() && !isCarrierOrVpnIp(it.ip) }.forEach { arr.put(it.toJson()) }
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.edit()?.putString(KEY_SAVED, arr.toString())?.apply()
    }

    private fun loadSavedPeers(ctx: Context) {
        runCatching {
            val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_SAVED, "[]") ?: "[]"
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("deviceId").takeIf { it.isNotBlank() } ?: continue
                val ip = o.optString("ip", "")
                if (ip.isBlank() || isCarrierOrVpnIp(ip)) continue
                peers[id] = PeerInfo(
                    deviceId = id,
                    name = o.optString("name", "Kayıtlı Cihaz"),
                    ip = ip,
                    port = o.optInt("port", DEFAULT_PORT),
                    saved = true,
                    lastSeenMs = 0L
                )
            }
        }
    }

    private fun fillSelfInfo(obj: JSONObject) {
        val ps = PrinterManager.getStatusJson()
        obj.put("deviceId", deviceId)
        obj.put("deviceName", deviceName)
        obj.put("ip", pickBestLocalIp(getLocalLanIpv4Interfaces()))
        obj.put("port", listenPort)
        obj.put("liveSyncEnabled", liveSyncEnabled)
        obj.put("snapshotRev", snapshotRev)
        obj.put("printer", JSONObject().apply {
            put("connected", ps.optBoolean("connected", false))
            put("name", ps.optString("name", ""))
            put("address", ps.optString("address", ""))
            put("transport", ps.optString("transport", ""))
            put("protocol", ps.optString("protocol", ""))
        })
    }

    private fun notifyAttentionSound(light: Boolean = false) {
        val ctx = appContext ?: return
        ioPool.execute {
            runCatching {
                val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, if (light) 45 else 80)
                tg.startTone(if (light) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP2, if (light) 120 else 280)
                mainHandler.postDelayed({ runCatching { tg.release() } }, 450)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    vm?.defaultVibrator?.vibrate(VibrationEffect.createOneShot(if (light) 50L else 180L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        v?.vibrate(VibrationEffect.createOneShot(if (light) 50L else 180L, VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        @Suppress("DEPRECATION")
                        v?.vibrate(if (light) 50L else 180L)
                    }
                }
            }
        }
    }

    @Volatile private var lastNotifSig: String = ""

    private fun updateForegroundNotification() {
        val ctx = appContext ?: return
        val peer = if (activePeerId.isNotBlank()) peers[activePeerId] else null
        val shouldShow = running.get() && (
            localHotspotActive ||
                boundWifiNetwork != null ||
                liveSyncEnabled ||
                (peer != null && peer.isOnline())
            )
        if (!shouldShow) {
            if (lastNotifSig.isNotEmpty()) {
                lastNotifSig = ""
                LanSyncService.stop(ctx)
            }
            return
        }
        val title = when {
            peer != null && peer.isOnline() -> "Bağlı: ${peer.name}"
            localHotspotActive && localHotspotSsid.isNotBlank() -> "Hotspot Açık: $localHotspotSsid"
            peer != null -> "Eşleşmiş Cihaz: ${peer.name}"
            else -> "Manav Ağ Bağlantısı Aktif"
        }
        val parts = mutableListOf<String>()
        if (liveSyncEnabled) parts.add("Canlı Eşitleme Açık")
        if (peer != null && peer.printerConnected) parts.add("Yazıcı: ${peer.printerName.ifBlank { "Hazır" }}")
        if (localHotspotActive && localHotspotSsid.isNotBlank()) parts.add("Hotspot: $localHotspotSsid")
        else if (peer != null && peer.ip.isNotBlank()) parts.add("${peer.ip}:${peer.port}")
        val text = parts.joinToString(" · ").ifBlank { "Bağlantı arka planda korunuyor" }
        val canSync = peer != null && peer.ip.isNotBlank()
        val sig = "$title|$text|$canSync"
        if (sig != lastNotifSig) {
            lastNotifSig = sig
            LanSyncService.startOrUpdate(ctx, title, text, canSync)
        }
    }

    private fun emitStatus() {
        updateForegroundNotification()
        dispatchEvent("status", getStatusJson())
    }

    private fun dispatchEvent(type: String, payload: JSONObject) {
        val l = uiListener ?: return
        mainHandler.post { l.onLanEvent(type, payload) }
    }
}
