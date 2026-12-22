package app.lavina.greta.notify

actual fun breakoutNotifyEnabled(): Boolean = false
actual fun setBreakoutNotifyEnabled(enabled: Boolean) {}
actual fun ensureBreakoutNotifyWorker(token: String, enabled: Boolean) {}
actual fun triggerBreakoutCheckNow(token: String) {}
