package app.lavina.greta.ui.components
import app.lavina.greta.util.fmt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.ui.theme.GretaColors

/**
 * ПАНЕЛЬ НАВИГАЦИИ ГРАФИКА — КНОПКИ ВМЕСТО ЖЕСТОВ.
 *
 * Требование заказчика: убрать управление тачпадом (свайпы,
 * щипки), заменить простыми кнопками — нажал и график сдвинулся.
 *
 * Почему так лучше для этого приложения:
 *   • жесты конфликтовали с прокруткой экрана;
 *   • на телефоне свайп по свечам часто «съедался» системой;
 *   • кнопки предсказуемы и работают с первого раза.
 *
 * СИСТЕМА ЗНАЧКОВ (10.12.2026):
 *   СТРЕЛКИ = СДВИГ:      ◀ ▶ ▲ ▼
 *   КРУЖКИ   = МАСШТАБ:   ⊖ ⊕ (время), ⇕⊖ ⇕⊕ (цена), ↔⊖ ↔⊕ (будущее)
 *   ДОМ      = СБРОС:     ⌂
 *
 *   ▲▼ — сдвиг сетки по вертикали (данные двигаются вместе)
 */
/** Команда навигации графика (кнопочное управление). */
enum class NavCommand {
    None,
    PanLeft,      // прокрутка в прошлое
    PanRight,     // прокрутка в будущее
    PanUp,        // ценовая шкала вверх
    PanDown,      // ценовая шкала вниз
    ZoomIn,       // приблизить (меньше свечей)
    ZoomOut,      // отдалить (больше свечей)
    // ── РАСШИРЕНИЕ СЕТКИ (09.12.2026) ───────────────────────
    ExtendFuture, // расширить поле в будущее (правее)
    ShrinkFuture, // сузить поле будущего
    ScaleYOut,    // вертикаль шире (видно больше)
    ScaleYIn,     // вертикаль уже (детализация)
    ResetGrid,    // вернуть стандартную сетку
}

/**
 * ПАНЕЛЬ НАВИГАЦИИ ГРАФИКА.
 *
 * Два ряда:
 *   1) навигация: раньше/позже, цена вверх/вниз, зум, сброс;
 *   2) РАСШИРЕНИЕ СЕТКИ (09.12.2026):
 *        ↔  — расширить/сузить поле в будущее (правее);
 *        ↕  — вертикаль шире/уже (видно больше или детальнее);
 *        ⌂  — вернуть стандартную сетку.
 *
 * Смещение в будущее НЕ ограничено: можно листать вперёд
 * бесконечно — сетка не «упирается» в конец данных.
 */
