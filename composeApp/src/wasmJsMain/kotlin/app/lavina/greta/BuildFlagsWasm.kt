package app.lavina.greta

/** Web (WASM): без автообновления и без покупок. */
actual object BuildFlags {
    actual val selfUpdateEnabled: Boolean = false
    actual val forceEn: Boolean = false
    actual val tokenPurchaseEnabled: Boolean = false
}
