package app.lavina.greta

/**
 * ФЛАГИ СБОРКИ (11.12.2026).
 *
 * Разделяет «direct» (APK с сайта/GitHub) и «play» (магазины):
 *
 *   direct: автообновление + покупка токенов
 *   play:   без REQUEST_INSTALL_PACKAGES (Google Play запрещает),
 *           без покупок вне Play Billing
 *
 * Реализация — в androidMain (BuildConfig) и других target'ах (true).
 */
expect object BuildFlags {
    /** Автообновление через APK (только direct) */
    val selfUpdateEnabled: Boolean
    /** Покупка токенов за рубли (только direct) */
    val tokenPurchaseEnabled: Boolean
    /** #E-323: принудительно английская версия приложения (флейвор directEn) */
    val forceEn: Boolean
}
