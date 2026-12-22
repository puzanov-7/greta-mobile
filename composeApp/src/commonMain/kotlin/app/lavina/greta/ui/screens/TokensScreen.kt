package app.lavina.greta.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.core.Legal
import app.lavina.greta.data.GretaApi
import app.lavina.greta.data.UsageInfo
import app.lavina.greta.data.WalletInfo
import app.lavina.greta.ui.components.LegalFooter
import app.lavina.greta.ui.components.TabAccess
import app.lavina.greta.ui.theme.GretaColors
import kotlinx.coroutines.delay

/**
 * Экран «Токены» — баланс и расход ЭТОГО устройства.
 *
 * Показывает:
 *   • баланс и потрачено всего;
 *   • за 24 часа: сколько токенов и сколько запросов;
 *   · разбивку по типам запросов (график / сентимент / дайджест / ...).
 *
 * Для каждого типа — своя строка с суммой и числом вызовов.
 * «Арена» бесплатна и в расход не попадает.
 */
@Composable
fun TokensScreen(
    api: GretaApi,
    wallet: WalletInfo?,
    modifier: Modifier = Modifier,
    tabAccess: TabAccess = TabAccess(),
    onTabAccess: (TabAccess) -> Unit = {},
    onBuyClick: () -> Unit = {},
    /** Открыть экран ввода промокода (12.12.2026). */
    onPromoClick: () -> Unit = {},
) {
    var usage by remember { mutableStateOf<UsageInfo?>(null) }

    suspend fun load() {
        api.usage()?.let { usage = it }
    }

    LaunchedEffect(Unit) { load() }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            load()
        }
    }

    val balance = wallet?.balance ?: 0L
    val dev = usage?.device
    val dayTokens = dev?.tokens24h ?: 0L
    val dayCalls = dev?.calls24h ?: 0L
    val byEndpoint = dev?.byEndpoint ?: emptyList()

    val ruName = mapOf(
        "chart" to app.lavina.greta.i18n.L.t("График цены"),
        "sentiment" to app.lavina.greta.i18n.L.t("Сентимент"),
        "digest" to app.lavina.greta.i18n.L.t("Дайджест"),
        "arena" to app.lavina.greta.i18n.L.t("Арена моделей"),
        "market" to app.lavina.greta.i18n.L.t("Обзор рынка"),
        "news" to app.lavina.greta.i18n.L.t("Новости"),
        "forecast_one" to app.lavina.greta.i18n.L.t("Один прогноз"),
        "forecasts_all" to app.lavina.greta.i18n.L.t("Все прогнозы"),
        "guest_register" to app.lavina.greta.i18n.L.t("Бонус за регистрацию"),
    )

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // ── ДОСТУП К ВКЛАДКАМ ──────────────────────────────
        // Пользователь выбирает, какие разделы ему нужны.
        // Отключённая вкладка скрыта — токены за неё НЕ списываются,
        // потому что пользователь физически туда не заходит.
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.surface, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Text(
                    app.lavina.greta.i18n.L.t("ДОСТУП К ВКЛАДКАМ"),
                    color = GretaColors.textDim, fontSize = 10.sp,
                    letterSpacing = 1.sp, fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    app.lavina.greta.i18n.L.t("Отключите ненужное — раздел исчезнет, токены за него ") +
                        app.lavina.greta.i18n.L.t("списываться не будут."),
                    color = GretaColors.textDim, fontSize = 10.sp, lineHeight = 14.sp,
                )
                Spacer(Modifier.height(10.dp))

                TabAccessRow(
                    title = app.lavina.greta.i18n.L.t("Рынок"),
                    subtitle = app.lavina.greta.i18n.L.t("график цены, прогноз, пробои"),
                    checked = tabAccess.market,
                ) { onTabAccess(tabAccess.copy(market = it)) }
                TabAccessRow(
                    title = app.lavina.greta.i18n.L.t("Сентимент"),
                    subtitle = app.lavina.greta.i18n.L.t("новостной фон и разбор новостей"),
                    checked = tabAccess.sentiment,
                ) { onTabAccess(tabAccess.copy(sentiment = it)) }
                TabAccessRow(
                    title = app.lavina.greta.i18n.L.t("Дайджест"),
                    subtitle = app.lavina.greta.i18n.L.t("текстовый разбор рынка"),
                    checked = tabAccess.digest,
                ) { onTabAccess(tabAccess.copy(digest = it)) }

                if (!tabAccess.market) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        app.lavina.greta.i18n.L.t("Вкладка «Рынок» отключена — откройте её, чтобы видеть активы."),
                        color = GretaColors.warn, fontSize = 10.sp,
                    )
                }
            }
        }

        // ── Баланс ──
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.surfaceAlt, RoundedCornerShape(14.dp))
                    .padding(16.dp)
            ) {
                Text(app.lavina.greta.i18n.L.t("БАЛАНС ТОКЕНОВ"),
                    color = GretaColors.textDim, fontSize = 10.sp,
                    letterSpacing = 1.2.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text("⚡", color = GretaColors.gold, fontSize = 22.sp)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "%,d".format(balance),
                        color = GretaColors.gold, fontSize = 30.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    app.lavina.greta.i18n.L.t("Потрачено всего: %,d").format(wallet?.totalSpent ?: 0L),
                    color = GretaColors.textDim, fontSize = 10.5.sp,
                )
                Spacer(Modifier.height(14.dp))
                // ── ПРОМОКОД (12.12.2026) ─────────────────────
                // Купили в ВК/ОК/на сайте? Введите код здесь.
                OutlinedButton(
                    onClick = onPromoClick,
                    modifier = Modifier.fillMaxWidth().height(42.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = GretaColors.accent,
                    ),
                    border = BorderStroke(1.dp, GretaColors.accent.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(app.lavina.greta.i18n.L.t("🎫 Ввести промокод"),
                        fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(8.dp))

                // ── ПОКУПКА ТОКЕНОВ ──────────────────────────────
                Button(
                    onClick = onBuyClick,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = GretaColors.gold,
                        contentColor = Color(0xFF0A1622),
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(app.lavina.greta.i18n.L.t("Купить токены"),
                        fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
                Text(
                    Legal.TOKENS_NOTICE,
                    color = GretaColors.textDim, fontSize = 9.sp,
                    lineHeight = 12.sp, modifier = Modifier.padding(top = 6.dp),
                )
            }
        }

        // ── 24 часа ──
        item {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(GretaColors.surface, RoundedCornerShape(12.dp))
                    .padding(14.dp)
            ) {
                Text(app.lavina.greta.i18n.L.t("ЭТО УСТРОЙСТВО · 24 Ч"),
                    color = GretaColors.textDim, fontSize = 10.sp,
                    letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigStat(
                        label = app.lavina.greta.i18n.L.t("Потрачено"),
                        value = "%,d".format(dayTokens),
                        unit = app.lavina.greta.i18n.L.t("токенов"),
                        color = GretaColors.gold,
                        modifier = Modifier.weight(1f),
                    )
                    BigStat(
                        label = app.lavina.greta.i18n.L.t("Запросов"),
                        value = "%,d".format(dayCalls),
                        unit = app.lavina.greta.i18n.L.t("шт"),
                        color = GretaColors.accent,
                        modifier = Modifier.weight(1f),
                    )
                }

                // ── ПО ТИПАМ ЗАПРОСОВ (11.12.2026) ─────────────
                // ЗАКАЗЧИК: «много лишнего — убрать всё кроме
                // график цены, сентимент, дайджест».
                //
                // Показываем только 3 типа, даже если трат не было
                // (тогда 0).
                Spacer(Modifier.height(14.dp))
                Text(app.lavina.greta.i18n.L.t("ПО ТИПАМ ЗАПРОСОВ"),
                    color = GretaColors.textDim, fontSize = 9.5.sp,
                    letterSpacing = 1.sp)
                Spacer(Modifier.height(6.dp))
                val order = listOf("chart", "sentiment", "digest")
                val usageByKey = byEndpoint.associateBy { it.endpoint }
                order.forEach { key ->
                    val e = usageByKey[key]
                    val tokens = e?.tokens ?: 0L
                    val calls = e?.calls ?: 0
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            ruName[key] ?: key,
                            color = if (tokens > 0) GretaColors.text else GretaColors.textDim,
                            fontSize = 11.5.sp,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "%,d".format(tokens),
                            color = if (tokens > 0) GretaColors.gold else GretaColors.textDim,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "· $calls",
                            color = GretaColors.textDim, fontSize = 10.sp,
                        )
                    }
                }
            }
        }

        item { LegalFooter() }
    }
}

@Composable
private fun BigStat(
    label: String,
    value: String,
    unit: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(label, color = GretaColors.textDim, fontSize = 9.5.sp)
        Spacer(Modifier.height(2.dp))
        Text(value, color = color, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        Text(unit, color = GretaColors.textDim, fontSize = 9.sp)
    }
}


/**
 * Строка переключателя доступа к вкладке.
 */
@Composable
private fun TabAccessRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = GretaColors.text, fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = GretaColors.textDim, fontSize = 10.sp,
                lineHeight = 13.sp)
        }
        Spacer(Modifier.width(10.dp))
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
