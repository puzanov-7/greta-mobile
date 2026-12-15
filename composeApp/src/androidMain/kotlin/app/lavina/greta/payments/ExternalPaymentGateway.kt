package app.lavina.greta.payments

import android.app.Activity

/**
 * Внешняя платёжка для Direct APK (Ozon/Robokassa) — 11.12.2026.
 *
 * ⚠️ Пока НЕ АКТИВНА: платёжная система в разработке.
 * Когда подключим Ozon — реализуем callback + серверную проверку.
 *
 * ВАЖНО: для Direct APK это единственный вариант, т.к. RuStore
 * Billing работает ТОЛЬКО для приложений из RuStore.
 */
class ExternalPaymentGateway : PaymentGateway {

    override val provider = PaymentProvider.EXTERNAL

    override suspend fun isAvailable(): Boolean = false // пока нет

    override suspend fun loadProducts(): List<BillingProduct> = BillingProduct.DEFAULT

    override suspend fun purchase(productId: String, activity: Any?): PurchaseResult =
        PurchaseResult.Error(
            "not_connected",
            "Платёжная система временно недоступна, скоро всё будет работать",
        )

    override suspend fun acknowledge(purchaseId: String, activity: Any?) { /* no-op */ }

    override suspend fun restorePurchases(): List<PurchaseResult.Success> = emptyList()
}
