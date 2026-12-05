package app.asel.watchmic

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * Yerel Android SQLite (WAL modu) veritabanı yöneticisi.
 * WebView localStorage önbelleği silinse bile tüm manav ürün, sayım, sevkiyat, palet, depo
 * ve stok hareketlerini kalıcı ilişkisel tablolarda saklar ve asenkron günceller.
 */
class WatchMicDbHelper(private val appContext: Context) :
    SQLiteOpenHelper(appContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "watchmic_manav.db"
        private const val DB_VERSION = 1
    }

    private val ioExecutor = Executors.newSingleThreadExecutor()

    init {
        try {
            setWriteAheadLoggingEnabled(true)
        } catch (_: Exception) {
        }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS kv_store (
                k TEXT PRIMARY KEY,
                v TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS products (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                plu TEXT,
                barcode TEXT,
                kg REAL NOT NULL DEFAULT 0,
                unit TEXT NOT NULL DEFAULT 'kg',
                is_custom INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS counts (
                k TEXT PRIMARY KEY,
                date TEXT NOT NULL,
                prod_id TEXT NOT NULL,
                crates INTEGER NOT NULL DEFAULT 0,
                loose REAL NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_counts_date ON counts(date)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS ships (
                id TEXT PRIMARY KEY,
                date TEXT NOT NULL,
                party TEXT,
                closed INTEGER NOT NULL DEFAULT 0,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pallets (
                id TEXT PRIMARY KEY,
                ship_id TEXT NOT NULL,
                name TEXT NOT NULL,
                payload TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS depo_items (
                id TEXT PRIMARY KEY,
                kind TEXT NOT NULL,
                pid TEXT,
                name TEXT NOT NULL,
                qty REAL NOT NULL DEFAULT 0,
                unit TEXT,
                status TEXT NOT NULL,
                due_at INTEGER NOT NULL DEFAULT 0,
                note TEXT,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun loadInitialStateJson(): JSONObject {
        val res = JSONObject()
        try {
            val db = readableDatabase
            db.rawQuery("SELECT k, v FROM kv_store WHERE k IN ('main_state','depo_state')", null).use { cur ->
                while (cur.moveToNext()) {
                    val k = cur.getString(0)
                    val v = cur.getString(1)
                    if (k == "main_state") res.put("mainJson", v)
                    else if (k == "depo_state") res.put("depoJson", v)
                }
            }
            res.put("stats", queryStats())
        } catch (e: Exception) {
            Bridge.log("SQLite okuma hatası: ${e.message}")
        }
        return res
    }

    fun syncSnapshotAsync(mainJson: String?, depoJson: String?) {
        if (mainJson.isNullOrBlank() && depoJson.isNullOrBlank()) return
        ioExecutor.execute {
            try {
                syncSnapshotNow(mainJson, depoJson)
            } catch (e: Exception) {
                Bridge.log("SQLite senkronizasyon hatası: ${e.message}")
            }
        }
    }

    @Synchronized
    fun syncSnapshotNow(mainJson: String?, depoJson: String?) {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        db.beginTransaction()
        try {
            if (!mainJson.isNullOrBlank()) {
                val kv = ContentValues().apply {
                    put("k", "main_state")
                    put("v", mainJson)
                    put("updated_at", now)
                }
                db.insertWithOnConflict("kv_store", null, kv, SQLiteDatabase.CONFLICT_REPLACE)

                val root = JSONObject(mainJson)
                syncProducts(db, root.optJSONArray("products"), isCustom = 0, now = now)
                syncProducts(db, root.optJSONArray("mprods"), isCustom = 1, now = now, appendOnly = true)
                syncCounts(db, root.optJSONArray("counts"), now)
                syncShipsAndPallets(db, root.optJSONArray("ships"), root.optJSONArray("pallets"))
            }

            if (!depoJson.isNullOrBlank()) {
                val kv = ContentValues().apply {
                    put("k", "depo_state")
                    put("v", depoJson)
                    put("updated_at", now)
                }
                db.insertWithOnConflict("kv_store", null, kv, SQLiteDatabase.CONFLICT_REPLACE)

                val depoObj = JSONObject(depoJson)
                syncDepoItems(db, depoObj.optJSONArray("items"), now)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun syncProducts(
        db: SQLiteDatabase,
        arr: JSONArray?,
        isCustom: Int,
        now: Long,
        appendOnly: Boolean = false
    ) {
        if (arr == null) return
        if (!appendOnly) {
            db.delete("products", "is_custom = ?", arrayOf(isCustom.toString()))
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            val name = o.optString("name", "").trim()
            if (id.isEmpty() || name.isEmpty()) continue
            val cv = ContentValues().apply {
                put("id", id)
                put("name", name)
                put("plu", o.optString("plu", ""))
                put("barcode", o.optString("barcode", ""))
                put("kg", o.optDouble("koliIci", o.optDouble("kg", 0.0)))
                put("unit", o.optString("u", "kg"))
                put("is_custom", isCustom)
                put("updated_at", now)
            }
            db.insertWithOnConflict("products", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun syncCounts(db: SQLiteDatabase, arr: JSONArray?, now: Long) {
        if (arr == null) return
        db.delete("counts", null, null)
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val date = o.optString("date", "").trim()
            val prodId = o.optString("id", "").trim()
            if (date.isEmpty() || prodId.isEmpty()) continue
            val k = o.optString("k", "$date|$prodId")
            val cv = ContentValues().apply {
                put("k", k)
                put("date", date)
                put("prod_id", prodId)
                put("crates", o.optInt("crates", 0))
                put("loose", o.optDouble("loose", 0.0))
                put("updated_at", now)
            }
            db.insertWithOnConflict("counts", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    private fun syncShipsAndPallets(db: SQLiteDatabase, ships: JSONArray?, pallets: JSONArray?) {
        if (ships != null) {
            db.delete("ships", null, null)
            for (i in 0 until ships.length()) {
                val o = ships.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                if (id.isEmpty()) continue
                val cv = ContentValues().apply {
                    put("id", id)
                    put("date", o.optString("date", ""))
                    put("party", o.optString("party", ""))
                    put("closed", if (o.optBoolean("closed", false)) 1 else 0)
                    put("created_at", o.optLong("t", System.currentTimeMillis()))
                }
                db.insertWithOnConflict("ships", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
        if (pallets != null) {
            db.delete("pallets", null, null)
            for (i in 0 until pallets.length()) {
                val o = pallets.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                if (id.isEmpty()) continue
                val cv = ContentValues().apply {
                    put("id", id)
                    put("ship_id", o.optString("shipId", ""))
                    put("name", o.optString("name", "Palet"))
                    put("payload", o.toString())
                }
                db.insertWithOnConflict("pallets", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    private fun syncDepoItems(db: SQLiteDatabase, items: JSONArray?, now: Long) {
        if (items == null) return
        db.delete("depo_items", null, null)
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val id = o.optString("id", "").trim()
            if (id.isEmpty()) continue
            val cv = ContentValues().apply {
                put("id", id)
                put("kind", o.optString("k", "u"))
                put("pid", o.optString("pid", ""))
                put("name", o.optString("name", ""))
                put("qty", o.optDouble("q", 0.0))
                put("unit", o.optString("u", ""))
                put("status", o.optString("st", "w"))
                put("due_at", o.optLong("due", 0L))
                put("note", o.optString("note", ""))
                put("updated_at", o.optLong("t", now))
            }
            db.insertWithOnConflict("depo_items", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun queryStats(): JSONObject {
        val out = JSONObject()
        try {
            val db = readableDatabase
            fun countOf(table: String): Int {
                db.rawQuery("SELECT COUNT(*) FROM $table", null).use { c ->
                    return if (c.moveToFirst()) c.getInt(0) else 0
                }
            }
            val dbFile: File = appContext.getDatabasePath(DB_NAME)
            val walFile = File(dbFile.absolutePath + "-wal")
            val totalBytes = (if (dbFile.exists()) dbFile.length() else 0L) +
                (if (walFile.exists()) walFile.length() else 0L)
            out.put("products", countOf("products"))
            out.put("counts", countOf("counts"))
            out.put("ships", countOf("ships"))
            out.put("pallets", countOf("pallets"))
            out.put("depo", countOf("depo_items"))
            out.put("dbSizeKb", ((totalBytes + 1023L) / 1024L).toInt())
            out.put("ready", true)
        } catch (e: Exception) {
            out.put("ready", false)
            out.put("error", e.message ?: "")
        }
        return out
    }
}
