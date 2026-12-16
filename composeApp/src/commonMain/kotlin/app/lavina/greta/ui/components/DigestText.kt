package app.lavina.greta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.DigestResponse
import app.lavina.greta.ui.theme.GretaColors

/**
 * ДАЙДЖЕСТ — живой текст.
 *
 * Это НЕ журнал проверок и не таблица метрик. Пользователю нужен
 * разбор «почему цена движется именно так» — тот же текст, что на
 * сайте, который обновляется каждые 15 минут.
 *
 * Структура экрана:
 *   1. Заголовок и время формирования
 *   2. Две цифры: P(рост) и Сентимент
 *   3. Разделы разбора (структура рынка, резюме, факторы)
 *   4. Новости, формирующие сентимент
 *   5. Дисклеймер
 */
@Composable
fun DigestText(
    d: DigestResponse,
    modifier: Modifier = Modifier,
    /** Ближайший пробой (если есть) — для жёлтого предупреждения. */
    upcoming: List<app.lavina.greta.data.UpcomingBreakout> = emptyList(),
) {
    if (d.sections.isEmpty() && d.news.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(
                "Дайджест формируется — обновите через минуту",
                color = GretaColors.textDim,
                fontSize = 13.sp,
            )
        }
        return
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ── 1. Заголовок ──
        item {
            Column {
                Text(
                    d.headline.ifBlank { "Почему цена движется именно так — ${d.symbol}" },
                    color = GretaColors.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 21.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Дайджест обновляется каждые 15 минут" +
                        if (d.createdAt > 0) {
                            " · сформирован ${formatTs(d.createdAt)} UTC"
                        } else "",
                    color = GretaColors.textDim,
                    fontSize = 9.5.sp,
                )
            }
        }

        // ── 1b. ПРЕДУПРЕЖДЕНИЕ О ПРОБОЕ — ТЕКСТ С СЕРВЕРА (16.12.2026) ──
        // ЗАКАЗЧИК: «в дайджест мобильного приложения текст
        // предупреждения пробоя не совпадает с текстом на сервере».
        //
        // ПРИЧИНА: приложение сочиняло свой текст («ВОЗМОЖЕН ПРОБОЙ
        // ВВЕРХ · уровень 43,675 · через 5 ч · уверенность 39%»),
        // а серверный дайджест — «Пробой вниз: (в ближайший час к
        // 43,000$ ▼60% T50%). Движение -0.8%. Боковик 3.5%, ADX 24,
        // сжатие 0%.»
        //
        // ТЕПЕРЬ: если сервер отдал breakout_text (metrics.breakout_text
        // из digest.py / breakout_predictor.breakout_summary_text) —
        // показываем ИМЕННО ЕГО (тот же текст, что на сайте),
        // локальный текст-заглушку не рисуем.
        val _serverBreakout = d.breakoutText.trim()
        if (_serverBreakout.isNotEmpty()) {
            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(GretaColors.warn.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                        .border(1.5.dp, GretaColors.warn.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Text("⚠", color = GretaColors.warn, fontSize = 16.sp)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        _serverBreakout,
                        color = GretaColors.warn,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // ── 1b-old. ЛОКАЛЬНЫЙ ТЕКСТ (только если сервер не прислал) ──
        // (оставлен как fallback)
        if (_serverBreakout.isEmpty()) {
        // Заказчик: «предупреждение о пробое выделить жёлтым».
        // Берём ближайший будущий пробой (kind=breakout).
        // ── ФИКС 15.12.2026: «ПРОБОЙ ЧЕРЕЗ 2 Д» — СЛИШКОМ ДАЛЕКО ──
        // ЗАКАЗЧИК: «Дайджест - пробой через 2д что это значит?»
        //
        // БЫЛО: брали upcoming (активные якоря MTF) без фильтра по времени
        //       → long-якорь (horizon 72ч) → «через 2 д», уверенность 23%.
        //
        // ДАШБОРД-ОРКЕСТРАТОР (forecast.py:2986) такие не показывает:
        //       DISPLAY_MAX_HOURS = 6.0 → show=False, reason="too_far"
        //
        // СТАЛО: как в дашборде — показываем ТОЛЬКО если до пробоя ≤ 6 ч.
        val _nowSB = app.lavina.greta.data.currentTimeMillis() / 1000L
        val _nextBrk = upcoming
            .filter { u -> u.kind.isEmpty() || u.kind == "breakout" }
            .filter { u -> u.anchor > 0.0 && u.targetAt > 0L }
            .filter { u ->
                val _secsB = u.targetAt - _nowSB
                _secsB in 0..(6 * 3600L)   // ≤ 6 часов (как DISPLAY_MAX_HOURS)
            }
            .minByOrNull { it.targetAt }
        if (_nextBrk != null) {
            item {
                val _dirUp = _nextBrk.direction == "up"
                val _nowS = app.lavina.greta.data.currentTimeMillis() / 1000L
                val _secs = (_nextBrk.targetAt - _nowS).coerceAtLeast(0L)
                val _when = when {
                    _secs < 3600 -> "через ${(_secs / 60).coerceAtLeast(1)} мин"
                    _secs < 86_400 -> "через ${_secs / 3600} ч"
                    else -> "через ${_secs / 86_400} д"
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            GretaColors.warn.copy(alpha = 0.12f),
                            RoundedCornerShape(10.dp),
                        )
                        .border(
                            1.5.dp,
                            GretaColors.warn.copy(alpha = 0.85f),
                            RoundedCornerShape(10.dp),
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("⚠", color = GretaColors.warn, fontSize = 16.sp)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "ВОЗМОЖЕН ПРОБОЙ ${if (_dirUp) "ВВЕРХ" else "ВНИЗ"}",
                            color = GretaColors.warn,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.4.sp,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "уровень ${formatPrice(_nextBrk.triggerLevel)} · $_when · " +
                                "уверенность ${(_nextBrk.probUp.let { if (_dirUp) it else 1.0 - it } * 100).toInt()}%",
                            color = GretaColors.textDim,
                            fontSize = 10.5.sp,
                        )
                    }
                }
            }
        }

        }  // end if (_serverBreakout.isEmpty())

        // ── 2. Две цифры ──
        item {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val pUp = d.pUp
                if (pUp != null) {
                    MetricCard(
                        label = "P(рост)",
                        value = "${(pUp * 100).toInt()}%",
                        color = when {
                            pUp >= 0.55 -> GretaColors.ok
                            pUp <= 0.45 -> GretaColors.err
                            else -> GretaColors.warn
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
                val sent = d.sentiment
                if (sent != null) {
                    MetricCard(
                        label = "Сентимент",
                        value = String.format("%.2f", sent),
                        color = when {
                            sent > 0.15 -> GretaColors.ok
                            sent < -0.15 -> GretaColors.err
                            else -> GretaColors.textDim
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // ── 3. Разделы разбора ──
        items(d.sections) { sec ->
            val tint = when (sec.kind) {
                "structure" -> GretaColors.accent
                "news" -> GretaColors.sentimentPos
                "factors" -> GretaColors.warn
                else -> GretaColors.textDim
            }
            SectionCard(title = sec.title, text = sec.text, tint = tint)
        }

        // ── 4. Новости ──
        if (d.news.isNotEmpty()) {
            item {
                Text(
                    "Новости, формирующие сентимент",
                    color = GretaColors.text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            items(d.news) { n ->
                val col = when {
                    (n.score ?: 0.0) > 0.15 -> GretaColors.sentimentPos
                    (n.score ?: 0.0) < -0.15 -> GretaColors.sentimentNeg
                    else -> GretaColors.textDim
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(GretaColors.surface, RoundedCornerShape(8.dp))
                        .padding(9.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).background(col, RoundedCornerShape(50)))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            buildString {
                                n.score?.let { append(String.format("%.2f", it)) }
                                if (n.source.isNotBlank()) {
                                    if (isNotEmpty()) append(" · ")
                                    append(n.source)
                                }
                            },
                            color = GretaColors.textDim,
                            fontSize = 9.5.sp,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        n.title.ifBlank { n.original },
                        color = GretaColors.text,
                        fontSize = 12.sp,
                        lineHeight = 16.5.sp,
                    )
                    if (n.original.isNotBlank() && n.original != n.title) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            n.original,
                            color = GretaColors.textDim.copy(alpha = 0.6f),
                            fontSize = 9.5.sp,
                            lineHeight = 13.sp,
                        )
                    }
                }
            }
        }

        // ── 5. Дисклеймер ──
        item {
            Text(
                d.note.ifBlank {
                    "Дайджест обновляется каждые 15 минут. " +
                        "Не является инвестиционной рекомендацией."
                },
                color = GretaColors.textDim.copy(alpha = 0.65f),
                fontSize = 9.5.sp,
                lineHeight = 13.sp,
                modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
            )
        }
    }
}

@Composable
private fun MetricCard(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            // ── ЯНТАРНАЯ РАМКА (10.12.2026) ──────────────────
            // Заказчик: «карточки в дайджест должны иметь рамку
            // янтарного цвета как и в дашборде».
            .background(GretaColors.surface, RoundedCornerShape(10.dp))
            .border(1.dp, GretaColors.warn.copy(alpha = 0.35f),
                    RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Text(label, color = GretaColors.textDim, fontSize = 10.sp)
        Spacer(Modifier.height(3.dp))
        Text(value, color = color, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun SectionCard(title: String, text: String, tint: Color) {
    Column(
        Modifier
            .border(1.dp, GretaColors.warn.copy(alpha = 0.30f), RoundedCornerShape(10.dp))
            .fillMaxWidth()
            .background(GretaColors.surface, RoundedCornerShape(10.dp))
            .padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(3.dp, 14.dp)
                    .background(tint, RoundedCornerShape(2.dp))
            )
            Spacer(Modifier.width(7.dp))
            Text(
                title,
                color = GretaColors.text,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text,
            color = GretaColors.text.copy(alpha = 0.88f),
            fontSize = 12.5.sp,
            lineHeight = 18.5.sp,
        )
    }
}


/** Формат цены: 47 419.21 */
private fun formatPrice(v: Double): String {
    val s = "%,.2f".format(v)
    return s.replace(",", " ")
}