@Composable
fun ChartNavBar(
    onPanLeft: () -> Unit,
    onPanRight: () -> Unit,
    onPanUp: () -> Unit,
    onPanDown: () -> Unit,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    // ── РАСШИРЕНИЕ СЕТКИ (09.12.2026) ───────────────────────
    onExtendFuture: () -> Unit = {},
    onShrinkFuture: () -> Unit = {},
    onScaleYOut: () -> Unit = {},
    onScaleYIn: () -> Unit = {},
    onResetGrid: () -> Unit = {},
    /** Текущее расширение в будущее (×0.22 = доля ширины). */
    futureExt: Float = 1.0f,
    /** Текущий вертикальный масштаб. */
    yScale: Float = 1.0f,
    /** Компактный режим (landscape) — кнопки ниже. */
    compact: Boolean = false,
) {
    // ── LANDSCAPE: ОДИН РЯД (11.12.2026) ──────────────────
    // Заказчик: «кнопки меньше в один ряд в самом низу».
    // 8 кнопок + сброс, высота 22dp, отступы минимальные.
    if (compact) {
        Row(
            modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            NavBtn("◀", app.lavina.greta.i18n.L.t("сдвиг влево"), onPanLeft, Modifier.weight(1f), compact = true)
            NavBtn("▶", app.lavina.greta.i18n.L.t("сдвиг вправо"), onPanRight, Modifier.weight(1f), compact = true)
            NavBtn("▲", app.lavina.greta.i18n.L.t("сдвиг вверх"), onPanUp, Modifier.weight(1f), compact = true)
            NavBtn("▼", app.lavina.greta.i18n.L.t("сдвиг вниз"), onPanDown, Modifier.weight(1f), compact = true)
            NavBtn("⊖", app.lavina.greta.i18n.L.t("зум −"), onZoomOut, Modifier.weight(1f), compact = true)
            NavBtn("⊕", app.lavina.greta.i18n.L.t("зум +"), onZoomIn, Modifier.weight(1f), compact = true)
            NavBtn("⇕", app.lavina.greta.i18n.L.t("масштаб Y"), {
                // Циклическое переключение 1.0 → 1.5 → 2.5 → 1.0
                onScaleYOut()
            }, Modifier.weight(1f), compact = true)
            NavBtn("⌂", app.lavina.greta.i18n.L.t("сброс"), {
                onReset()
                onResetGrid()
            }, Modifier.weight(1f), compact = true)
        }
        return
    }

    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        // ── РЯД 1: НАВИГАЦИЯ ────────────────────────────────
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // ── СДВИГ (стрелки) ─────────────────────────────
            NavBtn("◀", app.lavina.greta.i18n.L.t("сдвиг влево (прошлое)"), onPanLeft, Modifier.weight(1f), compact = compact)
            NavBtn("▶", app.lavina.greta.i18n.L.t("сдвиг вправо (будущее)"), onPanRight, Modifier.weight(1f), compact = compact)
            NavBtn("▲", app.lavina.greta.i18n.L.t("сдвиг вверх"), onPanUp, Modifier.weight(1f), compact = compact)
            NavBtn("▼", app.lavina.greta.i18n.L.t("сдвиг вниз"), onPanDown, Modifier.weight(1f), compact = compact)
            Spacer(Modifier.width(3.dp))
            // ── МАСШТАБ ВРЕМЕНИ (кружки ⊖⊕) ─────────────────
            NavBtn("⊖", app.lavina.greta.i18n.L.t("меньше свечей (зум −)"), onZoomOut, Modifier.weight(1f), big = true, compact = compact)
            NavBtn("⊕", app.lavina.greta.i18n.L.t("больше свечей (зум +)"), onZoomIn, Modifier.weight(1f), big = true, compact = compact)
            Spacer(Modifier.width(3.dp))
            // ── СБРОС ────────────────────────────────────────
            NavBtn("⌂", app.lavina.greta.i18n.L.t("полный сброс"), {
                onReset()
                onResetGrid()
            }, Modifier.weight(1f), compact = compact)
        }

        Spacer(Modifier.height(4.dp))

        // ── РЯД 2: РАСШИРЕНИЕ СЕТКИ ─────────────────────────
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Подпись «сетка»
            Text(
                app.lavina.greta.i18n.L.t("сетка"),
                color = GretaColors.textDim,
                fontSize = 9.sp,
                letterSpacing = 0.6.sp,
            )
            // ── МАСШТАБ ЦЕНЫ (⇕⊖ ⇕⊕) ────────────────────────
            // Отдельный значок ⇕ с кружком — не путается
            // с ▲▼ (сдвиг) и ⊖⊕ (время).
            NavBtn("⇕⊖", app.lavina.greta.i18n.L.t("цена: видно меньше"), onScaleYIn, Modifier.weight(1f), big = true, compact = compact)
            NavBtn("⇕⊕", app.lavina.greta.i18n.L.t("цена: видно больше"), onScaleYOut, Modifier.weight(1f), big = true, compact = compact)
            Spacer(Modifier.width(3.dp))
            // ── ПОЛЕ БУДУЩЕГО (↔⊖ ↔⊕) ───────────────────────
            NavBtn("↔⊖", app.lavina.greta.i18n.L.t("сузить поле будущего"), onShrinkFuture, Modifier.weight(1f), big = true, compact = compact)
            NavBtn("↔⊕", app.lavina.greta.i18n.L.t("расширить поле будущего"),
                   onExtendFuture, Modifier.weight(1f), big = true, compact = compact)
            Spacer(Modifier.width(3.dp))
            // Кнопка сброса УБРАНА из ряда 2 (10.12.2026) —
            // теперь одна кнопка ⌂ в ряду 1 делает полный сброс.

            // Индикатор текущего расширения
            Text(
                fmt("×%.1f / %.1f", futureExt, yScale),
                color = GretaColors.accent.copy(alpha = 0.8f),
                fontSize = 9.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun NavBtn(
    glyph: String,
    hint: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    big: Boolean = false,
    compact: Boolean = false,
) {
    // ── КРУПНЫЕ КНОПКИ ЗУМА (10.12.2026) ────────────────────
    // Заказчик: «⊖ ⊕ больше по размеру на всю кнопку —
    // сразу понятно как приблизить/отдалить».
    // big=true → символ крупный (~80% высоты кнопки).
    Box(
        modifier
            .height(
                when {
                    compact -> 22.dp
                    big -> 40.dp
                    else -> 36.dp
                }
            )
            .background(
                if (big) GretaColors.accent.copy(alpha = 0.10f) else GretaColors.surfaceAlt,
                RoundedCornerShape(7.dp),
            )
            .border(
                if (big) 1.5.dp else 1.dp,
                if (big) GretaColors.accent.copy(alpha = 0.55f) else GretaColors.border,
                RoundedCornerShape(7.dp),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            glyph,
            color = GretaColors.accent,
            fontSize = when {
                big && glyph.length <= 2 -> 26.sp   // ⊖ ⊕ — на всю кнопку
                big -> 20.sp                          // ⇕⊖ ↔⊕ — две части
                else -> 15.sp
            },
            fontWeight = FontWeight.Bold,
            lineHeight = if (big) 26.sp else 15.sp,
        )
    }
}
