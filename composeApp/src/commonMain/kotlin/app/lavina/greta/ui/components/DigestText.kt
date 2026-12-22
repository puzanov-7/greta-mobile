package app.lavina.greta.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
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
                app.lavina.greta.i18n.L.t("Дайджест формируется — обновите через минуту"),
                color = GretaColors.textDim,
                fontSize = 13.sp,
            )
        }
        return
    }

    // #E-271: КЛИКАБЕЛЬНЫЕ НОВОСТИ — по тапу модальное окно с переводом.
    var selectedNews by remember { mutableStateOf<app.lavina.greta.data.DigestNews?>(null) }
    selectedNews?.let { n ->
        NewNewsModal(n, onClose = { selectedNews = null })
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
                    d.headline.ifBlank { app.lavina.greta.i18n.L.t("Почему цена движется именно так — ${d.symbol}") },
                    color = GretaColors.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 21.sp,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    app.lavina.greta.i18n.L.t("Дайджест обновляется каждые 15 минут") +
                        if (d.createdAt > 0) {
                            app.lavina.greta.i18n.L.t(" · сформирован ${formatTs(d.createdAt)} UTC")
                        } else "",
                    color = GretaColors.textDim,
                    fontSize = 9.5.sp,
                )
            }
        }

        // ── ФИКС 17.12.2026: ПРЕДУПРЕЖДЕНИЕ ПРОБОЯ УБРАНО ИЗ ДАЙДЖЕСТА ──
        // ЗАКАЗЧИК: «Метка пробоя слишком быстро пересчитывается и
        // меняется вывод — убрать из дайджеста предупреждение пробоя».
        // Ни серверный breakout_text, ни локальный upcoming здесь
        // больше не показываем (метка остаётся на графике).
        // (удалён блок 1b: _serverBreakout + локальный fallback)


        // ── 2. Две цифры ──
        item {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val pUp = d.pUp
                if (pUp != null) {
                    MetricCard(
                        label = app.lavina.greta.i18n.L.t("P(рост)"),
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
                    // #E-271: цвет сентимента по ЗНАКУ (не серый):
                    // >0 — зелёный, <0 — красный, ровно 0 — серый.
                    MetricCard(
                        label = app.lavina.greta.i18n.L.t("Сентимент"),
                        value = String.format("%.2f", sent),
                        color = when {
                            sent > 0.0 -> GretaColors.ok
                            sent < 0.0 -> GretaColors.err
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
                    app.lavina.greta.i18n.L.t("Новости, формирующие сентимент"),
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
                        .then(
                            Modifier.clickable { selectedNews = n }
                        )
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
                    app.lavina.greta.i18n.L.t("Дайджест обновляется каждые 15 минут. ") +
                        app.lavina.greta.i18n.L.t("Не является инвестиционной рекомендацией.")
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

/**
 * #E-271: МОДАЛЬНОЕ ОКНО НОВОСТИ (по клику на заголовок).
 * Показывает переведённый на русский заголовок + оригинал + источник,
 * балл сентимента (цвет по знаку) и время.
 */
@Composable
private fun NewNewsModal(n: app.lavina.greta.data.DigestNews, onClose: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        containerColor = GretaColors.surface,
        title = {
            Text(
                app.lavina.greta.i18n.L.t("Новость"),
                color = GretaColors.text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column {
                // Заголовок переведённый (ru), если есть
                Text(
                    n.title.ifBlank { n.original },
                    color = GretaColors.text,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                // Оригинал (en) — мелким серым, если отличается
                if (n.original.isNotBlank() && n.original != n.title) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        n.original,
                        color = GretaColors.textDim.copy(alpha = 0.7f),
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val sc = n.score ?: 0.0
                    val col = when {
                        sc > 0.0 -> GretaColors.ok
                        sc < 0.0 -> GretaColors.err
                        else -> GretaColors.textDim
                    }
                    Box(Modifier.size(7.dp).background(col, RoundedCornerShape(50)))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        String.format(app.lavina.greta.i18n.L.t("сентимент %.2f"), sc),
                        color = col,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (n.source.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        Text("· ${n.source}", color = GretaColors.textDim, fontSize = 10.sp)
                    }
                }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onClose) {
                Text(app.lavina.greta.i18n.L.t("Закрыть"), color = GretaColors.accent)
            }
        },
    )
}
