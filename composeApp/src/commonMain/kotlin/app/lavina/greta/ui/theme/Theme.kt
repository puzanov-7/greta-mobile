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

    // Графики
    val price = Color(0xFF00D4FF)
    val candleUp = Color(0xFF2ECC8F)      // зелёная свеча (рост)
    val candleDown = Color(0xFFE5484D)    // красная свеча (падение)
    val lineage = Color(0xFF3DD6C3)       // линия закрытия
    val lineageFill = Color(0x223DD6C3)   // градиент под линией
    val rightAxis = Color(0xFFCBD5E1)     // ярлык цены справа
    val crosshair = Color(0x66788CA8)     // перекрестие
    val forecast = Color(0xFFFFAA44)
    val forecastLo = Color(0x33FFAA44)
    val forecastHi = Color(0x33FFAA44)
    val markUp = Color(0xFF34D399)
    val markDown = Color(0xFFF87171)
    val sentimentPos = Color(0xFF34D399)
    val sentimentNeg = Color(0xFFF87171)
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
