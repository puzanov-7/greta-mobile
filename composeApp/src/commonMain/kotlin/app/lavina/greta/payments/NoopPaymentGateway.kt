package app.lavina.greta.payments

/** Заглушка: покупки недоступны (Play-версия, desktop, wasm). */
class NoopPaymentGateway : PaymentGateway {
    override val provider = PaymentProvider.NONE
    override suspend fun isAvailable() = false
    override suspend fun loadProducts(): List<BillingProduct> = BillingProduct.DEFAULT
    override suspend fun purchase(productId: String, activity: Any?): PurchaseResult =
        PurchaseResult.Unavailable
    override suspend fun acknowledge(purchaseId: String, activity: Any?) { /* no-op */ }
    override suspend fun restorePurchases(): List<PurchaseResult.Success> = emptyList()
}
