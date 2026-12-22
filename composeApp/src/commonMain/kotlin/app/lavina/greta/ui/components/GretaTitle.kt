package app.lavina.greta.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.ui.theme.GretaColors
import kotlin.math.cos
import kotlin.math.sin

/**
 * Заголовок «ГРЭТА» в стиле Wayland-Yutani.
 *
 * Compose не поддерживает CSS skewX напрямую, поэтому наклон
 * делается через graphicsLayer { rotationZ = -4f } — это ближайший
 * аналог, читаемый на телефоне.
 *
 * Свечение — три слоя shadow в TextStyle (близкое/среднее/дальнее).
 * Линии над/под — drawBehind на Canvas с градиентом.
 */
@Composable
fun GretaTitle(
    modifier: Modifier = Modifier,
    fontSize: Int = 20,
    withLogo: Boolean = true,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (withLogo) {
            GretaMark(size = 22)
            Spacer(Modifier.width(8.dp))
        }
        Box(
            modifier = Modifier
                .drawBehind {
                    val g = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            GretaColors.accent,
                            GretaColors.accent,
                            Color.Transparent,
                        ),
                        startX = 0f,
                        endX = size.width,
                    )
                    val y1 = size.height * 0.10f
                    val y2 = size.height * 0.96f
                    drawLine(g, Offset(0f, y1), Offset(size.width, y1), strokeWidth = 1f)
                    drawLine(g, Offset(0f, y2), Offset(size.width, y2), strokeWidth = 1f)
                }
                .padding(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Text(
                text = app.lavina.greta.i18n.L.t("ГРЭТА"),
                color = Color.White,
                fontSize = fontSize.sp,
                fontWeight = FontWeight.Bold,
                fontStyle = FontStyle.Italic,
                letterSpacing = (fontSize * 0.14f).sp,
                style = androidx.compose.ui.text.TextStyle(
                    shadow = androidx.compose.ui.graphics.Shadow(
                        color = GretaColors.accent.copy(alpha = 0.55f),
                        offset = Offset.Zero,
                        blurRadius = 10f,
                    ),
                ),
            )
        }
    }
}

/**
 * Логотип ГРЭТА — ПЯТИУГОЛЬНАЯ ПАУТИНКА.
 *
 * Тот же знак, что на иконке приложения и в шапке дашборда:
 * пять осей (Т·К·О·С·Н), два внутренних кольца и профиль модели.
 * Отсылка к «Карте здоровья» — визуальный язык продукта един.
 *
 * Размер задаётся в dp, все пропорции — от него.
 */
@Composable
fun GretaMark(size: Int = 22) {
    Canvas(modifier = Modifier.size(size.dp)) {
        val w = this.size.width
        val h = this.size.height
        val cx = w / 2f
        val cy = h / 2f
        val r = w * 0.44f

        // Углы пяти осей: -90, -18, 54, 126, 198 градусов
        val angles = floatArrayOf(0f, 72f, 144f, 216f, 288f)
        fun px(v: Float, a: Float): Offset {
            val rad = ((a - 90f).toDouble() * kotlin.math.PI / 180.0).toFloat()
            return Offset(cx + r * v * cos(rad), cy + r * v * sin(rad))
        }

        // 1) Внешний пятиугольник
        val outer = Path()
        angles.forEachIndexed { i, a ->
            val p = px(1f, a)
            if (i == 0) outer.moveTo(p.x, p.y) else outer.lineTo(p.x, p.y)
        }
        outer.close()
        drawPath(outer, GretaColors.accent.copy(alpha = 0.10f))
        drawPath(
            outer,
            GretaColors.accent,
            style = Stroke(width = w * 0.055f, join = StrokeJoin.Round),
        )

        // 2) Внутренние кольца 66% и 33%
        for (v in floatArrayOf(0.66f, 0.33f)) {
            val ring = Path()
            angles.forEachIndexed { i, a ->
                val p = px(v, a)
                if (i == 0) ring.moveTo(p.x, p.y) else ring.lineTo(p.x, p.y)
            }
            ring.close()
            drawPath(
                ring,
                GretaColors.accent.copy(alpha = 0.28f),
                style = Stroke(width = w * 0.018f),
            )
        }

        // 3) Оси из центра
        for (a in angles) {
            val p = px(1f, a)
            drawLine(
                GretaColors.accent.copy(alpha = 0.32f),
                Offset(cx, cy), p,
                strokeWidth = w * 0.018f,
            )
        }

        // 4) Профиль модели (значения по пяти осям)
        val vals = floatArrayOf(0.62f, 0.42f, 0.55f, 0.38f, 0.58f)
        val shape = Path()
        angles.forEachIndexed { i, a ->
            val p = px(vals[i], a)
            if (i == 0) shape.moveTo(p.x, p.y) else shape.lineTo(p.x, p.y)
        }
        shape.close()
        drawPath(shape, GretaColors.accent.copy(alpha = 0.22f))
        drawPath(
            shape,
            GretaColors.accent,
            style = Stroke(width = w * 0.045f, join = StrokeJoin.Round),
        )

        // 5) Узлы на осях
        angles.forEachIndexed { i, a ->
            val p = px(vals[i], a)
            drawCircle(GretaColors.accent, radius = w * 0.032f, center = p)
        }
        // 6) Ядро
        drawCircle(GretaColors.accent, radius = w * 0.030f, center = Offset(cx, cy))
    }
}
