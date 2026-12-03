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
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 7 günlük dönüşümlü yerel dosya yedeği (internal backups/ + Scoped Storage Documents/WatchMic/).
 */
object AutoBackupManager {
    private const val DIR_NAME = "backups"
    private const val MAX_DAYS = 7
    private const val MIN_INTERVAL_MS = 4_000L
    @Volatile private var lastWriteMs = 0L
    private val ioLock = Any()

    private fun backupDir(ctx: Context): File {
        val dir = File(ctx.filesDir, DIR_NAME)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun todayTag(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    fun saveSnapshot(ctx: Context, rawJson: String, force: Boolean = false): JSONObject {
        val now = System.currentTimeMillis()
        if (!force && now - lastWriteMs < MIN_INTERVAL_MS) {
            return JSONObject().put("ok", true).put("throttled", true)
        }
        synchronized(ioLock) {
            return try {
                if (rawJson.isBlank() || rawJson.length < 10) {
                    return JSONObject().put("ok", false).put("error", "Boş yedek")
                }
                val dir = backupDir(ctx)
                val todayFile = File(dir, "watchmic-${todayTag()}.json")
                val latestFile = File(dir, "watchmic-latest.json")
                todayFile.writeText(rawJson, Charsets.UTF_8)
                latestFile.writeText(rawJson, Charsets.UTF_8)
                lastWriteMs = now
                pruneOldBackups(dir)

                var docsPath = ""
                if (force) {
                    docsPath = mirrorToDocuments(ctx, todayFile.name, rawJson)
                } else {
                    val prefs = ctx.getSharedPreferences("wm", Context.MODE_PRIVATE)
                    val lastDocsDay = prefs.getString("last_docs_backup_day", "")
                    if (lastDocsDay != todayTag()) {
                        docsPath = mirrorToDocuments(ctx, todayFile.name, rawJson)
                        if (docsPath.isNotBlank()) {
                            prefs.edit().putString("last_docs_backup_day", todayTag()).apply()
                        }
                    }
                }

                JSONObject().apply {
                    put("ok", true)
                    put("file", todayFile.name)
                    put("size", rawJson.length)
                    put("docsPath", docsPath)
                    put("count", listBackups(ctx).length())
                }
            } catch (e: Exception) {
                Bridge.log("Yedekleme hatası: ${e.message}")
                JSONObject().put("ok", false).put("error", e.message ?: "Hata")
            }
        }
    }

    private fun pruneOldBackups(dir: File) {
        val dated = dir.listFiles { _, name ->
            name.startsWith("watchmic-20") && name.endsWith(".json")
        }?.sortedByDescending { it.name } ?: return
        if (dated.size > MAX_DAYS) {
            dated.drop(MAX_DAYS).forEach { runCatching { it.delete() } }
        }
    }

    private fun mirrorToDocuments(ctx: Context, fileName: String, content: String): String {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = ctx.contentResolver
                val relPath = Environment.DIRECTORY_DOCUMENTS + "/WatchMic"
                // Aynı gün varsa eskiyi sil
                runCatching {
                    resolver.delete(
                        MediaStore.Files.getContentUri("external"),
                        "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?",
                        arrayOf(fileName, "$relPath/")
                    )
                }
                val cv = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                }
                val uri = resolver.insert(MediaStore.Files.getContentUri("external"), cv) ?: return ""
                resolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                "$relPath/$fileName"
            } else {
                @Suppress("DEPRECATION")
                val docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
                val targetDir = File(docs, "WatchMic")
                if (!targetDir.exists()) targetDir.mkdirs()
                val f = File(targetDir, fileName)
                f.writeText(content, Charsets.UTF_8)
                f.absolutePath
            }
        } catch (e: Exception) {
            // İzin veya depolama kısıtında dahili yedek yine de güvenle tutulur
            try {
                val appDocs = ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                if (appDocs != null) {
                    val d = File(appDocs, "WatchMic")
                    if (!d.exists()) d.mkdirs()
                    val f = File(d, fileName)
                    f.writeText(content, Charsets.UTF_8)
                    f.absolutePath
                } else ""
            } catch (_: Exception) { "" }
        }
    }

    fun listBackups(ctx: Context): JSONArray {
        val arr = JSONArray()
        val files = backupDir(ctx).listFiles { _, name ->
            name.startsWith("watchmic-") && name.endsWith(".json")
        }?.sortedByDescending { it.lastModified() } ?: return arr
        for (f in files) {
            arr.put(JSONObject().apply {
                put("name", f.name)
                put("size", f.length())
                put("modified", f.lastModified())
                put("isLatest", f.name == "watchmic-latest.json")
            })
        }
        return arr
    }

    fun readBackup(ctx: Context, name: String): String? {
        if (!name.matches(Regex("^watchmic-[a-zA-Z0-9_-]+\\.json$"))) return null
        val f = File(backupDir(ctx), name)
        if (!f.exists() || !f.isFile) return null
        return runCatching { f.readText(Charsets.UTF_8) }.getOrNull()
    }
}

