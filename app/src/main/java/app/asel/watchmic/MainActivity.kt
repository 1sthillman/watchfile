package app.asel.watchmic

import android.Manifest
import android.app.Activity
import android.app.role.RoleManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.telecom.TelecomManager
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private val cBg = 0xFF0E1116.toInt()
    private val cCard = 0xFF171C24.toInt()
    private val cLine = 0xFF263040.toInt()
    private val cText = 0xFFE6EDF3.toInt()
    private val cMuted = 0xFF8B98A9.toInt()
    private val cAccent = 0xFF2DD4BF.toInt()
    private val cOk = 0xFF34D399.toInt()
    private val cBad = 0xFFF87171.toInt()

    private class Row(val dot: View, val check: () -> Boolean)

    private val rows = ArrayList<Row>()
    private lateinit var logView: TextView

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun round(fill: Int, radiusDp: Int, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    private fun lp(top: Int = 0) =
        LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun tv(s: String, size: Float, color: Int, bold: Boolean = false, mono: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            typeface = when {
                mono -> Typeface.MONOSPACE
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
            setLineSpacing(0f, 1.18f)
        }

    private fun button(label: String, primary: Boolean, small: Boolean = false, onClick: () -> Unit) =
        TextView(this).apply {
            text = label
            textSize = if (small) 13f else 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(if (primary) 0xFF04201C.toInt() else cAccent)
            background = if (primary) round(cAccent, 12) else round(0x00000000, 12, cAccent)
            setPadding(dp(if (small) 12 else 16), dp(if (small) 8 else 13), dp(if (small) 12 else 16), dp(if (small) 8 else 13))
            isClickable = true
            setOnClickListener { onClick() }
        }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(16))
        background = round(cCard, 16, cLine)
    }

    private fun statusRow(parent: LinearLayout, label: String, actionLabel: String, action: () -> Unit, check: () -> Boolean) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(cBad)
            }
        }
        row.addView(dot, LinearLayout.LayoutParams(dp(10), dp(10)).apply { rightMargin = dp(12) })
        row.addView(tv(label, 14f, cText), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(button(actionLabel, false, true, action), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        parent.addView(row, lp(12))
        rows.add(Row(dot, check))
    }

    private fun hasPerms() =
        checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun roleHeld() = runCatching {
        getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_CALL_REDIRECTION)
    }.getOrDefault(false)

    private fun batteryOk() = runCatching {
        getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
    }.getOrDefault(false)

    private fun accountOk() = runCatching {
        getSystemService(TelecomManager::class.java).getPhoneAccount(Phone.handle(this)) != null
    }.getOrDefault(false)

    private fun refresh() {
        rows.forEach { (it.dot.background as GradientDrawable).setColor(if (it.check()) cOk else cBad) }
    }

    private fun showLog() {
        logView.text = Bridge.text().lines().asReversed().joinToString("\n")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Bridge.init(applicationContext)
        runCatching { Phone.register(applicationContext) }
        window.statusBarColor = cBg
        window.navigationBarColor = cBg

        val scroll = ScrollView(this).apply {
            setBackgroundColor(cBg)
            isFillViewport = true
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(30), dp(18), dp(30))
        }
        scroll.addView(col, MATCH_PARENT, WRAP_CONTENT)

        col.addView(tv("Saat mikrofon testi", 26f, cText, bold = true), lp())
        col.addView(
            tv("Redmi Watch mikrofonunun çağrı (SCO) üzerinden telefona ulaşıp ulaşmadığını ölçer.", 14f, cMuted),
            lp(6)
        )

        // --- Hazırlık ---
        val prep = card()
        prep.addView(tv("Hazırlık", 16f, cText, bold = true))
        statusRow(prep, "Mikrofon, Bluetooth ve bildirim izni", "İzin ver", {
            requestPermissions(
                arrayOf(
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.POST_NOTIFICATIONS
                ), 10
            )
        }, { hasPerms() })
        statusRow(prep, "Çağrı yönlendirme rolü", "Rolü ver", {
            val rm = getSystemService(RoleManager::class.java)
            if (!rm.isRoleAvailable(RoleManager.ROLE_CALL_REDIRECTION)) {
                Toast.makeText(this, "Bu telefonda çağrı yönlendirme rolü yok", Toast.LENGTH_LONG).show()
            } else {
                @Suppress("DEPRECATION")
                startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_CALL_REDIRECTION), 11)
            }
        }, { roleHeld() })
        statusRow(prep, "Pil kısıtlaması kapalı", "Ayarla", {
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                )
            }.onFailure { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }, { batteryOk() })
        statusRow(prep, "Telecom hesabı kayıtlı", "Kaydet", {
            runCatching { Phone.register(applicationContext) }
                .onFailure { Bridge.log("Hesap kaydı hatası: ${it.message}") }
            refresh()
        }, { accountOk() })
        col.addView(prep, lp(18))

        // --- Tetik numarası ---
        val trig = card()
        trig.addView(tv("Tetik numarası", 16f, cText, bold = true))
        trig.addView(
            tv("Saatte bu numaralı kişiye dokunulunca arama ağa gitmeden iptal edilir ve saat uygulama tarafından aranır.", 13f, cMuted),
            lp(6)
        )
        val et = EditText(this).apply {
            setText(Prefs.trigger(applicationContext))
            inputType = InputType.TYPE_CLASS_PHONE
            setTextColor(cText)
            textSize = 18f
            typeface = Typeface.MONOSPACE
            background = round(cBg, 12, cLine)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        trig.addView(et, lp(12))
        trig.addView(button("Kaydet", false) {
            Prefs.setTrigger(applicationContext, et.text.toString().trim())
            Toast.makeText(this, "Kaydedildi", Toast.LENGTH_SHORT).show()
        }, lp(10))
        col.addView(trig, lp(14))

        // --- Testler ---
        val tests = card()
        tests.addView(tv("Test", 16f, cText, bold = true))
        tests.addView(
            tv("Sesli asistanı saat mikrofonu ile kullanmak için \"Sesli Asistan\"ı açın. Oturum elle kapatana kadar açık kalır.", 13f, cMuted),
            lp(6)
        )
        tests.addView(button("🎤 Sesli Asistan", true) { 
            startActivity(Intent(this, VoiceAssistantActivity::class.java))
        }, lp(14))
        tests.addView(button("Saati çaldır (test)", false) { TalkService.start(this, fromWatch = false) }, lp(10))
        tests.addView(button("⏹️ Oturumu Kapat", false) { 
            Talk.stop()
            Toast.makeText(this, "Oturum kapatıldı", Toast.LENGTH_SHORT).show()
        }, lp(10))
        tests.addView(button("Günlüğü temizle", false) { Bridge.clear(); showLog() }, lp(10))
        col.addView(tests, lp(14))

        // --- Saat kurulumu ---
        val setup = card()
        setup.addView(tv("Saatte tetiklemek için", 16f, cText, bold = true))
        setup.addView(
            tv(
                "1. Telefonda \"Asel\" adlı bir kişi oluşturun; numarası yukarıdaki tetik numarası olsun.\n" +
                    "2. Mi Fitness içinde saatin arama ayarlarından bu kişiyi sık kullanılan kişilere ekleyin.\n" +
                    "3. Saat telefona bağlıyken saatte bu kişiye dokunun.\n" +
                    "4. Arama iptal edilir, saat uygulama tarafından aranır ve otomatik açılır. Bipten sonra konuşun.",
                13f, cMuted
            ), lp(8)
        )
        col.addView(setup, lp(14))

        // --- Günlük ---
        val logCard = card()
        logCard.addView(tv("Günlük (en yeni üstte)", 16f, cText, bold = true))
        logView = tv("", 11.5f, cMuted, mono = true)
        logCard.addView(logView, lp(10))
        col.addView(logCard, lp(14))

        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        refresh()
        showLog()
        Bridge.listener = { showLog() }
    }

    override fun onPause() {
        Bridge.listener = null
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        refresh()
    }
}
