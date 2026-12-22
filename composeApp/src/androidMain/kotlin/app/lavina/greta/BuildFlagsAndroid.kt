package app.lavina.greta

/** Android: флаги из BuildConfig (зависят от flavor). */
actual object BuildFlags {
    actual val selfUpdateEnabled: Boolean = BuildConfig.SELF_UPDATE_ENABLED
    actual val tokenPurchaseEnabled: Boolean = BuildConfig.TOKEN_PURCHASE_ENABLED
    actual val forceEn: Boolean = BuildConfig.FORCE_EN
}
