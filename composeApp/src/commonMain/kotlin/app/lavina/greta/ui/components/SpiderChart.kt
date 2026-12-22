package app.lavina.greta.ui.components
import app.lavina.greta.util.fmt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.LinearEasing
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

    // ═══ АМОРФНАЯ АНИМАЦИЯ КАК В ДАШБОРДЕ (10.12.2026) ═══════
    // Точная копия механики сервера:
    //   1. Цикл 22 сек (как _cycle_sec в dashboard.py).
    //   2. Три синуса с НЕЦЕЛЫМИ частотами (2.37, 5.19, 8.71) —
    //      хаотичное биение, форма НЕ возвращается к исходной.
    //   3. Фазы/частоты/амплитуды свои у каждой вершины,
    //      seed = hash модели (как idx в дашборде).
    val _inf = rememberInfiniteTransition(label = "chaos")
    // Фаза цикла 0..1 за 22 секунды
    val _phase = _inf.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 22_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    ).value

    // Seed по модели — разные траектории у разных карточек
    val _seed = (model.symbol + model.display).hashCode()
    val _rnd = remember(_seed) { kotlin.random.Random(_seed) }
    val _ph = remember(_seed) { FloatArray(5) { _rnd.nextFloat() * 6.28318f } }
    val _frq = remember(_seed) { FloatArray(5) { 1.0f + _rnd.nextFloat() * 2.2f } }
    val _amp = remember(_seed) { FloatArray(5) { 0.55f + _rnd.nextFloat() * 0.40f } }

    // ── СДВИГ ФАЗЫ НА МОДЕЛЬ (как _phase_off в дашборде) ────
    // Каждая модель стартует в своей точке цикла — траектории
    // не совпадают, карточки выглядят «живыми» независимо.
    val _phaseOff = (_seed % 1000) / 1000f
    val _phaseShifted = ((_phase + _phaseOff) % 1f)

    // ── ФАЗЫ ЦИКЛА (как в дашборде) ─────────────────────────
    // 0.00..0.23 — покой (5 сек / 22) — статичный пятиугольник
    // 0.23..0.48 — распад в аморфность
    // 0.48..0.62 — ПИК (максимальный хаос)
    // 0.62..0.77 — сборка обратно
    // 0.77..1.00 — покой
    val _hold = 5.0f / 22.0f
    val _chaosAmount: Float = when {
        _phaseShifted < _hold -> 0f
        _phaseShifted < 0.48f -> ((_phaseShifted - _hold) / (0.48f - _hold)).let {
            it * it * it * it  // t^1.6 ≈ t⁴ для плавности
        }
        _phaseShifted < 0.62f -> 1f               // пик
        _phaseShifted < 0.77f -> {
            val t = (_phaseShifted - 0.62f) / (0.77f - 0.62f)
            1f - (t * t * t * t)                   // сборка
        }
        else -> 0f
    }
    // Свечение пульсирует всегда
    val _glow = 0.80f + 0.20f * (0.5f + 0.5f * kotlin.math.cos(
        (_phase * 6.28318f).toDouble()).toFloat())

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

        Canvas(Modifier.fillMaxWidth().aspectRatio(0.9f)) {
            val w = size.width
            val h = size.height
            val cx = w / 2f
            val cy = h / 2f
            val r = minOf(w, h) * 0.36f
            val vals = model.axes.toList()
            val angles = floatArrayOf(0f, 72f, 144f, 216f, 288f)
            val names = listOf(app.lavina.greta.i18n.L.t("Т"), app.lavina.greta.i18n.L.t("К"), app.lavina.greta.i18n.L.t("О"), app.lavina.greta.i18n.L.t("С"), app.lavina.greta.i18n.L.t("Н"))

            // ── ХАОС-РАДИУСЫ (10.12.2026) ────────────────────
            // Точная копия _chaos_r из дашборда:
            //   три синуса с нецелыми частотами 2.37/5.19/8.71,
            //   каждая вершина со своей фазой/частотой/амплитудой.
            //   _chaosAmount = 0 → статичный пятиугольник,
            //   _chaosAmount = 1 → максимальный хаос.
            fun chaosRadius(baseR: Float, k: Int): Float {
                if (_chaosAmount <= 0f) return baseR
                val p = _phase * 6.28318f
                val s1 = kotlin.math.sin(
                    (p * (2.37f + _frq[k]) + _ph[k]).toDouble()).toFloat()
                val s2 = kotlin.math.sin(
                    (p * (5.19f + _frq[k] * 1.7f) + _ph[k] * 2.1f).toDouble()).toFloat()
                val s3 = kotlin.math.sin(
                    (p * (8.71f + _frq[k] * 2.3f) + _ph[(k + 1) % 5]).toDouble()).toFloat()
                val beat = 1f + _amp[k] * (0.50f * s1 + 0.32f * s2 + 0.18f * s3)
                val clamped = beat.coerceIn(0.12f, 2.6f)
                // Плавно смешиваем базовый и хаос-радиус
                val mixed = 1f + (clamped - 1f) * _chaosAmount
                return baseR * mixed
            }

            fun px(v: Float, a: Float, idx: Int = 0): Offset {
                val rad = ((a - 90f).toDouble() * kotlin.math.PI / 180.0).toFloat()
                val baseR = r * v.coerceIn(0.06f, 1.0f)
                val rr = chaosRadius(baseR, idx)
                return Offset(
                    cx + rr * kotlin.math.cos(rad.toDouble()).toFloat(),
                    cy + rr * kotlin.math.sin(rad.toDouble()).toFloat(),
                )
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
            // ── ПРОФИЛЬ С ТЕКУЧЕСТЬЮ (10.12.2026) ────────────
            // Точная копия _poly_points из дашборда:
            //   • roundness = _chaosAmount (0 = строгий многоугольник,
            //     1 = каплеобразные вершины);
            //   • в каждой вершине срезаем угол на f от длины стороны;
            //   • quadraticBezierTo через саму вершину = «капля».
            //
            // Это даёт ТЕКУЧЕСТЬ: фигура не просто дёргается,
            // а перетекает из строгой геометрии в аморфность.
            val verts = mutableListOf<Offset>()
            angles.forEachIndexed { i, a -> verts.add(px(vals.getOrElse(i) { 0f }, a, i)) }
            val nv = verts.size
            val roundness = _chaosAmount   // 0..1

            val shape = Path()
            if (roundness <= 0.01f) {
                // Строгий многоугольник — острые углы
                shape.moveTo(verts[0].x, verts[0].y)
                for (i in 1 until nv) shape.lineTo(verts[i].x, verts[i].y)
                shape.close()
            } else {
                // Закруглённые/каплеобразные вершины
                for (k in 0 until nv) {
                    val pPrev = verts[(k - 1 + nv) % nv]
                    val pCur = verts[k]
                    val pNext = verts[(k + 1) % nv]
                    // Векторы от вершины к соседям
                    val v1x = pPrev.x - pCur.x; val v1y = pPrev.y - pCur.y
                    val v2x = pNext.x - pCur.x; val v2y = pNext.y - pCur.y
                    val l1 = kotlin.math.sqrt(v1x * v1x + v1y * v1y).coerceAtLeast(1e-6f)
                    val l2 = kotlin.math.sqrt(v2x * v2x + v2y * v2y).coerceAtLeast(1e-6f)
                    // Доля среза (до 42% длины меньшей стороны)
                    val f = 0.42f * roundness * minOf(l1, l2) / maxOf(l1, l2)
                    // Точки входа/выхода из угла
                    val a1x = pCur.x + v1x * f; val a1y = pCur.y + v1y * f
                    val a2x = pCur.x + v2x * f; val a2y = pCur.y + v2y * f
                    if (k == 0) shape.moveTo(a1x, a1y) else shape.lineTo(a1x, a1y)
                    // «Капля»: квадратичная кривая через саму вершину
                    shape.quadraticBezierTo(pCur.x, pCur.y, a2x, a2y)
                }
                shape.close()
            }
            drawPath(shape, color.copy(alpha = 0.22f * _glow))
            drawPath(shape, color.copy(alpha = _glow),
                     style = Stroke(1.6f + 0.4f * roundness))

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