/**
 * A4 / A5 Vektör PDF Belge Oluşturucu + Wi-Fi IPP (Port 631) + Android PrintManager Yazdırma Köprüsü.
 */
object DocumentPrintHelper {

    fun buildPdfBytes(docJson: String, format: String = "A4", settings: PrinterEngine.PrinterSettings): ByteArray {
        val spec = runCatching { JSONObject(docJson) }.getOrElse { JSONObject() }
        val isA5 = format.equals("A5", ignoreCase = true)
        val pageW = if (isA5) 420 else 595
        val pageH = if (isA5) 595 else 842
        val margin = if (isA5) 26f else 36f
        val contentW = pageW - margin * 2f

        val pdf = PdfDocument()
        var pageNo = 1
        var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create())
        var canvas = page.canvas

        val bgWhite = Paint().apply { color = Color.WHITE }
        val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; typeface = Typeface.DEFAULT }
        val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 96, 92) }
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 206, 202); strokeWidth = 0.8f }
        val headerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(235, 242, 237) }

        canvas.drawRect(0f, 0f, pageW.toFloat(), pageH.toFloat(), bgWhite)

        var y = margin

        fun newPage() {
            // Sayfa altı numarası
            mutedPaint.textSize = 8.5f
            mutedPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText("Sayfa $pageNo", pageW - margin, pageH - margin * 0.45f, mutedPaint)
            mutedPaint.textAlign = Paint.Align.LEFT
            pdf.finishPage(page)
            pageNo++
            page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create())
            canvas = page.canvas
            canvas.drawRect(0f, 0f, pageW.toFloat(), pageH.toFloat(), bgWhite)
            y = margin
        }

        fun ensureSpace(need: Float) {
            if (y + need > pageH - margin * 1.15f) newPage()
        }

        // Logo + İşletme Başlığı
        val shopName = spec.optString("shopName").ifBlank { settings.shopName }.ifBlank { "MANAV" }
        val shopPhone = spec.optString("shopPhone").ifBlank { settings.shopPhone }
        val shopAddr = spec.optString("shopAddress").ifBlank { settings.shopAddress }
        val logoB64 = spec.optString("shopLogoBase64").ifBlank { settings.shopLogoBase64 }

        var logoOffset = 0f
        if (logoB64.isNotBlank()) {
            runCatching {
                val cleanB64 = logoB64.substringAfter("base64,").ifBlank { logoB64 }
                val bytes = Base64.decode(cleanB64, Base64.DEFAULT)
                val logoBmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (logoBmp != null) {
                    val box = if (isA5) 36f else 44f
                    val aspect = logoBmp.width.toFloat() / logoBmp.height.coerceAtLeast(1)
                    val dstW = (box * aspect).coerceAtMost(box * 1.6f)
                    val dst = android.graphics.RectF(margin, y, margin + dstW, y + box)
                    canvas.drawBitmap(logoBmp, null, dst, null)
                    logoOffset = dstW + 10f
                }
            }
        }

        boldPaint.textSize = if (isA5) 14f else 17f
        canvas.drawText(shopName, margin + logoOffset, y + (if (isA5) 14f else 17f), boldPaint)

        var subY = y + (if (isA5) 26f else 31f)
        val infoParts = listOf(shopPhone, shopAddr).filter { it.isNotBlank() }.joinToString(" · ")
        if (infoParts.isNotBlank()) {
            mutedPaint.textSize = if (isA5) 8.5f else 9.5f
            canvas.drawText(infoParts, margin + logoOffset, subY, mutedPaint)
            subY += 12f
        }

        // Sağ üst belge tarihi/başlığı
        val title = spec.optString("title", "MANAV BELGESİ")
        val subtitle = spec.optString("subtitle", "")
        boldPaint.textSize = if (isA5) 11f else 13f
        boldPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText(title, pageW - margin, y + 14f, boldPaint)
        boldPaint.textAlign = Paint.Align.LEFT
        if (subtitle.isNotBlank()) {
            mutedPaint.textSize = if (isA5) 8.5f else 9.5f
            mutedPaint.textAlign = Paint.Align.RIGHT
            canvas.drawText(subtitle, pageW - margin, y + 27f, mutedPaint)
            mutedPaint.textAlign = Paint.Align.LEFT
        }

        y = maxOf(subY + 4f, y + (if (logoOffset > 0f) 46f else 34f))
        canvas.drawLine(margin, y, pageW - margin, y, Paint().apply { color = Color.rgb(29, 107, 68); strokeWidth = 1.6f })
        y += 12f

        // Meta kutusu
        val metaArr = spec.optJSONArray("meta")
        if (metaArr != null && metaArr.length() > 0) {
            inkPaint.textSize = if (isA5) 9f else 10f
            for (i in 0 until metaArr.length()) {
                val line = metaArr.optString(i)
                if (line.isNotBlank()) {
                    ensureSpace(14f)
                    canvas.drawText(line, margin, y + 10f, inkPaint)
                    y += 13f
                }
            }
            y += 6f
        }

        // Etiket kartları (Toplu A4/A5 etiket ızgarası)
        val labelCards = spec.optJSONArray("labelCards")
        if (labelCards != null && labelCards.length() > 0) {
            val cols = if (isA5) 2 else 3
            val gap = 8f
            val cardW = (contentW - gap * (cols - 1)) / cols
            val cardH = if (isA5) 92f else 104f
            var idx = 0
            while (idx < labelCards.length()) {
                ensureSpace(cardH + gap)
                for (c in 0 until cols) {
                    if (idx >= labelCards.length()) break
                    val item = labelCards.getJSONObject(idx++)
                    val x0 = margin + c * (cardW + gap)
                    canvas.drawRoundRect(x0, y, x0 + cardW, y + cardH, 6f, 6f, linePaint.apply { style = Paint.Style.STROKE })
                    boldPaint.textSize = if (isA5) 9.5f else 10.5f
                    val nm = item.optString("name", "").take(22)
                    canvas.drawText(nm, x0 + 7f, y + 16f, boldPaint)
                    mutedPaint.textSize = 8f
                    canvas.drawText("PLU ${item.optString("plu", "-")} · ${item.optString("kl", "")}", x0 + 7f, y + 29f, mutedPaint)
                    val bc = item.optString("barcode", "")
                    if (bc.isNotBlank()) canvas.drawText(bc, x0 + 7f, y + 41f, mutedPaint)
                    val qrB64 = item.optString("qrBase64", "")
                    if (qrB64.isNotBlank()) {
                        runCatching {
                            val raw = Base64.decode(qrB64.substringAfter("base64,"), Base64.DEFAULT)
                            val qb = BitmapFactory.decodeByteArray(raw, 0, raw.size)
                            if (qb != null) {
                                val qs = cardH - 46f
                                val qx = x0 + cardW - qs - 7f
                                val qy = y + 40f
                                canvas.drawBitmap(qb, null, android.graphics.RectF(qx, qy, qx + qs, qy + qs), null)
                            }
                        }
                    }
                    val price = item.optString("price", "")
                    if (price.isNotBlank()) {
                        boldPaint.textSize = 11f
                        canvas.drawText(price, x0 + 7f, y + cardH - 12f, boldPaint)
                    }
                }
                y += cardH + gap
            }
            linePaint.style = Paint.Style.FILL_AND_STROKE
        }

        // Bölümler / Tablolar
        val sections = spec.optJSONArray("sections")
        if (sections != null) {
            for (si in 0 until sections.length()) {
                val sec = sections.getJSONObject(si)
                val secHeading = sec.optString("heading", "")
                val rows = sec.optJSONArray("rows") ?: JSONArray()
                ensureSpace(34f)
                if (secHeading.isNotBlank()) {
                    boldPaint.textSize = if (isA5) 10.5f else 11.5f
                    canvas.drawText(secHeading, margin, y + 12f, boldPaint)
                    y += 17f
                }

                // Tablo başlık şeridi
                val rowH = if (isA5) 17f else 19f
                canvas.drawRect(margin, y, pageW - margin, y + rowH, headerFill)
                boldPaint.textSize = if (isA5) 8.5f else 9.2f
                canvas.drawText("ÜRÜN / AÇIKLAMA", margin + 6f, y + rowH - 5f, boldPaint)
                boldPaint.textAlign = Paint.Align.RIGHT
                canvas.drawText("MİKTAR / DETAY", pageW - margin - 6f, y + rowH - 5f, boldPaint)
                boldPaint.textAlign = Paint.Align.LEFT
                y += rowH + 2f

                inkPaint.textSize = if (isA5) 9f else 10f
                mutedPaint.textSize = if (isA5) 8f else 8.5f
                for (ri in 0 until rows.length()) {
                    val row = rows.getJSONObject(ri)
                    val left = row.optString("left", "")
                    val right = row.optString("right", "")
                    val sub = row.optString("sub", "")
                    val needH = if (sub.isNotBlank()) rowH + 11f else rowH
                    ensureSpace(needH)
                    canvas.drawText(left.take(if (isA5) 36 else 50), margin + 6f, y + 13f, inkPaint)
                    boldPaint.textSize = if (isA5) 9f else 10f
                    boldPaint.textAlign = Paint.Align.RIGHT
                    canvas.drawText(right, pageW - margin - 6f, y + 13f, boldPaint)
                    boldPaint.textAlign = Paint.Align.LEFT
                    if (sub.isNotBlank()) {
                        canvas.drawText(sub.take(if (isA5) 45 else 68), margin + 10f, y + 24f, mutedPaint)
                    }
                    y += needH
                    canvas.drawLine(margin, y, pageW - margin, y, linePaint)
                }
                y += 10f
            }
        }

        // Toplamlar
        val totals = spec.optJSONArray("totals")
        if (totals != null && totals.length() > 0) {
            ensureSpace(totals.length() * 16f + 16f)
            canvas.drawRect(margin, y, pageW - margin, y + totals.length() * 16f + 10f, headerFill)
            y += 14f
            boldPaint.textSize = if (isA5) 9.5f else 10.5f
            for (ti in 0 until totals.length()) {
                val tl = totals.getJSONObject(ti)
                canvas.drawText(tl.optString("label", ""), margin + 8f, y, boldPaint)
                boldPaint.textAlign = Paint.Align.RIGHT
                canvas.drawText(tl.optString("value", ""), pageW - margin - 8f, y, boldPaint)
                boldPaint.textAlign = Paint.Align.LEFT
                y += 16f
            }
            y += 8f
        }

        // Alt not / imza
        val footer = spec.optString("footer").ifBlank { settings.receiptFooter }
        if (footer.isNotBlank()) {
            ensureSpace(22f)
            mutedPaint.textSize = if (isA5) 8.5f else 9.5f
            canvas.drawText(footer, margin, y + 12f, mutedPaint)
        }

        mutedPaint.textSize = 8.5f
        mutedPaint.textAlign = Paint.Align.RIGHT
        canvas.drawText("Sayfa $pageNo", pageW - margin, pageH - margin * 0.45f, mutedPaint)
        mutedPaint.textAlign = Paint.Align.LEFT
        pdf.finishPage(page)

        val baos = ByteArrayOutputStream()
        pdf.writeTo(baos)
        pdf.close()
        return baos.toByteArray()
    }

    /**
     * Android Sistem Yazıcısı (Wi-Fi / IPP / Mopria / USB-OTG / PDF Kaydet) üzerinden A4 / A5 baskı başlatır.
     */
    fun printWithSystemManager(activity: android.app.Activity, title: String, pdfBytes: ByteArray, format: String) {
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as? PrintManager
            ?: throw IllegalStateException("Android PrintManager kullanılamıyor")
        val isA5 = format.equals("A5", ignoreCase = true)
        val attrs = PrintAttributes.Builder()
            .setMediaSize(if (isA5) PrintAttributes.MediaSize.ISO_A5 else PrintAttributes.MediaSize.ISO_A4)
            .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()

        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?,
                newAttributes: PrintAttributes,
                cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback,
                extras: Bundle?
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onLayoutCancelled()
                    return
                }
                val info = PrintDocumentInfo.Builder(
                    title.replace(Regex("[^a-zA-Z0-9çğıöşüÇĞİÖŞÜ _-]"), "_").ifBlank { "Manav_Belge" } + ".pdf"
                ).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build()
                callback.onLayoutFinished(info, true)
            }

            override fun onWrite(
                pages: Array<PageRange>,
                destination: ParcelFileDescriptor,
                cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback
            ) {
                if (cancellationSignal?.isCanceled == true) {
                    callback.onWriteCancelled()
                    return
                }
                try {
                    FileOutputStream(destination.fileDescriptor).use { out ->
                        out.write(pdfBytes)
                        out.flush()
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }
        }
        pm.print(title, adapter, attrs)
    }

    /**
     * Doğrudan Wi-Fi / LAN IPP yazıcıya (port 631, application/pdf) PDF gönderir (kapalı ağlarda internetsiz).
     */
    fun sendIppPdfJob(ip: String, port: Int = 631, jobTitle: String, pdfBytes: ByteArray): Pair<Boolean, String> {
        return try {
            val uriStr = "ipp://$ip:$port/ipp/print"
            val req = ByteArrayOutputStream()
            val dos = DataOutputStream(req)
            // IPP 1.1 Print-Job (0x0002), request-id=1
            dos.writeByte(0x01); dos.writeByte(0x01)
            dos.writeShort(0x0002)
            dos.writeInt(1)
            dos.writeByte(0x01) // operation-attributes-tag
            fun writeAttr(tag: Int, name: String, value: String) {
                val nb = name.toByteArray(Charsets.UTF_8)
                val vb = value.toByteArray(Charsets.UTF_8)
                dos.writeByte(tag)
                dos.writeShort(nb.size)
                dos.write(nb)
                dos.writeShort(vb.size)
                dos.write(vb)
            }
            writeAttr(0x47, "attributes-charset", "utf-8")
            writeAttr(0x48, "attributes-natural-language", "tr-tr")
            writeAttr(0x45, "printer-uri", uriStr)
            writeAttr(0x42, "requesting-user-name", "manav")
            writeAttr(0x42, "job-name", jobTitle.take(64))
            writeAttr(0x49, "document-format", "application/pdf")
            dos.writeByte(0x03) // end-of-attributes-tag
            dos.write(pdfBytes)
            dos.flush()

            val url = URL("http://$ip:$port/ipp/print")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5000
                readTimeout = 15000
                setRequestProperty("Content-Type", "application/ipp")
            }
            conn.outputStream.use { it.write(req.toByteArray()) }
            val code = conn.responseCode
            val resp = runCatching { conn.inputStream.readBytes() }.getOrElse { ByteArray(0) }
            conn.disconnect()
            if (code in 200..299 && (resp.size < 4 || ((resp[2].toInt() and 0xFF) shl 8 or (resp[3].toInt() and 0xFF)) < 0x0400)) {
                Pair(true, "IPP Wi-Fi yazıcıya gönderildi ($ip:$port)")
            } else {
                Pair(false, "IPP HTTP $code (yazıcı PDF desteklemiyorsa Sistem Yazıcısı A4/A5 kullanın)")
            }
        } catch (e: Exception) {
            Pair(false, "IPP bağlantı hatası: ${e.message}")
        }
    }
}

