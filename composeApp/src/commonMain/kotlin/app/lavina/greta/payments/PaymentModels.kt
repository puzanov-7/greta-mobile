package app.lavina.greta.payments

/**
 * МОДЕЛИ ПЛАТЕЖЕЙ (11.12.2026).
 *
 * Абстракция для разных провайдеров:
 *   • RuStore Billing (для РФ-магазина)
 *   • Внешняя платёжка (Ozon/Robokassa — для Direct APK)
 *   • none (Play-версия — покупки отключены)
 */

/** Провайдер платежей. */
enum class PaymentProvider(val id: String) {
    RUSTORE("rustore"),
    EXTERNAL("external"),
    NONE("none");

    companion object {
        fun from(id: String): PaymentProvider =
            entries.firstOrNull { it.id == id } ?: NONE
    }
}

/** Результат покупки. */
sealed class PurchaseResult {
    /** Успешно оплачено. */
    data class Success(
        /** ID транзакции у провайдера (RuStore purchase_id / Ozon order_id). */
        val purchaseId: String,
        /** ID товара (например, "tokens_22500"). */
        val productId: String,
        /** Количество токенов. */
        val tokens: Long,
        /** Сумма в копейках. */
        val amountKop: Long,
        /** Подпись/токен для серверной проверки. */
        val serverToken: String = "",
    ) : PurchaseResult()

    /** Отменено пользователем. */
    data object Cancelled : PurchaseResult()

    /** Ошибка. */
    data class Error(
        val code: String,
        val message: String,
    ) : PurchaseResult()

    /** Платёжный провайдер недоступен (нет RuStore / нет Play Services). */
    data object Unavailable : PurchaseResult()
}

/** Товар (пакет токенов). */
data class BillingProduct(
    val id: String,
    val tokens: Long,
    val amountKop: Long,
    val title: String,
    val description: String,
) {
    companion object {
        /** Стандартные пакеты (синхронизированы с сервером). */
        val DEFAULT = listOf(
            BillingProduct("tokens_22500",   22_500,   25_000, app.lavina.greta.i18n.L.t("Старт"),     app.lavina.greta.i18n.L.t("22 500 токенов")),
            BillingProduct("tokens_90000",   90_000,  100_000, app.lavina.greta.i18n.L.t("Стандарт"),  app.lavina.greta.i18n.L.t("90 000 токенов")),
            BillingProduct("tokens_300000", 300_000,  300_000, app.lavina.greta.i18n.L.t("Профи"),     app.lavina.greta.i18n.L.t("300 000 токенов")),
            BillingProduct("tokens_1350000",1_350_000,1_125_000, app.lavina.greta.i18n.L.t("Бизнес"), app.lavina.greta.i18n.L.t("1 350 000 токенов")),
        )
    }
}
