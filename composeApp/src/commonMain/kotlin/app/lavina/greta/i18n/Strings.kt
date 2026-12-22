package app.lavina.greta.i18n

/**
 * ПЕРЕВОД ПРИЛОЖЕНИЯ — RU / EN (как на сайте GRETA).
 *
 * Принципы (совпадают с сайтом):
 *   • по умолчанию РУССКИЙ;
 *   • выбор сохраняется между запусками;
 *   • переключение мгновенное, без перезагрузки;
 *   • все строки интерфейса — в одном месте (этот файл);
 *   • НЕ переводим: тикеры (XAUUSDT), цифры, единицы (ч, дн),
 *     имена моделей (они и так не показываются пользователю).
 *
 * Использование:
 *   Text(L.t("tab.market"))
 *   где L — объект Lang (см. Lang.kt), текущий язык в Lang.current.
 */
object Strings {

    /** Язык интерфейса. */
    enum class Lang(val code: String, val label: String, val flag: String) {
        RU("ru", "Русский", "🇷🇺"),
        EN("en", "English", "🇬🇧");
    }

    // ── РУССКИЙ ─────────────────────────────────────────────
    private val RU: Map<String, String> = mapOf(
        // Бренд и навигация
        "brand" to "ГРЭТА",
        "brand.sub" to "Аналитическая платформа",
        "tab.home" to "Главная",
        "tab.market" to "Рынок",
        "tab.news" to "Сентимент",
        "tab.digest" to "Дайджест",
        "tab.account" to "Аккаунт",
        "tab.tokens" to "Токены",

        // Общие
        "common.loading" to "Загрузка…",
        "common.retry" to "Повторить",
        "common.close" to "Закрыть",
        "common.cancel" to "Отмена",
        "common.ok" to "Понятно",
        "common.no_data" to "Нет данных",
        "common.error" to "Ошибка",
        "common.refresh" to "Обновить",
        "common.more" to "Подробнее",

        // Рынок
        "market.price" to "Цена",
        "market.change_24h" to "за 24 ч",
        "market.volume" to "Объём",
        "market.high_24h" to "Максимум 24 ч",
        "market.low_24h" to "Минимум 24 ч",
        "market.indicators" to "Объём · MACD · RSI",
        "market.no_indicators" to "Индикаторы недоступны",
        "market.from_cache" to "данные из кэша",
        "market.forecast" to "Прогноз",
        "market.forecast_median" to "Прогноз — пунктир (медиана)",
        "market.forecast_band" to "95% интервал прогноза",
        "market.forecast_point" to "Точка расчёта прогноза (ромб)",
        "market.breakout_up" to "Пробой вверх — треугольник старта",
        "market.breakout_down" to "Пробой вниз — треугольник старта",
        "market.rsi_zones" to "RSI — зоны 70/30",
        "market.live_price" to "Цена (сейчас) — живой отрезок",
        "market.close_line" to "Цена — линия закрытия с точками",

        // 🆕 КАРТОЧКИ ТРЕНДА (MTF)
        "trend.section" to "Мульти-тренд · 4 масштаба",
        "trend.short" to "Краткий",
        "trend.short.sub" to "12ч",
        "trend.mid" to "Средний",
        "trend.mid.sub" to "48ч",
        "trend.long" to "Длинный",
        "trend.long.sub" to "7д",
        "trend.macro" to "Макро",
        "trend.macro.sub" to "30д",
        "trend.kind.breakout" to "импульс от тренда",
        "trend.kind.rebound" to "возврат к тренду",
        "trend.kind.trend" to "устойчивый тренд",
        "trend.kind.none" to "нет сигнала",
        "trend.hint" to "Нажмите карточку — на графике появится пунктирная линия тренда",
        "trend.active" to "активна",
        "trend.progress" to "хода",

        // Сентимент
        "sent.section" to "Сентимент новостей",
        "sent.desc" to "От −1 (негатив) до +1 (позитив)",
        "sent.no_data" to "Нет данных сентимента",
        "sent.background" to "Фон рынка",
        "sent.news_list" to "Новости, формирующие сентимент",
        "sent.positive" to "Позитив",
        "sent.negative" to "Негатив",
        "sent.neutral" to "Нейтрально",

        // Дайджест
        "digest.section" to "Дайджест",
        "digest.sub" to "Почему цена движется именно так",
        "digest.updated" to "Дайджест обновляется каждые 15 минут",
        "digest.disclaimer" to "Не является инвестиционной рекомендацией",
        "digest.structure" to "Структура рынка",
        "digest.scenarios" to "Сценарии",
        "digest.resume" to "Аналитическое резюме",
        "digest.factors" to "Факторы",
        "digest.out_corridor" to "Цена вышла за коридор — идёт пересчёт",
        "digest.urgent_update" to "Обновлено по движению цены",

        // Токены
        "tokens.section" to "Токены",
        "tokens.balance" to "Баланс",
        "tokens.spent" to "Потрачено",
        "tokens.buy" to "Купить токены",
        "tokens.topup_needed" to "Пополните токены для использования",
        "tokens.topup_hint" to "Цены, новости и прогнозы недоступны без токенов",
        "tokens.low_hint" to "Осталось %d токенов — пополните заранее",
        "tokens.terms" to "Условия покупки и использования токенов",
        "tokens.notice" to "Токены — внутренняя единица платформы. Возврат невозможен.",
        "tokens.open" to "Открыть раздел токенов →",

        // Обновление
        "update.title" to "Доступно обновление",
        "update.version" to "Версия %s (сборка %d)",
        "update.size" to "Размер: %s",
        "update.button" to "Обновить",
        "update.downloading" to "Скачивание…",
        "update.verifying" to "Проверка подписи…",
        "update.installing" to "Установка…",
        "update.later" to "Позже",
        "update.forced" to "Требуется обновление",
        "update.forced_desc" to "Эта версия больше не поддерживается. Обновите приложение, чтобы продолжить.",
        "update.perm" to "Разрешите установку приложений из ГРЭТА и нажмите «Обновить» снова",
        "update.failed" to "Не удалось скачать обновление",
        "update.sha_failed" to "Контрольная сумма не совпала — обновление отклонено",
        "update.sig_failed" to "Подпись не совпадает — установка заблокирована",
        "update.stale" to "Проверьте обновление — нет сети слишком долго",

        // Аккаунт
        "account.section" to "Аккаунт",
        "account.guest" to "Гостевой режим",
        "account.device" to "Устройство",
        "account.version" to "Версия",
        "account.language" to "Язык",
        "account.about" to "О программе",
        "account.legal" to "Правовая информация",

        // Ошибки
        "error.network" to "Нет соединения с сервером",
        "error.server" to "Ошибка сервера",
        "error.tokens" to "Недостаточно токенов",
    )

