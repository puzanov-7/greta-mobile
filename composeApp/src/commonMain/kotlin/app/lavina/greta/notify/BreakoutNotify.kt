package app.lavina.greta.notify

/**
 * #E-270: ФОНОВЫЕ УВЕДОМЛЕНИЯ О ПРОБОЕ (по образцу старого BreakoutNotifier).
 *
 * Сервер /api/mobile/chart/{symbol} отдаёт массив `upcoming` — ожидаемые
 * пробои (target_at, direction, confidence). Приложение периодически
 * (WorkManager, ~15-30 мин) проверяет их и показывает push-уведомление,
 * если пробой ожидается скоро и ещё не уведомляли (ключ symbol|target_at).
 *
 * ВКЛЮЧАЕТСЯ/ВЫКЛЮЧАЕТСЯ в разделе «Аккаунт».
 */

/** Включены ли уведомления о пробое (по умолчанию — да). */
expect fun breakoutNotifyEnabled(): Boolean

/** Установить вкл/выкл уведомления (переключатель в Аккаунте). */
expect fun setBreakoutNotifyEnabled(enabled: Boolean)

/**
 * Запустить/остановить фоновую проверку (WorkManager).
 * Вызывается при изменении переключателя и при старте приложения.
 */
expect fun ensureBreakoutNotifyWorker(token: String, enabled: Boolean)

/** Проверить сейчас (ручной вызов при открытии — для теста). */
expect fun triggerBreakoutCheckNow(token: String)
