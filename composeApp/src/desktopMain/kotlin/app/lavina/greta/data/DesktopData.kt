package app.lavina.greta.data

// ── actual для desktop: пакет app.lavina.greta.data ─────────

actual fun platformLog(msg: String) {
    println("[greta] $msg")
}

actual fun currentTimeMillis(): Long = System.currentTimeMillis()

actual fun nowMs(): Long = System.currentTimeMillis()