/**
 * Bluetooth Terazi / Baskül (BLE Weight Scale 0x181D + BLE UART FFE0/NUS + Classic SPP RS232) Okuyucu.
 */
class ScaleManager(private val context: Context) {
    companion object {
        val WSS_UUID: UUID = UUID.fromString("0000181d-0000-1000-8000-00805f9b34fb")
        val WSS_MEAS_UUID: UUID = UUID.fromString("00002a9d-0000-1000-8000-00805f9b34fb")
        val NUS_UUID: UUID = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e")
        val FFE0_UUID: UUID = UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb")
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private val SCALE_HINTS = listOf(
            "SCALE", "CAS", "TEM", "DIBAL", "JADEVER", "TSCALE", "T-SCALE",
            "BIZERBA", "METTLER", "OHAUS", "TERAZI", "BASKUL", "WEIGHT", "WEIGH"
        )
    }

    var onEvent: ((String, JSONObject) -> Unit)? = null

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private val foundMap = ConcurrentHashMap<String, JSONObject>()
    @Volatile private var scanning = false
    @Volatile private var connected = false
    @Volatile private var connecting = false
    @Volatile private var activeName = ""
    @Volatile private var activeAddress = ""
    @Volatile private var activeTransport = ""
    @Volatile private var weightKg: Double? = null
    @Volatile private var stable = false
    @Volatile private var rawLine = ""
    @Volatile private var updatedAt = 0L

