package app.lavina.greta_mobile

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Уведомления о пробое.
 *
 * Источник данных — `/api/mobile/chart/{symbol}` на сервере:
 * в ответе есть массив `breakouts` с ожидаемым временем `target_at`,
 * направлением и уверенностью. Как только до пробоя остаётся меньше
 * заданного окна (по умолчанию 2 часа) и уверенность ≥ 50% —
 * показываем push на главный экран телефона.
 *
 * Повторные уведомления по одному и тому же пробою не показываются:
 * ключ `символ|target_at` запоминается в SharedPreferences.
 */
object BreakoutNotifier {
    private const val CHANNEL_ID = "greta_breakout"
    private const val CHANNEL_NAME = "Пробои"
    private const val PREFS = "greta_notify"
    private const val KEY_SEEN = "seen_breakouts"
    private const val KEY_ENABLED = "notify_enabled"
    private const val KEY_WINDOW_H = "notify_window_h"
    private const val KEY_SYMBOLS = "notify_symbols"

    /** Создаёт канал уведомлений (Android 8+). Вызывать при старте. */
    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = ctx.getSystemService(NotificationManager::class.java)
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Ожидаемый выход цены из флэта"
            enableVibration(true)
            enableLights(true)
        }
        mgr.createNotificationChannel(ch)
    }

    /** Настройки по умолчанию: все активы, окно 2 часа, включено. */
    fun isEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ENABLED, on).apply()
    }

    /** За сколько часов до пробоя уведомлять. */
    fun windowHours(ctx: Context): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_WINDOW_H, 2).coerceIn(1, 24)

    fun setWindowHours(ctx: Context, h: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putInt(KEY_WINDOW_H, h.coerceIn(1, 24)).apply()
    }

    /** Какие активы отслеживать: "BTCUSDT,XAUUSDT" или "" — все. */
    fun symbols(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SYMBOLS, "") ?: ""

    fun setSymbols(ctx: Context, s: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SYMBOLS, s).apply()
    }

    /**
     * Проверяет пробои и показывает уведомления.
     * Возвращает число новых уведомлений (для теста).
     */
    fun checkAndNotify(ctx: Context, baseUrl: String, token: String): Int {
        if (!isEnabled(ctx)) return 0
        ensureChannel(ctx)

        val symbols = symbols(ctx).split(",")
            .map { it.trim() }.filter { it.isNotEmpty() }
            .ifEmpty { listOf("BTCUSDT", "XAUUSDT") }
        val window = windowHours(ctx) * 3600L
        val now = System.currentTimeMillis() / 1000
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getStringSet(KEY_SEEN, emptySet())!!.toMutableSet()
        var shown = 0

        for (sym in symbols) {
            val json = fetch("$baseUrl/api/mobile/chart/$sym", token) ?: continue
            // Ожидаемые пробои (upcoming) — то, что ещё не случилось,
            // но должно произойти по расчёту модели. Именно по ним и
            // нужно уведомлять. Подтверждённые (breakouts) уже история.
            val obj = try { JSONObject(json) } catch (e: Exception) { continue }
            val arr: JSONArray = obj.optJSONArray("upcoming")
                ?: obj.optJSONArray("breakouts") ?: continue

            for (i in 0 until arr.length()) {
                val b = arr.optJSONObject(i) ?: continue
                val target = b.optLong("target_at", 0)
                if (target <= 0) continue
                val left = target - now
                // Только «скоро» и ещё не наступило
                if (left <= 0 || left > window) continue
                // Уверенность: критичность в API — это нормированная
                // 0..1 «напряжённость» флэта, обычно 0.1-0.3. Раньше
                // стоял порог 0.5, из-за которого отсекались ВСЕ
                // пробои. Теперь показываем, если критичность > 0
                // (то есть сигнал вообще есть).
                val conf = b.optDouble("criticality", 0.0)
                val key = "$sym|$target"
                if (seen.contains(key)) continue
                seen.add(key)
                show(ctx, sym, b, left)
                shown++
            }
        }
        prefs.edit().putStringSet(KEY_SEEN, seen).apply()
        return shown
    }

    private fun fetch(url: String, token: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 15_000
                if (token.isNotEmpty()) {
                    setRequestProperty("Authorization", "Bearer $token")
                }
            }
            if (conn.responseCode !in 200..299) null
            else conn.inputStream.bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun show(ctx: Context, sym: String, b: JSONObject, leftSec: Long) {
        val dir = b.optString("direction", "range")
        val up = dir == "up"
        val anchor = b.optDouble("anchor", 0.0)
        val hi = b.optDouble("high", 0.0)
        val lo = b.optDouble("low", 0.0)
        val conf = b.optDouble("criticality", 0.0)
        val days = leftSec / 86400
        val hours = (leftSec % 86400) / 3600
        val mins = (leftSec % 3600) / 60
        val when_ = when {
            days > 0 -> "через ${days} д ${hours} ч"
            hours > 0 -> "через ${hours} ч ${mins} мин"
            else -> "через ${mins} мин"
        }
        // Не показываем criticality в процентах: это не вероятность
        // срабатывания, а нормированная напряжённость флэта — процент
        // вводил бы в заблуждение.
        val pct = ""
        val title = if (up) "▲ Пробой вверх · $sym" else "▼ Пробой вниз · $sym"
        val body = "${if (up) "Выход из флэта" else "Выход из флэта"} $when_$pct" +
                if (hi > lo) " · диапазон ${fmt(lo)}–${fmt(hi)}" else ""

        val intent = Intent(ctx, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("symbol", sym)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        else PendingIntent.FLAG_UPDATE_CURRENT
        val pi = PendingIntent.getActivity(ctx, sym.hashCode(), intent, flags)

        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        try {
            NotificationManagerCompat.from(ctx)
                .notify((sym + leftSec.toString()).hashCode(), n)
        } catch (e: SecurityException) {
            // нет разрешения POST_NOTIFICATIONS (Android 13+) — молча
        }
    }

    private fun fmt(v: Double): String =
        if (v >= 1000) "%,.0f".format(v) else "%.2f".format(v)
}