    // ── ENGLISH ─────────────────────────────────────────────
    private val EN: Map<String, String> = mapOf(
        "brand" to "GRETA",
        "brand.sub" to "Analytics platform",
        "tab.home" to "Home",
        "tab.market" to "Market",
        "tab.news" to "Sentiment",
        "tab.digest" to "Digest",
        "tab.account" to "Account",
        "tab.tokens" to "Tokens",

        "common.loading" to "Loading…",
        "common.retry" to "Retry",
        "common.close" to "Close",
        "common.cancel" to "Cancel",
        "common.ok" to "Got it",
        "common.no_data" to "No data",
        "common.error" to "Error",
        "common.refresh" to "Refresh",
        "common.more" to "Details",

        "market.price" to "Price",
        "market.change_24h" to "24h change",
        "market.volume" to "Volume",
        "market.high_24h" to "24h High",
        "market.low_24h" to "24h Low",
        "market.indicators" to "Volume · MACD · RSI",
        "market.no_indicators" to "Indicators unavailable",
        "market.from_cache" to "cached data",
        "market.forecast" to "Forecast",
        "market.forecast_median" to "Forecast — dashed (median)",
        "market.forecast_band" to "95% forecast interval",
        "market.forecast_point" to "Forecast anchor point (diamond)",
        "market.breakout_up" to "Breakout up — start triangle",
        "market.breakout_down" to "Breakout down — start triangle",
        "market.rsi_zones" to "RSI — 70/30 zones",
        "market.live_price" to "Live price segment",
        "market.close_line" to "Close price line with markers",

        // 🆕 TREND CARDS
        "trend.section" to "Multi-trend · 4 scales",
        "trend.short" to "Short",
        "trend.short.sub" to "12h",
        "trend.mid" to "Mid",
        "trend.mid.sub" to "48h",
        "trend.long" to "Long",
        "trend.long.sub" to "7d",
        "trend.macro" to "Macro",
        "trend.macro.sub" to "30d",
        "trend.kind.breakout" to "trend impulse",
        "trend.kind.rebound" to "trend rebound",
        "trend.kind.trend" to "stable trend",
        "trend.kind.none" to "no signal",
        "trend.hint" to "Tap a card — a dashed trend line appears on the chart",
        "trend.active" to "active",
        "trend.progress" to "progress",

        "sent.section" to "News sentiment",
        "sent.desc" to "From −1 (negative) to +1 (positive)",
        "sent.no_data" to "No sentiment data",
        "sent.background" to "Market background",
        "sent.news_list" to "News driving sentiment",
        "sent.positive" to "Positive",
        "sent.negative" to "Negative",
        "sent.neutral" to "Neutral",

        "digest.section" to "Digest",
        "digest.sub" to "Why the price moves this way",
        "digest.updated" to "Digest updates every 15 minutes",
        "digest.disclaimer" to "Not investment advice",
        "digest.structure" to "Market structure",
        "digest.scenarios" to "Scenarios",
        "digest.resume" to "Analytical summary",
        "digest.factors" to "Factors",
        "digest.out_corridor" to "Price left the corridor — recalculating",
        "digest.urgent_update" to "Updated on price move",

        "tokens.section" to "Tokens",
        "tokens.balance" to "Balance",
        "tokens.spent" to "Spent",
        "tokens.buy" to "Buy tokens",
        "tokens.topup_needed" to "Top up tokens to continue",
        "tokens.topup_hint" to "Prices, news and forecasts are unavailable without tokens",
        "tokens.low_hint" to "%d tokens left — top up in advance",
        "tokens.terms" to "Token purchase and usage terms",
        "tokens.notice" to "Tokens are an internal platform unit. Refunds are not possible.",
        "tokens.open" to "Open tokens section →",

        "update.title" to "Update available",
        "update.version" to "Version %s (build %d)",
        "update.size" to "Size: %s",
        "update.button" to "Update",
        "update.downloading" to "Downloading…",
        "update.verifying" to "Verifying signature…",
        "update.installing" to "Installing…",
        "update.later" to "Later",
        "update.forced" to "Update required",
        "update.forced_desc" to "This version is no longer supported. Please update to continue.",
        "update.perm" to "Allow installing apps from GRETA and tap Update again",
        "update.failed" to "Could not download the update",
        "update.sha_failed" to "Checksum mismatch — update rejected",
        "update.sig_failed" to "Signature mismatch — installation blocked",
        "update.stale" to "Please check for updates — offline too long",

        "account.section" to "Account",
        "account.guest" to "Guest mode",
        "account.device" to "Device",
        "account.version" to "Version",
        "account.language" to "Language",
        "account.about" to "About",
        "account.legal" to "Legal information",

        "error.network" to "No connection to server",
        "error.server" to "Server error",
        "error.tokens" to "Insufficient tokens",
    )

    /** Словарь для языка. */
    fun dict(lang: Lang): Map<String, String> = when (lang) {
        Lang.RU -> RU
        // #E-323: EN = базовый EN-словарь + EnStrings.MAP (RU→EN для
        // строк, используемых через L.t("<русский текст>")).
        Lang.EN -> EN + EnStrings.MAP
    }

    /** Размер словаря (для тестов полноты). */
    fun size(lang: Lang): Int = dict(lang).size

    /** Ключи, отсутствующие в языке (для автопроверки). */
    fun missing(lang: Lang): List<String> {
        val base = RU.keys
        val other = dict(lang).keys
        return base.filter { it !in other }
    }
}
