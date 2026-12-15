package app.lavina.greta.payments

/**
 * КОНТРАКТ ПЛАТЁЖНОГО ПРОВАЙДЕРА (11.12.2026).
 *
 * Реализации:
 *   • RuStorePaymentGateway (androidMain, direct-flavor)
 *   • ExternalPaymentGateway (androidMain, direct-flavor — Ozon/Robokassa)
 *   • NoopPaymentGateway (play-flavor — покупки отключены)
 */
interface PaymentGateway {
    /** Какой провайдер используется. */
    val provider: PaymentProvider

    /** Доступен ли провайдер на этом устройстве. */
    suspend fun isAvailable(): Boolean

    /** Загрузить список товаров (с ценами от магазина). */
    suspend fun loadProducts(): List<BillingProduct>

    /**
     * Запустить покупку.
     * @return результат с purchaseId для серверной проверки.
     */
    suspend fun purchase(productId: String, activity: Any? = null): PurchaseResult

    /** Подтвердить покупку после серверной проверки (RuStore). */
    suspend fun acknowledge(purchaseId: String, activity: Any? = null)

    /** Восстановить незавершённые покупки (после сбоя). */
    suspend fun restorePurchases(): List<PurchaseResult.Success>
}
