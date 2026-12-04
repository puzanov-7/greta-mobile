package app.lavina.greta_mobile

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * Фоновая проверка пробоев.
 *
 * Запускается WorkManager'ом с выбранным в настройках периодом
 * (по умолчанию раз в 30 минут — минимальный практичный интервал
 * для Android: чаще система всё равно не даст без ущерба батарее).
 *
 * Проверяет пробои по всем актив��м (или выбранным) и показывает
 * push-уведомление, если пробой ожидается в заданном окне.
 */
class BreakoutWorker(
    ctx: Context,
    params: WorkerParameters
) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        return try {
            val prefs = ctx.getSharedPreferences("greta_auth", Context.MODE_PRIVATE)
            val token = prefs.getString("token", "") ?: ""
            val base = prefs.getString("base_url", "https://gsign.duckdns.org")
                ?: "https://gsign.duckdns.org"
            val n = BreakoutNotifier.checkAndNotify(ctx, base, token)
            android.util.Log.i("BreakoutWorker", "проверено, новых уведомлений: $n")
            Result.success()
        } catch (e: Throwable) {
            android.util.Log.w("BreakoutWorker", "ошибка: ${e.message}")
            Result.retry()
        }
    }
}