    private var activeGatt: BluetoothGatt? = null
    private var sppSocket: BluetoothSocket? = null
    private val sppStop = AtomicBoolean(false)
    private var scanCb: ScanCallback? = null
    private val asciiBuf = StringBuilder()

    private fun hasPerm(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    fun getStatusJson(): JSONObject = JSONObject().apply {
        put("connected", connected)
        put("connecting", connecting)
        put("scanning", scanning)
        put("name", activeName)
        put("address", activeAddress)
        put("transport", activeTransport)
        put("weightKg", weightKg ?: JSONObject.NULL)
        put("stable", stable)
        put("rawLine", rawLine)
        put("updatedAt", updatedAt)
        val arr = JSONArray()
        foundMap.values.forEach { arr.put(it) }
        put("devices", arr)
    }

    private fun emit(type: String) {
        onEvent?.invoke(type, getStatusJson())
    }

    @SuppressLint("MissingPermission")
    fun startScan(): Boolean {
        val ad = adapter ?: return false
        if (!ad.isEnabled || !hasPerm()) return false
        foundMap.clear()
        runCatching {
            ad.bondedDevices?.forEach { d ->
                val nm = runCatching { d.name ?: "" }.getOrDefault("")
                val likely = SCALE_HINTS.any { nm.uppercase().contains(it) }
                foundMap[d.address] = JSONObject().apply {
                    put("address", d.address)
                    put("name", nm.ifBlank { d.address })
                    put("transport", "spp")
                    put("paired", true)
                    put("likelyScale", likely)
                }
            }
        }
        val scanner: BluetoothLeScanner = ad.bluetoothLeScanner ?: run {
            emit("scaleStatus")
            return true
        }
        scanning = true
        emit("scaleStatus")
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device ?: return
                val nm = runCatching { dev.name ?: "" }.getOrDefault("")
                if (nm.isBlank()) return
                val likely = SCALE_HINTS.any { nm.uppercase().contains(it) }
                val existing = foundMap[dev.address]
                if (existing == null || likely) {
                    foundMap[dev.address] = JSONObject().apply {
                        put("address", dev.address)
                        put("name", nm)
                        put("transport", "ble")
                        put("paired", false)
                        put("likelyScale", likely)
                        put("rssi", result.rssi)
                    }
                    emit("scaleStatus")
                }
            }
        }
        scanCb = cb
        runCatching {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), cb)
        }
        mainHandler.postDelayed({ stopScan() }, 8000L)
        return true
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val cb = scanCb ?: return
        scanCb = null
        scanning = false
        runCatching { if (hasPerm()) adapter?.bluetoothLeScanner?.stopScan(cb) }
        emit("scaleStatus")
    }

    @SuppressLint("MissingPermission")
    fun connect(address: String, name: String = "", transport: String = "auto") {
        stopScan()
        disconnect()
        val ad = adapter ?: return
        if (!ad.isEnabled || !hasPerm()) return
        val device = runCatching { ad.getRemoteDevice(address) }.getOrNull() ?: return
        connecting = true
        activeAddress = address
        activeName = name.ifBlank { address }
        emit("scaleStatus")

        executor.execute {
            val useBle = transport == "ble" || (transport == "auto" && foundMap[address]?.optString("transport") == "ble")
            if (useBle) {
                connectBle(device)
            } else {
                if (!connectSpp(device)) connectBle(device)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun connectBle(device: BluetoothDevice) {
        val cb = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    activeTransport = "ble"
                    g.discoverServices()
                } else {
                    connected = false
                    connecting = false
                    emit("scaleStatus")
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    connecting = false
                    emit("scaleStatus")
                    return
                }
                val candChars = mutableListOf<BluetoothGattCharacteristic>()
                g.getService(WSS_UUID)?.getCharacteristic(WSS_MEAS_UUID)?.let { candChars.add(it) }
                for (svc in g.services.orEmpty()) {
                    for (ch in svc.characteristics.orEmpty()) {
                        val p = ch.properties
                        if ((p and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) {
                            if (!candChars.contains(ch)) candChars.add(ch)
                        }
                    }
                }
                if (candChars.isNotEmpty()) {
                    val ch = candChars.first()
                    g.setCharacteristicNotification(ch, true)
                    ch.getDescriptor(CCCD_UUID)?.let { d ->
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                        } else {
                            @Suppress("DEPRECATION")
                            d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            @Suppress("DEPRECATION")
                            g.writeDescriptor(d)
                        }
                    }
                    connected = true
                    connecting = false
                    emit("scaleStatus")
                } else {
                    connecting = false
                    emit("scaleStatus")
                }
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
                handleBytes(ch.uuid, value)
            }

            @Deprecated("Deprecated in Java")
            override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                val v = ch.value ?: return
                handleBytes(ch.uuid, v)
            }
        }
        activeGatt = runCatching { device.connectGatt(context, false, cb, BluetoothDevice.TRANSPORT_LE) }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun connectSpp(device: BluetoothDevice): Boolean {
        return try {
            val sock = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
            sock.connect()
            sppSocket = sock
            connected = true
            connecting = false
            activeTransport = "spp"
            sppStop.set(false)
            emit("scaleStatus")

            val inp: InputStream = sock.inputStream
            val buf = ByteArray(256)
            while (!sppStop.get() && sock.isConnected) {
                val n = inp.read(buf)
                if (n <= 0) break
                handleBytes(SPP_UUID, buf.copyOf(n))
            }
            true
        } catch (_: Exception) {
            connecting = false
            connected = false
            emit("scaleStatus")
            false
        }
    }

    private fun handleBytes(uuid: UUID, data: ByteArray) {
        if (uuid == WSS_MEAS_UUID && data.size >= 3) {
            val flags = data[0].toInt() and 0xFF
            val isLbs = (flags and 0x01) != 0
            val raw = ((data[2].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
            val kg = if (isLbs) (raw * 0.01) * 0.453592 else (raw * 0.005)
            weightKg = Math.round(kg * 1000.0) / 1000.0
            stable = true
            rawLine = "${weightKg} kg"
            updatedAt = System.currentTimeMillis()
            emit("scaleReading")
            return
        }
        val chunk = String(data, Charsets.US_ASCII)
        asciiBuf.append(chunk)
        while (true) {
            val idx = asciiBuf.indexOfFirst { it == '\n' || it == '\r' }
            if (idx < 0) {
                if (asciiBuf.length > 120) asciiBuf.clear()
                break
            }
            val line = asciiBuf.substring(0, idx).trim()
            asciiBuf.delete(0, idx + 1)
            if (line.isNotEmpty()) parseAsciiLine(line)
        }
    }

    private fun parseAsciiLine(line: String) {
        val m = Regex("([+-]?\\s*\\d+(?:[.,]\\d+)?)\\s*(kg|g|gr|lb)?", RegexOption.IGNORE_CASE).find(line) ?: return
        val numStr = m.groupValues[1].replace("\\s+".toRegex(), "").replace(',', '.')
        val num = numStr.toDoubleOrNull() ?: return
        val unit = m.groupValues[2].lowercase()
        val kg = when (unit) {
            "g", "gr" -> num / 1000.0
            "lb" -> num * 0.453592
            else -> num
        }
        weightKg = Math.round(kg * 1000.0) / 1000.0
        stable = !line.contains("US", ignoreCase = true)
        rawLine = line
        updatedAt = System.currentTimeMillis()
        emit("scaleReading")
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        sppStop.set(true)
        runCatching { sppSocket?.close() }
        sppSocket = null
        runCatching { activeGatt?.disconnect(); activeGatt?.close() }
        activeGatt = null
        connected = false
        connecting = false
        weightKg = null
        stable = false
        emit("scaleStatus")
    }
}
