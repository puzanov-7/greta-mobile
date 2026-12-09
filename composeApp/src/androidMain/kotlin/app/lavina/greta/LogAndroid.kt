package app.lavina.greta.data

/** В дебаге — в logcat, в релизе — отключено (возврат сразу). */
actual fun platformLog(msg: String) {
    if (GretaLog.debugEnabled) {
        android.util.Log.i("Greta", msg)
    }
}
