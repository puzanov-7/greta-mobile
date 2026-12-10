package app.lavina.greta.data

import kotlin.js.Date

actual fun platformLog(msg: String) {
    console.log("[greta] $msg")
}

actual fun currentTimeMillis(): Long = Date.now().toLong()

actual fun nowMs(): Long = Date.now().toLong()
