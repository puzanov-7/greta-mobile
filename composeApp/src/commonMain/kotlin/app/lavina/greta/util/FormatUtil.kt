package app.lavina.greta.util
import app.lavina.greta.util.fmt

/**
 * МУЛЬТИПЛАТФОРМЕННЫЙ АНАЛОГ String.format (10.12.2026).
 *
 * Нужен для WASM/JS-таргета: там `String.format` отсутствует,
 * а `fmt("%.1f", x)` работает только на JVM.
 *
 * Поддерживает основные шаблоны приложения:
 *   "%.1f", "%.2f", "%.0f", "%d", "%s"
 */
fun fmt(template: String, vararg args: Any?): String {
    if (args.isEmpty()) return template
    var result = template
    var ai = 0
    val sb = StringBuilder()
    var i = 0
    while (i < result.length) {
        val c = result[i]
        if (c == '%' && i + 1 < result.length) {
            // Пропускаем флаги
            var j = i + 1
            while (j < result.length && (result[j] == '-' || result[j] == '+' ||
                       result[j] == ' ' || result[j] == '0' || result[j].isDigit())) j++
            // Пропускаем точность
            if (j < result.length && result[j] == '.') {
                j++
                while (j < result.length && result[j].isDigit()) j++
            }
            if (j < result.length) {
                val conv = result[j]
                val v = if (ai < args.size) args[ai] else ""
                ai++
                val formatted: String = when (conv) {
                    'd' -> when (v) {
                        is Int -> v.toString()
                        is Long -> v.toString()
                        is Number -> v.toLong().toString()
                        else -> v?.toString() ?: ""
                    }
                    'f' -> {
                        val d = (v as? Number)?.toDouble() ?: 0.0
                        val prec = Regex("""\d+""").find(result.substring(i, j))?.value?.toIntOrNull() ?: 6
                        roundTo(d, prec)
                    }
                    's' -> v?.toString() ?: ""
                    '%' -> { ai--; sb.append('%'); i = j + 1; continue }
                    else -> v?.toString() ?: ""
                }
                sb.append(formatted)
                i = j + 1
                continue
            }
        }
        sb.append(c)
        i++
    }
    return sb.toString()
}

/** Округление до prec знаков без java.math. */
private fun roundTo(value: Double, prec: Int): String {
    if (!value.isFinite()) return "0." + "0".repeat(prec)
    val neg = value < 0
    var v = kotlin.math.abs(value)
    var shift = 1.0
    repeat(prec) { shift *= 10.0 }
    v = kotlin.math.round(v * shift) / shift
    val whole = v.toLong()
    val fracRaw = kotlin.math.round((v - whole) * shift).toLong()
    val frac = fracRaw.toString().padStart(prec, '0')
    val s = if (prec > 0) "$whole.$frac" else "$whole"
    return if (neg && s != "0." + "0".repeat(prec)) "-$s" else s
}

/** Мультиплатформенный аналог app.lavina.greta.data.currentTimeMillis(). */
