package app.lavina.greta.notify

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.lavina.greta.MainActivity
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import org.json.JSONObject

private const val PREFS = "greta_notify"
private const val KEY_ENABLED = "breakout_enabled"
private const val KEY_SEEN = "seen_breakouts"
private const val CHANNEL_ID = "greta_breakout"
private const val WORK_NAME = "greta_breakout_check"

fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

actual fun breakoutNotifyEnabled(): Boolean {
    val ctx = appCtx() ?: return true
    return prefs(ctx).getBoolean(KEY_ENABLED, true)   // по умолчанию ВКЛ
}

actual fun setBreakoutNotifyEnabled(enabled: Boolean) {
    val ctx = appCtx() ?: return
    prefs(ctx).edit().putBoolean(KEY_ENABLED, enabled).apply()
}

actual fun ensureBreakoutNotifyWorker(token: String, enabled: Boolean) {
    val ctx = appCtx() ?: return
    val wm = WorkManager.getInstance(ctx)
    if (!enabled) {
        wm.cancelUniqueWork(WORK_NAME)
        return
    }
    val req = PeriodicWorkRequestBuilder<BreakoutCheckWorker>(15, TimeUnit.MINUTES)
        .setInputData(androidx.work.workDataOf("token" to token))
        .build()
    wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
}

actual fun triggerBreakoutCheckNow(token: String) {
    val ctx = appCtx() ?: return
    val req = OneTimeWorkRequestBuilder<BreakoutCheckWorker>()
        .setInputData(androidx.work.workDataOf("token" to token))
        .build()
    WorkManager.getInstance(ctx).enqueue(req)
}

/** Контекст приложения (ставится из GretaApp.onCreate). */
private fun appCtx(): Context? = app.lavina.greta.GretaApp.instance

/** Фоновая проверка ожидаемых пробоев через /api/mobile/chart/{symbol}. */
class BreakoutCheckWorker(
    ctx: Context,
    params: WorkerParameters,
) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!prefs(ctx).getBoolean(KEY_ENABLED, true)) return Result.success()
        val token = inputData.getString("token") ?: return Result.success()
        return try {
            val n = checkAndNotify(ctx, token)
            android.util.Log.i("BreakoutWorker", "проверено, уведомлений: $n")
            Result.success()
        } catch (e: Throwable) {
            android.util.Log.w("BreakoutWorker", "ошибка: ${e.message}")
            Result.retry()
        }
    }
}

/** Проверяет upcoming-пробои по обоим символам и шлёт уведомления. */
private fun checkAndNotify(ctx: Context, token: String): Int {
    val seen = prefs(ctx).getStringSet(KEY_SEEN, emptySet())?.toMutableSet() ?: mutableSetOf()
    val now = System.currentTimeMillis() / 1000
    var sent = 0
    for (sym in listOf("BTCUSDT", "XAUUSDT")) {
        val json = fetch("https://gsign.duckdns.org/api/mobile/chart/$sym", token) ?: continue
        val obj = try { JSONObject(json) } catch (_: Exception) { continue }
        val arr = obj.optJSONArray("upcoming") ?: continue
        for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i) ?: continue
            val target = b.optLong("target_at", 0)
            if (target <= 0) continue
            // уведомляем только про ближайшие (до 2 часов) и не повторно
            val dt = target - now
            if (dt < -600 || dt > 2 * 3600) continue
            val key = "$sym|$target"
            if (seen.contains(key)) continue
            seen.add(key)
            val dir = b.optString("direction", "range")
            val conf = (b.optDouble("confidence", 0.0) * 100).toInt()
            val arrow = if (dir == "up") "▲" else "▼"
            val mins = (dt / 60).toInt().coerceAtLeast(0)
            notifyUser(ctx, "$sym: ожидается пробой $arrow",
                "Через ~$mins мин · уверенность $conf%")
            sent++
        }
    }
    prefs(ctx).edit().putStringSet(KEY_SEEN, seen).apply()
    return sent
}

private fun fetch(url: String, token: String): String? {
    var c: HttpURLConnection? = null
    return try {
        c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000; readTimeout = 8000
            setRequestProperty("Authorization", "Bearer $token")
        }
        if (c.responseCode != 200) return null
        c.inputStream.bufferedReader().use { it.readText() }
    } catch (_: Exception) { null } finally { c?.disconnect() }
}

private fun notifyUser(ctx: Context, title: String, text: String) {
    val mgr = ctx.getSystemService(NotificationManager::class.java) ?: return
    val intent = Intent(ctx, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pi = PendingIntent.getActivity(ctx, 0, intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
        .setSmallIcon(android.R.drawable.stat_notify_chat)
        .setContentTitle(title)
        .setContentText(text)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setAutoCancel(true)
        .setContentIntent(pi)
        .build()
    mgr.notify((title + text).hashCode(), n)
}
