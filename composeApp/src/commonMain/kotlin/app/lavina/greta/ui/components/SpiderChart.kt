package app.lavina.greta.ui.components
import app.lavina.greta.util.fmt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.ArenaModel
import app.lavina.greta.ui.theme.GretaColors
import kotlin.math.cos
import kotlin.math.sin

/**
 * КАРТОЧКА МОДЕЛИ — пятиугольная паутинка.
 *
 * Зеркало «Карты здоровья» дашборда сервера: пять осей
 * (Т·К·О·С·Н), три кольца, профиль модели. Оси приходят с
 * сервера — приложение только рисует, никаких вычислений.
 *
 * Цвет: зелёный (≥52% точность), голубой (46..52%),
 * оранжевый (<46%) — как на сервере.
 */
@Composable
fun ArenaModelCard(
    model: ArenaModel,
    modifier: Modifier = Modifier,
) {
    val acc = model.accuracy
    val color = when {
        acc >= 0.52 -> GretaColors.ok
        acc >= 0.46 -> GretaColors.accent
        else -> GretaColors.warn
    }
    val measurer = rememberTextMeasurer()

    Column(
        modifier
            .background(GretaColors.surface)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Заголовок с короной/мечами — только если display не пуст.
        // Пустой display = вложенная карточка (MultiAssetModelCard
        // уже нарисовал свой заголовок) — не дублируем.
        if (model.display.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                model.display,
                color = GretaColors.text,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                if (model.isKing) "👑" else "⚔️",
                fontSize = 11.sp,
            )
        }
        Spacer(Modifier.height(4.dp))

        Canvas(Modifier.fillMaxWidth().aspectRatio(1f)) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f
            val r = minOf(w, h) * 0.36f
            val vals = model.axes.toList()
            val angles = floatArrayOf(0f, 72f, 144f, 216f, 288f)
            val names = listOf("Т", "К", "О", "С", "Н")

            fun px(v: Float, a: Float): Offset {
                val rad = ((a - 90f).toDouble() * kotlin.math.PI / 180.0).toFloat()
                return Offset(cx + r * v * cos(rad), cy + r * v * sin(rad))
            }

            // Кольца
            for (ring in floatArrayOf(0.33f, 0.66f, 1f)) {
                val p = Path()
                angles.forEachIndexed { i, a ->
                    val o = px(ring, a)
                    if (i == 0) p.moveTo(o.x, o.y) else p.lineTo(o.x, o.y)
                }
                p.close()
                drawPath(p, GretaColors.grid, style = Stroke(0.6f))
            }
            // Оси
            for (a in angles) {
                drawLine(
                    GretaColors.grid,
                    Offset(cx, cy), px(1f, a),
                    strokeWidth = 0.6f,
                )
            }
            // Профиль
            val shape = Path()
            angles.forEachIndexed { i, a ->
                val o = px(vals.getOrElse(i) { 0f }, a)
                if (i == 0) shape.moveTo(o.x, o.y) else shape.lineTo(o.x, o.y)
            }
            shape.close()
            drawPath(shape, color.copy(alpha = 0.22f))
            drawPath(shape, color, style = Stroke(1.6f))

            // Подписи осей
            angles.forEachIndexed { i, a ->
                val o = px(1.22f, a)
                val t = measurer.measure(
                    names[i],
                    TextStyle(color = GretaColors.textDim, fontSize = 7.5.sp),
                )
                drawText(
                    t,
                    topLeft = Offset(
                        o.x - t.size.width / 2f,
                        o.y - t.size.height / 2f,
                    ),
                )
            }
        }

        Text(
            fmt("%.3f%%", acc * 100),
            color = color,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
