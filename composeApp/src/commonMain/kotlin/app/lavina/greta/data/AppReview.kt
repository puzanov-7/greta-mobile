package app.lavina.greta.data

/**
 * ЗАПРОС ОЦЕНКИ ПРИЛОЖЕНИЯ (11.12.2026).
 *
 * Google Play In-App Review API:
 *  • Показывает нативное окно оценки без выхода из приложения.
 *  • Google сам решает, показывать ли окно (квота: ~1 раз в 1-3 мес).
 *  • Не требует разрешений.
 *
 * На других платформах — открывает страницу в браузере
 * или ничего не делает (desktop/wasm).
 */
expect object AppReview {
    /**
     * Попросить оценку.
     * @param activity Android Activity (нужен для Play API)
     */
    fun requestReview(activity: Any? = null)
}
