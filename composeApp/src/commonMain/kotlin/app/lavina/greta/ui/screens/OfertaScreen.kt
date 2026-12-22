package app.lavina.greta.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.lavina.greta.ui.theme.GretaColors

/**
 * ПУБЛИЧНАЯ ОФЕРТА (10.12.2026).
 *
 * Заказчик: «оферту необходимо интегрировать в приложение
 * в раздел токены».
 *
 * Юридическая необходимость: при приёме онлайн-платежей
 * публичная оферта должна быть доступна из интерфейса
 * (ст. 437 ГК РФ, 54-ФЗ, ЗоЗПП).
 *
 * Текст адаптирован под мобильный экран: краткие пункты,
 * ключевые условия выделены. Полная редакция — на сайте.
 */
private data class OfertaItem(
    val heading: String?,
    val text: String,
    val isWarning: Boolean = false,
)

private val OFERTA: List<OfertaItem> = listOf(
    OfertaItem(app.lavina.greta.i18n.L.t("1. ОБЩИЕ ПОЛОЖЕНИЯ"),
        app.lavina.greta.i18n.L.t("Настоящий документ является официальной публичной офертой сервиса GRETA (https://gsign.duckdns.org) и содержит все существенные условия оказания информационно-аналитических услуг.")),
    OfertaItem(null,
        app.lavina.greta.i18n.L.t("Оплата пакета токенов означает полное и безвозвратное принятие условий настоящей Оферты (акцепт, п. 3 ст. 438 ГК РФ).")),
    OfertaItem(app.lavina.greta.i18n.L.t("2. ТЕРМИНЫ"),
        app.lavina.greta.i18n.L.t("«Сервис» — информационно-аналитическая система GRETA.\n\n«Токены» — внутренняя условная единица учёта для оплаты доступа к функциям Сервиса. НЕ являются денежными средствами, электронными деньгами, ценной бумагой или цифровой валютой. Не подлежат обмену на деньги и передаче третьим лицам.")),
    OfertaItem(app.lavina.greta.i18n.L.t("3. ПРЕДМЕТ"),
        app.lavina.greta.i18n.L.t("Сервис обязуется оказать информационно-аналитические услуги в соответствии с условиями Оферты и ценами на сайте.")),
    OfertaItem(app.lavina.greta.i18n.L.t("4. ОПИСАНИЕ УСЛУГ"),
        app.lavina.greta.i18n.L.t("Сервис предоставляет: прогнозные модели цен, аналитику сентимента, новостной дайджест, технические индикаторы, результаты ансамбля моделей.")),
    OfertaItem(app.lavina.greta.i18n.L.t("5. ВАЖНОЕ ПРЕДУПРЕЖДЕНИЕ"),
        app.lavina.greta.i18n.L.t("Все материалы Сервиса носят ИСКЛЮЧИТЕЛЬНО информационный характер и НЕ являются инвестиционной рекомендацией или гарантией доходности.\n\nСервис не осуществляет брокерскую, дилерскую или депозитарную деятельность. Покупатель принимает решения самостоятельно и несёт полную ответственность за финансовые последствия.\n\nСервис не гарантирует точность прогнозов."),
        isWarning = true),
    OfertaItem(app.lavina.greta.i18n.L.t("6. ТАРИФЫ"),
        app.lavina.greta.i18n.L.t("Загрузка графика — 150 токенов\nАнализ сентимента — 300 токенов\nНовостной дайджест — 900 токенов\nМодели и арена — бесплатно\n\nПриветственный бонус при регистрации — 22 500 токенов. Фоновое обновление не тарифицируется.")),
    OfertaItem(app.lavina.greta.i18n.L.t("7. СТОИМОСТЬ ПАКЕТОВ"),
        app.lavina.greta.i18n.L.t("22 500 токенов — 250 ₽\n90 000 токенов — 1 000 ₽\n300 000 токенов — 3 000 ₽\n1 350 000 токенов — 11 250 ₽\n\nОплата — банковскими картами и иными способами через платёжную систему. Все расчёты в рублях РФ, налоги включены.")),
    OfertaItem(app.lavina.greta.i18n.L.t("8. ВОЗВРАТ СРЕДСТВ"),
        app.lavina.greta.i18n.L.t("Покупатель вправе отказаться от пакета и потребовать возврата ДО момента использования (списания) токенов.\n\nДля возврата направьте обращение на e-mail с указанием даты, суммы, идентификатора платежа и причины.\n\nВозврат производится тем же способом в течение 10 календарных дней с момента обращения. При частичном использовании — пропорционально остатку.\n\nУслуги, оказанные в полном объёме, возврату не подлежат (кроме случаев по законодательству РФ).")),
    OfertaItem(app.lavina.greta.i18n.L.t("9. ИНТЕЛЛЕКТУАЛЬНАЯ СОБСТВЕННОСТЬ"),
        app.lavina.greta.i18n.L.t("Все материалы (тексты, графики, прогнозы, код, дизайн) — объекты авторского права. Копирование, распространение и переработка без письменного согласия запрещены.")),
    OfertaItem(app.lavina.greta.i18n.L.t("10. ОТВЕТСТВЕННОСТЬ"),
        app.lavina.greta.i18n.L.t("Сервис не несёт ответственности за финансовые потери Покупателя. Совокупная ответственность ограничена суммой последнего приобретённого пакета.")),
    OfertaItem(app.lavina.greta.i18n.L.t("11. КОНТАКТЫ"),
        app.lavina.greta.i18n.L.t("Сайт: https://gsign.duckdns.org\nРеквизиты и контактные данные — на сайте в разделе «Оферта».")),
    OfertaItem(app.lavina.greta.i18n.L.t("12. ПРОЧЕЕ"),
        app.lavina.greta.i18n.L.t("Оферта действует с момента публикации. Сервис вправе изменять условия, публикуя изменения на сайте не менее чем за 1 день. Споры разрешаются в соответствии с законодательством РФ.")),
)

@Composable
fun OfertaScreen(
    onBack: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .background(GretaColors.bg)
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            TextButton(onClick = onBack) {
                Text(app.lavina.greta.i18n.L.t("‹ Назад"), color = GretaColors.accent, fontSize = 14.sp)
            }
            Spacer(Modifier.weight(1f))
            Text(
                app.lavina.greta.i18n.L.t("ПУБЛИЧНАЯ ОФЕРТА"),
                color = GretaColors.text,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.5.sp,
            )
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(60.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(
            app.lavina.greta.i18n.L.t("Редакция от 10 декабря 2026 г."),
            color = GretaColors.textDim,
            fontSize = 10.sp,
        )
        Spacer(Modifier.height(10.dp))

        LazyColumn(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            items(OFERTA) { item ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            if (item.isWarning) GretaColors.warn.copy(alpha = 0.10f)
                            else GretaColors.surface,
                            RoundedCornerShape(10.dp),
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (item.heading != null) {
                        Text(
                            item.heading,
                            color = if (item.isWarning) GretaColors.warn else GretaColors.accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.4.sp,
                        )
                        Spacer(Modifier.height(5.dp))
                    }
                    Text(
                        item.text,
                        color = GretaColors.text,
                        fontSize = 11.5.sp,
                        lineHeight = 16.5.sp,
                    )
                }
            }
        }
    }
}
