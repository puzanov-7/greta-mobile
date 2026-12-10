package app.lavina.greta.ui.components

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ── actual для desktop: пакет app.lavina.greta.ui.components ─

actual fun formatTs(ts: Long): String =
    SimpleDateFormat("dd.MM HH:mm", Locale("ru")).format(Date(ts))

actual fun formatTsShort(ts: Long): String =
    SimpleDateFormat("HH:mm", Locale("ru")).format(Date(ts))
