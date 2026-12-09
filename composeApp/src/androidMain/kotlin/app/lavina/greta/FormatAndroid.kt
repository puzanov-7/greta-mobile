package app.lavina.greta.ui.components

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private val utc = TimeZone.getTimeZone("UTC")

actual fun formatTs(ts: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.US)
        .apply { timeZone = utc }
        .format(Date(ts * 1000))

actual fun formatTsShort(ts: Long): String =
    SimpleDateFormat("HH:mm", Locale.US)
        .apply { timeZone = utc }
        .format(Date(ts * 1000))
