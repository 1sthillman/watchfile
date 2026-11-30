package app.asel.watchmic

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("wm", Context.MODE_PRIVATE)
    fun trigger(c: Context): String = sp(c).getString("trigger", "0000") ?: "0000"
    fun setTrigger(c: Context, v: String) {
        sp(c).edit().putString("trigger", v).apply()
    }
}

/** Uygulama içi günlük: ekranda gösterilir, dosyada saklanır, logcat'e (etiket: WatchMic) da yazılır. */
object Bridge {
    private const val TAG = "WatchMic"
    private const val MAX_LINES = 300
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val main = Handler(Looper.getMainLooper())
    private val lines = ArrayDeque<String>()
    private var file: File? = null

    @Volatile
    var listener: (() -> Unit)? = null

    @Synchronized
    fun init(ctx: Context) {
        if (file != null) return
        val f = File(ctx.applicationContext.filesDir, "log.txt")
        file = f
        runCatching {
            if (f.exists()) {
                f.readLines().takeLast(MAX_LINES).forEach { lines.addLast(it) }
                f.writeText(lines.joinToString("\n") + (if (lines.isEmpty()) "" else "\n"))
            }
        }
    }

    @Synchronized
    fun log(msg: String) {
        val line = "${fmt.format(Date())}  $msg"
        Log.i(TAG, msg)
        lines.addLast(line)
        while (lines.size > MAX_LINES) lines.removeFirst()
        runCatching { file?.appendText(line + "\n") }
        main.post { listener?.invoke() }
    }

    @Synchronized
    fun text(): String = lines.joinToString("\n")

    @Synchronized
    fun clear() {
        lines.clear()
        runCatching { file?.writeText("") }
        main.post { listener?.invoke() }
    }
}
