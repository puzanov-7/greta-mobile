package app.lavina.greta_mobile

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Локальная база ГРЭТА на встроенной СУБД «Лавина».
 *
 * Все данные, полученные с сервера, кэшируются на устройстве:
 * свечи, прогнозы, дайджест, сентимент, новости, пробои, баланс.
 * UI читает локально — мгновенный отклик и работа без сети.
 *
 * Мост — JNI в libgreta_store.so (Rust).
 */
object GretaDb {
    private const val TAG = "GretaDb"
    private var opened = false

    init {
        try {
            System.loadLibrary("greta_store")
            Log.i(TAG, "libgreta_store загружена")
        } catch (e: UnsatisfiedLinkError) {
            Log.e(TAG, "не удалось загрузить libgreta_store: ${e.message}")
        }
    }

    // ── native ────────────────────────────────────────────────────
    private external fun nativeOpen(path: String): String
    private external fun nativeQuery(sql: String): String
    private external fun nativeAssets(): String
    private external fun nativeWallet(): String
    private external fun nativeTabs(): String
    private external fun nativeSetTab(tab: String, enabled: Boolean): String
    private external fun nativeVacuum(now: Long): String
    private external fun nativeClose(): String

    // ── public ───────────────────────────────────────────────────

    /**
     * Открыть БД в приватной папке приложения.
     *
     * Раньше путь строился как `"$filesDir/../db"` — Android блокирует
     * выход за пределы `filesDir` (Permission denied). Теперь папка БД
     * создаётся ВНУТРИ filesDir: `<filesDir>/db`.
     */
    fun init(filesDir: String): Boolean {
        if (opened) return true
        val dir = java.io.File(filesDir, "db")
        if (!dir.exists() && !dir.mkdirs()) {
            Log.e(TAG, "не удалось создать ${dir.absolutePath}")
            return false
        }
        val r = runCatching { JSONObject(nativeOpen(dir.absolutePath)) }
            .getOrElse {
                Log.e(TAG, "open failed: ${it.message}")
                return false
            }
        opened = r.optBoolean("ok", false)
        Log.i(TAG, "БД открыта: $opened")
        return opened
    }

    /** Список активов. */
    fun listAssets(): List<Asset> {
        val r = runCatching { JSONObject(nativeAssets()) }.getOrNull() ?: return emptyList()
        val arr = r.optJSONArray("assets") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Asset(
                symbol = o.optString("symbol"),
                display = o.optString("display"),
                kind = o.optString("kind"),
            )
        }
    }

    /** Баланс токенов. */
    fun balance(): Long {
        val r = runCatching { JSONObject(nativeWallet()) }.getOrNull() ?: return 0
        return r.optLong("balance", 0)
    }

    /** Включённые вкладки: [рынок, сентимент, дайджест]. */
    fun enabledTabs(): BooleanArray {
        val r = runCatching { JSONObject(nativeTabs()) }.getOrNull() ?: return booleanArrayOf(true, true, true)
        return booleanArrayOf(
            r.optBoolean("market", true),
            r.optBoolean("sentiment", true),
            r.optBoolean("digest", true),
        )
    }

    fun setTabEnabled(tab: String, enabled: Boolean) {
        runCatching { nativeSetTab(tab, enabled) }
    }

    /** Сохранить свечи. Лавина не умеет INSERT OR REPLACE — сначала DELETE. */
    fun saveCandles(symbol: String, timeframe: String, candles: List<Candle>) {
        if (candles.isEmpty()) return
        // Пачками по 100, чтобы не блокировать UI-поток надолго
        candles.chunked(100).forEach { chunk ->
            // 1) удаляем существующие по ключу
            val tsList = chunk.joinToString(",") { it.ts.toString() }
            runCatching {
                nativeQuery(
                    "DELETE FROM candles WHERE symbol = '$symbol' " +
                    "AND timeframe = '$timeframe' AND ts IN ($tsList)"
                )
            }
            // 2) вставляем пачкой — один вызов execute_multi
            val sb = StringBuilder()
            chunk.forEach { c ->
                val id = keyId("$symbol|$timeframe|${c.ts}")
                sb.append(
                    "INSERT INTO candles (id, symbol, timeframe, ts, open, high, low, close, vol) " +
                    "VALUES ($id, '$symbol', '$timeframe', ${c.ts}, ${c.open}, ${c.high}, " +
                    "${c.low}, ${c.close}, ${c.volume});\n"
                )
            }
            runCatching { nativeQuery(sb.toString()) }
        }
    }

    /** Сохранить настройки графика (зум, позиция, тип). */
    fun saveViewState(key: String, value: String) {
        val id = keyId("view|$key")
        val esc = value.replace("'", "''")
        runCatching {
            nativeQuery("DELETE FROM view_state WHERE vkey = '$key'")
            nativeQuery("INSERT INTO view_state (id, vkey, vval) VALUES ($id, '$key', '$esc')")
        }
    }

    /** Прочитать настройки графика. */
    fun loadViewState(key: String): String? {
        val r = runCatching { JSONObject(nativeQuery("SELECT vval FROM view_state WHERE vkey = '$key'")) }
            .getOrNull() ?: return null
        val rows = r.optJSONArray("rows") ?: return null
        if (rows.length() == 0) return null
        return rows.getJSONArray(0).optString(0)
    }

    /** Очистка старых данных. */
    fun vacuum(nowSec: Long) {
        runCatching { nativeVacuum(nowSec) }
    }

    /** Сброс на диск. */
    fun flush() {
        runCatching { nativeClose() }
    }

    /** FNV-1a 63-bit — стабильный id по ключу. */
    private fun keyId(s: String): Long {
        var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (b in s.toByteArray()) {
            h = h xor (b.toLong() and 0xff)
            h *= 0x100000001b3L
        }
        return h and 0x7fffffffffffffffL
    }

    data class Asset(val symbol: String, val display: String, val kind: String)
    data class Candle(
        val ts: Long, val open: Double, val high: Double,
        val low: Double, val close: Double, val volume: Double,
    )
}
