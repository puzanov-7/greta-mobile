package app.lavina.greta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.ui.theme.GretaColors

/**
 * НАСТРОЙКИ ГРАФИКА — как в TradingView / Bybit.
 *
 * Что настраивается:
 *   • тип графика: линия / область / свечи;
 *   • сетка: вкл/выкл;
 *   • прогноз: показывать/скрыть линию и коридор;
 *   • маркеры пробоя: вкл/выкл;
 *   • историю пробоев: вкл/выкл;
 *   • объём: показывать/скрыть;
 *   • правую ось цены: показывать/скрыть;
 *   • количество свечей в окне (zoom по умолчанию).
 *
 * Все настройки хранятся локально (rememberSaveable) и не
 * влияют на данные с сервера — только на отрисовку.
 */
data class ChartPreferences(
    val style: ChartStyle = ChartStyle.Line,
    val showGrid: Boolean = true,
    val showForecast: Boolean = true,
    val showForecastBand: Boolean = true,
    val showBreakouts: Boolean = true,
    val showHistory: Boolean = true,
    val showRightAxis: Boolean = true,
    val showVolume: Boolean = false,
    // ── ОКНО КАК НА ДАШБОРДЕ (10.12.2026) ───────────────────
    // Дашборд: zoom_factor=0.75 → последние 25% свечей.
    // При 500 свечах = 125 свечей.
    // Раньше 72 — шкала была уже, графики «не совпадали».
    val defaultWindow: Int = 125,
)

enum class ChartStyle(val label: String) {
    Line(app.lavina.greta.i18n.L.t("Линия")),
    Area(app.lavina.greta.i18n.L.t("Область")),
    Candles(app.lavina.greta.i18n.L.t("Свечи")),
}

/**
 * Панель настроек графика — выезжает снизу.
 */
@Composable
fun ChartSettingsPanel(
    prefs: ChartPreferences,
    onChange: (ChartPreferences) -> Unit,
    onClose: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = 460.dp)
            .background(GretaColors.surface, RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                app.lavina.greta.i18n.L.t("Настройки графика"),
                color = GretaColors.text, fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.weight(1f))
            Text(
                app.lavina.greta.i18n.L.t("Готово"),
                color = GretaColors.accent, fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clickable { onClose() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(14.dp))

        // ── Тип графика ──
        SettingLabel(app.lavina.greta.i18n.L.t("Тип графика"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ChartStyle.entries.forEach { st ->
                val sel = prefs.style == st
                Box(
                    Modifier
                        .weight(1f)
                        .border(
                            width = if (sel) 1.5.dp else 1.dp,
                            color = if (sel) GretaColors.accent
                                    else GretaColors.border,
                            shape = RoundedCornerShape(8.dp),
                        )
                        .background(
                            if (sel) GretaColors.accent.copy(alpha = 0.14f)
                            else GretaColors.surfaceAlt,
                            RoundedCornerShape(8.dp),
                        )
                        .clickable { onChange(prefs.copy(style = st)) }
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        st.label,
                        color = if (sel) GretaColors.accent else GretaColors.textDim,
                        fontSize = 11.5.sp,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        // ── Интервал свечей по умолчанию ──
        SettingLabel(app.lavina.greta.i18n.L.t("Свечей на экране"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // #E-265: расширенный набор (до 1000 свечей — окно до месяца/года)
            listOf(24, 48, 72, 120, 200, 400, 700, 1000).forEach { n ->
                val sel = prefs.defaultWindow == n
                Box(
                    Modifier
                        .weight(1f)
                        .border(
                            width = if (sel) 1.5.dp else 1.dp,
                            color = if (sel) GretaColors.accent
                                    else GretaColors.border,
                            shape = RoundedCornerShape(8.dp),
                        )
                        .background(
                            if (sel) GretaColors.accent.copy(alpha = 0.14f)
                            else GretaColors.surfaceAlt,
                            RoundedCornerShape(8.dp),
                        )
                        .clickable { onChange(prefs.copy(defaultWindow = n)) }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "$n",
                        color = if (sel) GretaColors.accent else GretaColors.textDim,
                        fontSize = 11.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(16.dp))

        // ── Переключатели ──
        SettingLabel(app.lavina.greta.i18n.L.t("Отображение"))
        ToggleRow(app.lavina.greta.i18n.L.t("Сетка"), prefs.showGrid) {
            onChange(prefs.copy(showGrid = it))
        }
        ToggleRow(app.lavina.greta.i18n.L.t("Прогноз (линия)"), prefs.showForecast) {
            onChange(prefs.copy(showForecast = it))
        }
        ToggleRow(app.lavina.greta.i18n.L.t("Коридор 95%"), prefs.showForecastBand) {
            onChange(prefs.copy(showForecastBand = it))
        }
        ToggleRow(app.lavina.greta.i18n.L.t("Метки пробоя"), prefs.showBreakouts) {
            onChange(prefs.copy(showBreakouts = it))
        }
        ToggleRow(app.lavina.greta.i18n.L.t("История пробоев"), prefs.showHistory) {
            onChange(prefs.copy(showHistory = it))
        }
        ToggleRow(app.lavina.greta.i18n.L.t("Правая шкала цены"), prefs.showRightAxis) {
            onChange(prefs.copy(showRightAxis = it))
        }
        ToggleRow(app.lavina.greta.i18n.L.t("Объём"), prefs.showVolume) {
            onChange(prefs.copy(showVolume = it))
        }

        Spacer(Modifier.height(10.dp))
        Text(
            app.lavina.greta.i18n.L.t("Настройки сохраняются на устройстве и применяются ") +
                app.lavina.greta.i18n.L.t("к обоим активам."),
            color = GretaColors.textDim, fontSize = 10.sp, lineHeight = 14.sp,
        )
    }
}

@Composable
private fun SettingLabel(text: String) {
    Text(
        text,
        color = GretaColors.textDim, fontSize = 10.sp,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = GretaColors.text, fontSize = 12.sp)
        Spacer(Modifier.weight(1f))
        // Мини-свитч без Material-зависимостей
        Box(
            Modifier
                .width(38.dp)
                .height(21.dp)
                .background(
                    if (checked) GretaColors.accent.copy(alpha = 0.35f)
                    else GretaColors.surfaceAlt,
                    RoundedCornerShape(11.dp),
                )
                .border(
                    1.dp,
                    if (checked) GretaColors.accent else GretaColors.border,
                    RoundedCornerShape(11.dp),
                ),
        ) {
            Box(
                Modifier
                    .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                    .padding(horizontal = 2.dp)
                    .size(16.dp)
                    .background(
                        if (checked) GretaColors.accent else GretaColors.textDim,
                        RoundedCornerShape(8.dp),
                    ),
            )
        }
    }
}


/**
 * Доступ к вкладкам актива.
 *
 * Отключённая вкладка не показывается и не запрашивается —
 * значит токены за неё не списываются. По умолчанию всё включено.
 */
data class TabAccess(
    val market: Boolean = true,
    val sentiment: Boolean = true,
    val digest: Boolean = true,
)
