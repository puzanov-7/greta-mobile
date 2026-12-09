package app.lavina.greta.data

/**
 * Логирование с учётом сборки.
 *
 * В релизе вывод ПОЛНОСТЬЮ отключён: logcat доступен другим
 * приложениям с разрешением READ_LOGS, поэтому любые сообщения —
 * потенциальная утечка (баланс, id, адреса).
 *
 * Уровни: только "error" пишется всегда (для диагностики падений),
 * "info"/"debug" — только в debug-сборке.
 */
object GretaLog {
    /** Выставляется при старте из BuildConfig.DEBUG. */
    var debugEnabled: Boolean = false

    fun info(msg: String) {
        if (debugEnabled) platformLog(msg)
    }

    fun error(msg: String) {
        // Ошибки пишем всегда, но БЕЗ пользовательских данных.
        platformLog(msg)
    }
}

/** Платформенный вывод (в релизе — no-op). */
expect fun platformLog(msg: String)

/** Совместимость со старым кодом. */
fun log(msg: String) = GretaLog.info(msg)
