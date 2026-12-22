package app.lavina.greta.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.IndicatorsData
import app.lavina.greta.ui.theme.GretaColors
import kotlin.math.abs
import kotlin.math.max

/**
 * НИЖНИЕ ПАНЕЛИ БИРЖЕВОГО ГРАФИКА (как в браузере и у Bybit/Binance):
 *   • ОБЪЁМ — бары, зелёный рост / красный падение;
 *   • MACD  — линия MACD + сигнальная + гистограмма;
 *   • RSI   — линия + зоны перекупленности/перепроданности (30/70).
 *
 * Данные приходят от сервера (поле `indicators` в /api/mobile/chart):
 * массивы синхронизированы по t. Рисуем три панели под главным
 * графиком цены — полное зеркало браузерного представления.
 */
@Composable
fun IndicatorsChart(
    ind: IndicatorsData,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    if (ind.t.isEmpty()) {
        Box(modifier, contentAlignment = androidx.compose.ui.Alignment.Center) {
            Text(app.lavina.greta.i18n.L.t("Индикаторы недоступны"), color = GretaColors.textDim, fontSize = 11.sp)
        }
        return
    }

    Column(modifier) {
        // ОБЪЁМ
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            drawVolume(ind, measurer)
        }
        // MACD
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            drawMacd(ind, measurer)
        }
        // RSI
        Canvas(Modifier.fillMaxWidth().weight(1f)) {
            drawRsi(ind, measurer)
        }
    }
}

private fun DrawScope.drawVolume(ind: IndicatorsData, measurer: TextMeasurer) {
    val n = ind.t.size
    if (n == 0) return
    val w = size.width
    val h = size.height
    val padT = h * 0.10f
    val vMax = (ind.volume.maxOrNull() ?: 0.0).coerceAtLeast(1.0)

    // подпись
    val label = measurer.measure(app.lavina.greta.i18n.L.t("Объём"), TextStyle(color = GretaColors.textDim, fontSize = 8.sp))
    drawText(label, topLeft = Offset(4f, 2f))

    val bw = (w / n).coerceIn(0.5f, 8f)
    for (i in 0 until n) {
        val x = w * i / n
        val v = ind.volume[i]
        val up = if (i > 0) ind.close[i] >= ind.close[i - 1] else true
        val col = if (up) GretaColors.ok.copy(alpha = 0.55f) else GretaColors.err.copy(alpha = 0.55f)
        val bh = (v / vMax * (h - padT)).toFloat()
        drawRect(col, Offset(x - bw / 2f, h - bh), Size(bw, bh))
    }
}

private fun DrawScope.drawMacd(ind: IndicatorsData, measurer: TextMeasurer) {
    val n = ind.t.size
    if (n == 0) return
    val w = size.width
    val h = size.height
    val mid = h / 2f

    val label = measurer.measure("MACD", TextStyle(color = GretaColors.textDim, fontSize = 8.sp))
    drawText(label, topLeft = Offset(4f, 2f))

    val all = ind.macd + ind.signal + ind.hist
    val mMax = (all.maxOrNull() ?: 0.0).coerceAtLeast(1e-9)
    val mMin = (all.minOrNull() ?: 0.0).coerceAtLeast(-1e-9)
    val span = (mMax - mMin).coerceAtLeast(1e-9)

    fun y(v: Double): Float = (mid - ((v - (mMax + mMin) / 2)) / span * (h * 0.9f)).toFloat()

    // гистограмма
    for (i in 0 until n) {
        val x = w * i / n
        val hv = ind.hist[i]
        if (hv == 0.0) continue
        val col = if (hv >= 0) GretaColors.ok.copy(alpha = 0.7f) else GretaColors.err.copy(alpha = 0.7f)
        drawLine(col, Offset(x, mid), Offset(x, y(hv)), 1.2f)
    }

    // MACD линия
    val macdPath = Path()
    for (i in 0 until n) {
        val x = w * i / n
        val y = y(ind.macd[i])
        if (i == 0) macdPath.moveTo(x, y) else macdPath.lineTo(x, y)
    }
    drawPath(macdPath, GretaColors.price, style = Stroke(1.4f))

    // сигнальная
    val sigPath = Path()
    for (i in 0 until n) {
        val x = w * i / n
        val y = y(ind.signal[i])
        if (i == 0) sigPath.moveTo(x, y) else sigPath.lineTo(x, y)
    }
    drawPath(sigPath, GretaColors.forecast, style = Stroke(1.2f))
}

private fun DrawScope.drawRsi(ind: IndicatorsData, measurer: TextMeasurer) {
    val n = ind.t.size
    if (n == 0) return
    val w = size.width
    val h = size.height

    val label = measurer.measure("RSI", TextStyle(color = GretaColors.textDim, fontSize = 8.sp))
    drawText(label, topLeft = Offset(4f, 2f))

    fun y(v: Double): Float = h - (v / 100.0 * h).toFloat()

    // зоны 30/70
    drawRect(GretaColors.err.copy(alpha = 0.08f), Offset(0f, y(70.0)), Size(w, h - y(70.0)))
    drawRect(GretaColors.ok.copy(alpha = 0.08f), Offset(0f, y(30.0)), Size(w, y(0.0) - y(30.0)))
    drawLine(GretaColors.err.copy(alpha = 0.4f), Offset(0f, y(70.0)), Offset(w, y(70.0)), 1f,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))
    drawLine(GretaColors.ok.copy(alpha = 0.4f), Offset(0f, y(30.0)), Offset(w, y(30.0)), 1f,
        pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 4f)))

    // линия RSI
    val path = Path()
    for (i in 0 until n) {
        val x = w * i / n
        val yy = y(ind.rsi[i])
        if (i == 0) path.moveTo(x, yy) else path.lineTo(x, yy)
    }
    drawPath(path, Color(0xFFA78BFA), style = Stroke(1.6f))

    // подписи 30/70
    for (v in listOf(30, 70)) {
        val t = measurer.measure("$v", TextStyle(color = GretaColors.textDim, fontSize = 8.sp))
        drawText(t, topLeft = Offset(w - 18f, y(v.toDouble()) - 4f))
    }
}
