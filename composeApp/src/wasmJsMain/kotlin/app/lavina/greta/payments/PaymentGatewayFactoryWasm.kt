package app.lavina.greta.payments

actual object PaymentGatewayFactory {
    actual fun create(): PaymentGateway = NoopPaymentGateway()
}
