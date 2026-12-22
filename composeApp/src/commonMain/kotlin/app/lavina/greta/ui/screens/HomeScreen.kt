package app.lavina.greta.ui.screens
import app.lavina.greta.util.fmt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.data.*
import app.lavina.greta.ui.components.GretaTitle
import app.lavina.greta.ui.components.LegalFooter
import app.lavina.greta.ui.theme.GretaColors
import kotlinx.coroutines.delay

/**
 * Главный экран: список активов с точностью ансамбля.
 * Обновляется каждые 10 секунд (требование).
 */
@Composable
fun HomeScreen(
    api: GretaApi,
    wallet: WalletInfo?,
    onOpenAsset: (String) -> Unit,
) {
    var overview by remember { mutableStateOf<OverviewResponse?>(null) }
    var loading by remember { mutableStateOf(true) }

    suspend fun load() {
        val o = api.overview()
        if (o != null) overview = o
        loading = false
    }

    LaunchedEffect(Unit) { load() }
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            load()
        }
    }

    Column(Modifier.fillMaxSize().background(GretaColors.bg)) {
        // Шапка
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GretaTitle(fontSize = 19)
            Spacer(Modifier.weight(1f))
            if (wallet != null) {
                Box(
                    Modifier
                        .background(GretaColors.surfaceAlt, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        "⚡ ${wallet.balance}",
                        color = GretaColors.gold,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        Text(
            app.lavina.greta.i18n.L.t("АКТИВЫ"),
            color = GretaColors.textDim,
            fontSize = 10.5.sp,
            letterSpacing = 1.2.sp,
            modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
        )

        if (loading && overview == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = GretaColors.accent, strokeWidth = 2.5.dp)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(overview?.assets ?: emptyList()) { a ->
                    AssetCard(a) { onOpenAsset(a.symbol) }
                }
                item { LegalFooter() }
            }
        }
    }
}

@Composable
private fun AssetCard(a: AssetOverview, onClick: () -> Unit) {
    // ── ОЦЕНКА ДОВЕРИЯ К ПРОГНОЗУ (не рекомендация к торговле) ──────────
    // accuracy = доля угаданных направлений (hit-rate). 50% — базовая
    // линия «как случайный выбор». Без торговых формулировок: это оценка
    // ДОВЕРИЯ к сигналу, а не призыв покупать/продавать.
    val accPct = a.avgAccuracy * 100.0
    val accVerdict = when {
        accPct >= 55.0 -> app.lavina.greta.i18n.L.t("повышенное доверие")
        accPct >= 50.0 -> app.lavina.greta.i18n.L.t("умеренное доверие")
        else -> app.lavina.greta.i18n.L.t("низкое доверие")
    }
    val accTrust = when {
        accPct >= 55.0 -> app.lavina.greta.i18n.L.t("доверие выше базового")
        accPct >= 50.0 -> app.lavina.greta.i18n.L.t("на базовом уровне")
        else -> app.lavina.greta.i18n.L.t("не выше базового")
    }
val accColor = when {
        accPct >= 55 -> GretaColors.ok
        accPct >= 50 -> GretaColors.warn
        else -> GretaColors.err
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = GretaColors.surface),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Row(
            Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Иконка актива
            Box(
                Modifier
                    .size(44.dp)
                    .background(GretaColors.gold.copy(alpha = 0.13f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (a.symbol.startsWith("BTC")) "BTC" else "XAU",
                    color = GretaColors.gold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(a.symbol,
                    color = GretaColors.text,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(2.dp))
                Text(app.lavina.greta.i18n.L.t("${a.models} моделей · доверие к прогнозу"),
                    color = GretaColors.textDim, fontSize = 11.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("${fmt("%.1f", accPct)}%",
                    color = accColor,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold)
                Text(accVerdict,
                    color = accColor.copy(alpha = 0.8f), fontSize = 8.5.sp)
                Text(accTrust,
                    color = GretaColors.textDim, fontSize = 7.5.sp)
            }
            Spacer(Modifier.width(4.dp))
            Text("›", color = GretaColors.textDim, fontSize = 18.sp)
        }
    }
}
