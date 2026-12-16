package app.lavina.greta.ui.components
import app.lavina.greta.util.fmt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.SentimentPoint
import app.lavina.greta.data.NewsItem
import app.lavina.greta.ui.theme.GretaColors
import kotlin.math.abs

/**
 * САМОСТОЯТЕЛЬНЫЙ график сентимента.
 *
 * Рисуется на Canvas — столбики тональности по окнам времени:
 *   • выше нуля — позитивный фон (зелёный);
 *   • ниже нуля — негативный (красный);
 *   • линия цены поверх — чтобы видеть, совпадает ли настроение
 *     с движением.
 *
 * Жесты: зум двумя пальцами, панорама одним.
 * Долгое нажатие — значение в точке.
 */
@Composable
fun SentimentChart(
    points: List<SentimentPoint>,
    news: List<NewsItem> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    var zoom by rememberSaveable { mutableFloatStateOf(1f) }
    var shift by rememberSaveable { mutableFloatStateOf(0f) }

    // ── СГЛАЖИВАНИЕ КАК НА СЕРВЕРЕ ──────────────────────────
    // Дашборд показывает не сырой score, а ВЗВЕШЕННОЕ СКОЛЬЗЯЩЕЕ
    // СРЕДНЕЕ (окно = 15% точек, от 3 до 9, взвешено по news).
    // Приложение показывало сырое значение → цифры не совпадали
    // (±0.05 и больше). Формула повторена 1:1.
    val sorted = remember(points) {
        val raw = points.sortedBy { it.t }
        if (raw.size < 3) return@remember raw
        val n = raw.size
        var win = maxOf(3, minOf(9, kotlin.math.round(n * 0.15f).toInt()))
        if (win % 2 == 0) win += 1
        val half = win / 2
        val out = ArrayList<app.lavina.greta.data.SentimentPoint>(n)
        for (i in 0 until n) {
            val lo = maxOf(0, i - half)
            val hi = minOf(n, i + half + 1)
            var sw = 0.0
            var acc = 0.0
            for (j in lo until hi) {
                // news = вес точки (сколько новостей в окне)
                val w = raw[j].news.coerceAtLeast(1).toDouble()
                acc += raw[j].score * w
                sw += w
            }
            val sm = if (sw > 0) acc / sw else raw[i].score
            out.add(raw[i].copy(score = sm.coerceIn(-1.0, 1.0)))
        }
        out
    }
    if (sorted.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text("Нет данных сентимента", color = GretaColors.textDim, fontSize = 13.sp)
        }
        return
    }

    // Статистика сверху
    // ── ФИКС 16.12.2026: «сейчас» = СЫРАЯ последняя точка (как дашборд) ──
    // ЗАКАЗЧИК: «цифра сентимента не совпадает в мобильном и на сервере».
    // ДАШБОРД: _now_val = float(scs[-1]) — СЫРОЙ последний score
    //   (sentiment_series), НЕ сглаженный (см. dashboard.py: «СТАЛО:
    //   подпись берётся из СЫРОЙ последней точки sentiment_series»).
    // БЫЛО тут: sorted.last().score — ПОСЛЕ сглаживания (окно 9) →
    //   число отличалось от дашборда.
    // СТАЛО: rawLast (сырое последнее значение из points).
    val rawSorted = remember(points) { points.sortedBy { it.t } }
    val rawLast = rawSorted.lastOrNull()?.score ?: sorted.last().score
    val lastScore = rawLast
    val avg = sorted.takeLast(20).map { it.score }.average()
    val tone = when {
        avg > 0.15 -> "позитивный"
        avg < -0.15 -> "негативный"
        else -> "нейтральный"
    }
    val toneColor = when {
        avg > 0.15 -> GretaColors.sentimentPos
        avg < -0.15 -> GretaColors.sentimentNeg
        else -> GretaColors.textDim
    }

    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Фон рынка: ", color = GretaColors.textDim, fontSize = 11.sp)
            Text(tone, color = toneColor, fontSize = 11.sp)
            Spacer(Modifier.width(12.dp))
            Text("сейчас ${fmt("%.2f", lastScore)}",
                color = GretaColors.text, fontSize = 11.sp)
        }
        Canvas(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                // Жесты убраны: управление — кнопками (как у графика
                // цены). detectTransformGestures с coerceIn(0f, 1f-1f/nz)
                // ПАДАЛ, когда nz < 1.0 (нижняя граница > верхней).
        ) {
            drawSentiment(sorted, news, zoom, shift, measurer)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSentiment(
    all: List<SentimentPoint>,
    news: List<NewsItem>,
    zoom: Float,
    shift: Float,
    measurer: androidx.compose.ui.text.TextMeasurer,
) {
    val padL = size.width * 0.10f
    // Как и на графике цены: оставляем место справа для подписей
    // значений (30/70) и последних точек, иначе край обрезается.
    val padR = size.width * 0.08f
    val padT = size.height * 0.08f
    val padB = size.height * 0.12f
    val w = size.width - padL - padR
    val h = size.height - padT - padB

    val n = all.size
    if (n == 0) return

    // ── ЗАЩИТА ОТ КРАША (найдено на живом устройстве) ─────
    // Раньше: visible = (n / zoom).toInt().coerceIn(4, n).
    // При n == 1: coerceIn(4, 1) → IllegalArgumentException
    // (нижняя граница больше верхней) — приложение падало,
    // как только сервер отдавал одну точку (свежая БД).
    if (n == 1) {
        // Одна точка: рисуем её по центру, без зума.
        drawSentimentSingle(all.first(), measurer)
        return
    }
    val minVisible = 2
    // ЗАЩИТА ОТ ПАДЕНИЯ ПРИ ПОВОРОТЕ:
    // zoom/shift восстанавливаются из rememberSaveable и могут
    // оказаться за пределами допустимого (например, zoom=0.01 →
    // n/zoom > n, или zoom=999 → 0 точек). Зажимаем явно.
    val safeZoom = zoom.coerceIn(0.5f, 50f)
    val safeShift = shift.coerceIn(0f, 1f)
    val visible = (n / safeZoom).toInt().coerceIn(minVisible, n)
    val maxStart = (n - visible).coerceAtLeast(0)
    val start = (maxStart * (1f - safeShift)).toInt().coerceIn(0, maxStart)
    // Дополнительная страховка: конец не должен выйти за размер.
    val end = (start + visible).coerceAtMost(n)
    val vis = all.subList(start, end)
    if (vis.isEmpty()) return

    // ЗАЩИТА: если все точки в одном окне времени (tMin == tMax),
    // tSpan стал бы 1.0 и линия сжалась бы в точку. Явно
    // раздвигаем на период корзины (15 минут) — линия видна.
    val tMin = vis.first().t.toDouble()
    val _tMaxRaw = vis.last().t.toDouble()
    val tMax = if (_tMaxRaw - tMin < 60.0) tMin + 900.0 else _tMaxRaw
    val tSpan = (tMax - tMin).coerceAtLeast(1.0)
    fun xOf(t: Long) = padL + ((t - tMin) / tSpan).toFloat() * w

    // ось Y: -1..1
    val midY = padT + h / 2f
    fun yOf(s: Double) = midY - (s.coerceIn(-1.0, 1.0)).toFloat() * (h / 2f) * 0.9f

    // сетка
    for (v in listOf(-1.0, -0.5, 0.0, 0.5, 1.0)) {
        val y = yOf(v)
        drawLine(
            color = if (v == 0.0) GretaColors.border else GretaColors.grid,
            start = Offset(padL, y),
            end = Offset(padL + w, y),
            strokeWidth = if (v == 0.0) 1.5f else 1f,
        )
        val t = measurer.measure(
            fmt("%.1f", v),
            style = TextStyle(color = GretaColors.textDim, fontSize = 9.sp),
        )
        drawText(t, topLeft = Offset(2f, y - t.size.height / 2f))
    }

    // ── ЛИНИЯ ЗНАКОМ, КАК В ДАШБОРДЕ ────────────────────────
    // Серверная логика (dashboard.py, _segments):
    //   • ряд разрезается на непрерывные куски ОДНОГО знака;
    //   • на границе знака вставляется точка y=0 (нет «зигзага»);
    //   • положительный кусок — зелёная ЛИНИЯ + зелёная заливка;
    //   • отрицательный — красная линия + красная заливка.
    // Раньше рисовалась одна синяя линия без деления — «нет
    // цветового сопровождения», как и заметил заказчик.
    val GREEN = GretaColors.sentimentPos      // #34D399
    val RED = GretaColors.sentimentNeg        // #F87171

    // Строим сегменты по знаку (линейная интерполяция через ноль).
    data class Seg(val pos: Boolean, val xs: List<Float>, val ys: List<Float>)
    val segs = mutableListOf<Seg>()
    run {
        var curX = mutableListOf(xOf(vis[0].t))
        var curY = mutableListOf(yOf(vis[0].score))
        var curPos = vis[0].score >= 0
        for (i in 1 until vis.size) {
            val y0 = vis[i - 1].score
            val y1 = vis[i].score
            val pos1 = y1 >= 0
            val x1 = xOf(vis[i].t)
            val yy1 = yOf(y1)
            if (pos1 == curPos) {
                curX.add(x1); curY.add(yy1)
            } else {
                // точка пересечения нуля
                val x0 = xOf(vis[i - 1].t)
                val tCross = if (y1 != y0) (-y0 / (y1 - y0)).toFloat() else 0f
                val xc = x0 + (x1 - x0) * tCross
                val yc = yOf(0.0)
                curX.add(xc); curY.add(yc)
                segs.add(Seg(curPos, curX, curY))
                curX = mutableListOf(xc, x1)
                curY = mutableListOf(yc, yy1)
                curPos = pos1
            }
        }
        segs.add(Seg(curPos, curX, curY))
    }

    // Заливка к нулю + линия для каждого сегмента
    for (seg in segs) {
        if (seg.xs.size < 2) continue
        val col = if (seg.pos) GREEN else RED
        val fillCol = if (seg.pos) GREEN.copy(alpha = 0.14f) else RED.copy(alpha = 0.14f)
        val area = Path()
        area.moveTo(seg.xs[0], midY)
        for (k in seg.xs.indices) area.lineTo(seg.xs[k], seg.ys[k])
        area.lineTo(seg.xs.last(), midY)
        area.close()
        drawPath(area, fillCol)
        val ln = Path()
        for (k in seg.xs.indices) {
            if (k == 0) ln.moveTo(seg.xs[k], seg.ys[k])
            else ln.lineTo(seg.xs[k], seg.ys[k])
        }
        drawPath(ln, col, style = Stroke(2.2f, cap = StrokeCap.Round))
    }

    // ── МЕТКИ ПРОВЕРЕННЫХ НОВОСТЕЙ (10.12.2026) ────────────
    // БАГ: раньше рисовали по `news` (List<NewsItem> — статьи),
    // которые не привязаны к линии графика. Меток не было видно.
    //
    // Сервер отдаёт в points поле `news: Int` — сколько новостей
    // попало в 15-минутное окно. Это ТО ЖЕ, что кружки на
    // дашборде. Рисуем их здесь:
    //   • цвет = знак score (зелёный/красный/нейтральный);
    //   • размер = больше новостей → крупнее точка;
    //   • белая обводка как в дашборде.
    //
    // Фильтр по hasNews позволяет не загромождать график, если
    // новостей много: показываем только окна с СИЛЬНЫМ сдвигом
    // ИЛИ с большим количеством новостей.
    // vis — видимый срез точек (уже содержит t/score/news).
    val visPoints = vis.filter { p -> p.news > 0 }
    // ── ПОКАЗЫВАТЬ И ПОЛОЖИТЕЛЬНЫЕ, И ОТРИЦАТЕЛЬНЫЕ (10.12.2026)
    // БАГ: брали top-40 по news → у негативных news=195,
    // у позитивных 8-25 → в топе были ТОЛЬКО красные точки
    // (+0 / −40 при 63 положительных на сервере).
    //
    // ТЕПЕРЬ: делим пополам — до 20 положительных и до 20
    // отрицательных. Внутри каждой группы — по |score|
    // (самые сильные новости) и свежести.
    // ── ПОКАЗЫВАТЬ ВСЕ ТОЧКИ (12.12.2026) ─────────────────────────
    // ЗАКАЗЧИК: «мало точек проверенных новостей».
    //
    // БЫЛО: лимит 40 (20 положительных + 20 отрицательных).
    //   При 490 точках на графике было видно только 40.
    //
    // СТАЛО: до 150 точек. Если больше — взвешенная прорежка:
    //   сохраняем самые сильные сигналы (|score|) + равномерно
    //   распределённые по времени, чтобы график не был пустым.
    val drawNews = if (visPoints.size <= 150) {
        visPoints.sortedBy { it.t }
    } else {
        // Прорежка: берём каждый N-й по времени (сохраняет равномерность),
        // плюс самые сильные по |score|.
        val step = kotlin.math.ceil(visPoints.size / 130.0).toInt().coerceAtLeast(1)
        val even = visPoints.filterIndexed { i, _ -> i % step == 0 }
        val strongest = visPoints
            .sortedByDescending { kotlin.math.abs(it.score) }
            .take(20)
        (even + strongest).distinctBy { it.t }.sortedBy { it.t }.take(150)
    }
    for (p in drawNews) {
        val x = xOf(p.t)
        val yLine = yOf(p.score)
        val col = when {
            p.score > 0.02 -> Color(0xFF2ECC71)
            p.score < -0.02 -> Color(0xFFE74C3C)
            else -> Color(0xFF8B95A7)
        }
        // ── СМЕЩЕНИЕ ОТ ЛИНИИ (10.12.2026) ───────────────────
        // БАГ: точки рисовались ровно на линии, перекрывая её.
        // Заказчик: «должны быть выше или ниже».
        //
        // Смещение по знаку score:
        //   > +0.02 → выше линии (вверх, «хорошая новость»)
        //   < −0.02 → ниже линии (вниз, «плохая новость»)
        //   нейтрально → чуть выше
        // Величина 10-14 px — точки не сливаются с линией.
        // ── РАЗМЕР = ВЕС (12.12.2026) ────────────────────────
        // news: 1..300+ → радиус 3..11 px (пропорционально).
        // Как в дашборде: больше новостей = крупнее точка.
        val sz = (3.0f + (p.news.coerceIn(1, 300) / 300f) * 8.0f)
        val offsetPx = when {
            p.score > 0.02 -> -(sz + 8f)   // вверх (Y растёт вниз)
            p.score < -0.02 -> (sz + 8f)   // вниз
            else -> -(sz + 5f)
        }
        val y = yLine + offsetPx

        // Тонкая вертикальная «ножка» от линии к точке —
        // видно, к какой точке графика относится новость.
        drawLine(
            color = col.copy(alpha = 0.35f),
            start = Offset(x, yLine),
            end = Offset(x, y - if (offsetPx < 0) -sz else sz),
            strokeWidth = 1f,
        )
        // Сама точка
        drawCircle(Color.White.copy(alpha = 0.30f), sz + 1.2f, Offset(x, y))
        drawCircle(col, sz, Offset(x, y))
    }

    // подписи времени
    val steps = 4
    for (i in 0..steps) {
        val t = (tMin + tSpan * i / steps).toLong()
        val x = xOf(t)
        val txt = measurer.measure(
            formatTsShort(t),
            style = TextStyle(color = GretaColors.textDim, fontSize = 9.sp),
        )
        drawText(txt, topLeft = Offset(x - txt.size.width / 2f, padT + h + 4f))
    }
}


/**
 * Одна точка сентимента: рисуем центр и значение.
 *
 * Вызывается, когда сервер отдал ровно одну точку (свежая БД или
 * только что запущенный сборщик). Раньше в этом случае падало
 * с IllegalArgumentException в coerceIn(4, 1).
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawSentimentSingle(
    p: app.lavina.greta.data.SentimentPoint,
    measurer: androidx.compose.ui.text.TextMeasurer,
) {
    val midY = size.height / 2f
    val y = midY - p.score.coerceIn(-1.0, 1.0).toFloat() * (size.height / 2f) * 0.6f
    val col = if (p.score >= 0) GretaColors.sentimentPos else GretaColors.sentimentNeg
    // ось
    drawLine(GretaColors.grid, Offset(0f, midY), Offset(size.width, midY), 1f)
    // точка
    drawCircle(col, 6f, Offset(size.width / 2f, y))
    drawLine(col.copy(alpha = 0.4f), Offset(size.width / 2f, midY),
             Offset(size.width / 2f, y), 1.5f)
    val t = measurer.measure(
        "%+.2f".format(p.score),
        style = TextStyle(color = col, fontSize = 11.sp),
    )
    drawText(t, topLeft = Offset(size.width / 2f - t.size.width / 2f, y - 22f))
}
