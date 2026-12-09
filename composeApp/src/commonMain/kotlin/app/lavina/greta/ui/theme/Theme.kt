package app.lavina.greta.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** Палитра ГРЭТА — тёмная, с бирюзовым акцентом (как на сайте). */
object GretaColors {
    val bg = Color(0xFF0B1220)
    val surface = Color(0xFF121B2E)
    val surfaceAlt = Color(0xFF18243C)
    val border = Color(0xFF24314C)
    val text = Color(0xFFE2E8F0)
    val textDim = Color(0xFF8FA6BD)
    val accent = Color(0xFF38BDF8)
    val accentDim = Color(0xFF33809B)
    val ok = Color(0xFF34D399)
    val warn = Color(0xFFFBBF24)
    val err = Color(0xFFF87171)
    val gold = Color(0xFFEAB308)

    // ── ГРАФИКИ: ЕДИНЫЙ БРЕНД С САЙТОМ (09.12.2026) ────────
    // Источник правды — chart_service.py на сервере.
    // Любое изменение цвета на сайте → здесь тоже.
    val price = Color(0xFF00D4FF)         // цена закрытия (line+marker)
    val candleUp = Color(0xFF00FF88)      // свеча/рост — сайт: #00ff88
    val candleDown = Color(0xFFFF4466)    // свеча/падение — сайт: #ff4466
    val lineage = Color(0xFF00D4FF)       // линия закрытия — сайт: #00d4ff
    val lineageFill = Color(0x2200D4FF)   // градиент под линией
    val rightAxis = Color(0xFFCBD5E1)     // ярлык цены справа
    val crosshair = Color(0x66788CA8)     // перекрестие
    val forecast = Color(0xFFFFAA44)      // прогноз (пунктир) — сайт: #ffaa44
    val forecastLo = Color(0x33FFAA44)    // 95% интервал — низ
    val forecastHi = Color(0x33FFAA44)    // 95% интервал — верх
    val forecastDot = Color(0xFFFFAA44)   // ромб точки расчёта
    val markUp = Color(0xFF00FF88)        // пробой вверх — сайт: #00ff88
    val markDown = Color(0xFFFF4466)      // пробой вниз — сайт: #ff4466
    val sentimentPos = Color(0xFF34D399)  // сентимент позитив
    val sentimentNeg = Color(0xFFF87171)  // сентимент негатив
    // Индикаторы — как на сайте
    val volume = Color(0xFF00D4FF)        // объём
    val macd = Color(0xFFA78BFA)          // MACD — сайт: #a78bfa
    val rsi = Color(0xFFA78BFA)           // RSI — сайт: #a78bfa
    val rsiUpper = Color(0xFFFF4466)      // зона 70
    val rsiLower = Color(0xFF00FF88)      // зона 30
    val grid = Color(0x22FFFFFF)
}

private val colors = darkColorScheme(
    primary = GretaColors.accent,
    onPrimary = Color(0xFF05121A),
    secondary = GretaColors.accentDim,
    background = GretaColors.bg,
    onBackground = GretaColors.text,
    surface = GretaColors.surface,
    onSurface = GretaColors.text,
    surfaceVariant = GretaColors.surfaceAlt,
    onSurfaceVariant = GretaColors.textDim,
    outline = GretaColors.border,
    error = GretaColors.err,
)

@Composable
fun GretaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
