package app.lavina.greta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.UpcomingBreakout
import app.lavina.greta.ui.theme.GretaColors

/**
 * МУЛЬТИТАЙМФРЕЙМОВЫЕ СИГНАЛЫ — визуализация.
 *
 * Каждый масштаб и тип сигнала получает свой цвет и подпись,
 * чтобы пользователь видел разницу между:
 *   • коротким пробоем (12ч) — быстрый, шумный;
 *   • средним (48ч)         — баланс;
 *   • недельным (168ч)      — устойчивый;
 *   • месячным (720ч)       — стратегический.
 *
 * И между типами:
 *   • breakout — выход из коридора;
 *   • rebound  — отскок от границы;
 *   • trend    — продолжение движения.
 */
data class MtfStyle(val label: String, val short: String, val color: androidx.compose.ui.graphics.Color)

fun mtfStyle(scale: String, kind: String): MtfStyle {
    val base = when (scale) {
        "short" -> MtfStyle("12ч", "К", androidx.compose.ui.graphics.Color(0xFF60A5FA))
        "mid" -> MtfStyle("48ч", "С", androidx.compose.ui.graphics.Color(0xFF34D399))
        "long" -> MtfStyle("7д", "Н", androidx.compose.ui.graphics.Color(0xFFFBBF24))
        "macro" -> MtfStyle("30д", "М", androidx.compose.ui.graphics.Color(0xFFA78BFA))
        else -> MtfStyle("—", "-", GretaColors.textDim)
    }
    // Тип меняет оттенок: breakout самый яркий, trend приглушённый
    val tint = when (kind) {
        "breakout" -> base.color
        "rebound" -> base.color.copy(alpha = 0.85f)
        "trend" -> base.color.copy(alpha = 0.65f)
        else -> base.color
    }
    return base.copy(color = tint)
}

fun kindRu(kind: String): String = when (kind) {
    "breakout" -> "пробой"
    "rebound" -> "отскок"
    "trend" -> "тренд"
    else -> ""
}

/** Компактная строка MTF-сигналов под графиком. */
@Composable
fun MtfSignalsRow(
    signals: List<UpcomingBreakout>,
    modifier: Modifier = Modifier,
) {
    if (signals.isEmpty()) return
    Column(modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
        Text(
            "МУЛЬТИТАЙМФРЕЙМ",
            color = GretaColors.textDim, fontSize = 9.sp,
            letterSpacing = 1.sp, fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            signals.take(4).forEach { s ->
                val st = mtfStyle(s.scale, s.kind)
                val up = s.direction == "up"
                val arrow = if (up) "▲" else "▼"
                Column(
                    Modifier
                        .weight(1f)
                        .background(st.color.copy(alpha = 0.10f), RoundedCornerShape(7.dp))
                        .border(1.dp, st.color.copy(alpha = 0.40f), RoundedCornerShape(7.dp))
                        .padding(vertical = 5.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "${st.label} ${kindRu(s.kind)}",
                        color = st.color, fontSize = 8.5.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 1,
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        "$arrow${(s.confidence * 100).toInt()}%",
                        color = st.color, fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        "ход ${s.progressPct.toInt()}%",
                        color = GretaColors.textDim, fontSize = 7.5.sp,
                    )
                }
            }
        }
    }
}
