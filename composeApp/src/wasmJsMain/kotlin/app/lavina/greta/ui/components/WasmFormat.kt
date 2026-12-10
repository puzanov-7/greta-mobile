package app.lavina.greta.ui.components

import kotlin.js.Date

private fun pad(n: Int): String = if (n < 10) "0$n" else "$n"

actual fun formatTs(ts: Long): String {
    val d = Date(ts.toDouble())
    val day = d.getDate().toInt()
    val mon = d.getMonth().toInt() + 1
    val hh = d.getHours().toInt()
    val mm = d.getMinutes().toInt()
    return "${pad(day)}.${pad(mon)} ${pad(hh)}:${pad(mm)}"
}

actual fun formatTsShort(ts: Long): String {
    val d = Date(ts.toDouble())
    return "${pad(d.getHours().toInt())}:${pad(d.getMinutes().toInt())}"
}
