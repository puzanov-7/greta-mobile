package app.lavina.greta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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

/**
 * КАРТОЧКИ ТРЕНДА — КЛИКАБЕЛЬНЫЕ (09.12.2026).
 *
 * ПОВЕДЕНИЕ (как на сайте GRETA):
 *   • по умолчанию ВСЕ карточки выключены (пунктирных линий нет);
 *   • клик по карточке — RADIO: включается ТОЛЬКО она, остальные
 *     гаснут. Повторный клик по активной — выключает (линия убирается);
 *   • цвет пунктирной линии на графике = цвет карточки;
 *   • включённая карточка: рамка 2dp, заливка 18%, лёгкое свечение.
 *
 * ВЫКЛЮЧЕННАЯ: рамка 1dp (40% прозрачности), без заливки и свечения.
 */
@Composable
fun MtfSignalsRow(
    signals: List<UpcomingBreakout>,
    modifier: Modifier = Modifier,
    /** Выбранный масштаб («short»/«mid»/«long»/«macro») или null. */
    selectedScale: String? = null,
    /** Колбэк выбора. Передаёт масштаб или null (снятие). */
    onSelect: (String?) -> Unit = {},
) {
    if (signals.isEmpty()) return
    Column(modifier.padding(horizontal = 4.dp, vertical = 1.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                app.lavina.greta.i18n.L.t("trend.section").uppercase(),
                color = GretaColors.textDim, fontSize = 6.5.sp,
                letterSpacing = 1.sp, fontWeight = FontWeight.Bold,
            )
            if (selectedScale != null) {
                val st = mtfStyle(selectedScale, "")
                Text(
                    "● " + app.lavina.greta.i18n.L.t("trend.active"),
                    color = st.color, fontSize = 6.5.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Spacer(Modifier.height(0.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            signals.take(4).forEach { s ->
                val st = mtfStyle(s.scale, s.kind)
                val up = s.direction == "up"
                val arrow = if (up) "▲" else "▼"
                val isOn = selectedScale == s.scale
                val scaleKey = when (s.scale) {
                    "short" -> "trend.short"
                    "mid" -> "trend.mid"
                    "long" -> "trend.long"
                    "macro" -> "trend.macro"
                    else -> ""
                }
                val subKey = when (s.scale) {
                    "short" -> "trend.short.sub"
                    "mid" -> "trend.mid.sub"
                    "long" -> "trend.long.sub"
                    "macro" -> "trend.macro.sub"
                    else -> ""
                }
                val kindKey = when (s.kind) {
                    "breakout" -> "trend.kind.breakout"
                    "rebound" -> "trend.kind.rebound"
                    "trend" -> "trend.kind.trend"
                    else -> "trend.kind.none"
                }
                Column(
                    Modifier
                        .weight(1f)
                        .then(
                            if (isOn) {
                                Modifier
                                    .background(st.color.copy(alpha = 0.18f), RoundedCornerShape(4.dp))
                                    .border(1.dp, st.color, RoundedCornerShape(4.dp))
                            } else {
                                Modifier
                                    .background(
                                        androidx.compose.ui.graphics.Color.White.copy(alpha = 0.02f),
                                        RoundedCornerShape(4.dp),
                                    )
                                    .border(1.dp, st.color.copy(alpha = 0.25f), RoundedCornerShape(4.dp))
                            }
                        )
                        .clickableNoRipple { onSelect(if (isOn) null else s.scale) }
                        .padding(vertical = 1.dp, horizontal = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        app.lavina.greta.i18n.L.t(scaleKey) + " " +
                            app.lavina.greta.i18n.L.t(subKey),
                        color = if (isOn) st.color else st.color.copy(alpha = 0.85f),
                        fontSize = 6.5.sp,
                        fontWeight = if (isOn) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(0.dp))
                    Text(
                        "$arrow${(s.confidence * 100).toInt()}%",
                        color = st.color, fontSize = 7.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        app.lavina.greta.i18n.L.t(kindKey),
                        color = GretaColors.textDim, fontSize = 5.5.sp,
                        maxLines = 1,
                    )
                    Text(
                        "${app.lavina.greta.i18n.L.t("trend.progress")} ${s.progressPct.toInt()}%",
                        color = GretaColors.textDim, fontSize = 5.5.sp,
                    )
                }
            }
        }
        if (selectedScale == null) {
            Spacer(Modifier.height(3.dp))
            Text(
                app.lavina.greta.i18n.L.t("trend.hint"),
                color = GretaColors.textDim.copy(alpha = 0.7f),
                fontSize = 7.5.sp,
            )
        }
    }
}

/** Кликабельность без волны (ретро-стиль: мгновенный отклик). */
fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.then(
        Modifier.clickable(
            interactionSource = androidx.compose.foundation.interaction.MutableInteractionSource(),
            indication = null,
            onClick = onClick,
        )
    )
