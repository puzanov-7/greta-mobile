/// Адреса API GRETA.
///
/// ВАЖНО: только ОСНОВНОЙ домен `gsign.duckdns.org`.
/// Поддомены (`api.gsign.duckdns.org`) резолвятся НЕ у всех
/// DNS-провайдеров — у части мобильных операторов они дают
/// `errno = 7 (No address associated with hostname)`.
///
/// API живёт по пути `/api/mobile/*` на том же порту 443:
///   https://gsign.duckdns.org/api/mobile/version
///
/// Сертификат — Let's Encrypt (валидный, браузеры не ругаются).
class Endpoints {
  /// Основной адрес. Порт 443 по умолчанию — проходим везде:
  /// мобильные операторы, корпоративный Wi-Fi, любые сети.
  static const String primary = 'https://gsign.duckdns.org';

  /// Резервный адрес по IP. Если DNS вообще не отвечает —
  /// подключаемся напрямую (сертификат проверяется по SPKI,
  /// имя хоста игнорируется в badCertificateCallback).
  static const List<String> fallbacks = [
    'https://93.189.146.56',
  ];

  static List<String> get all => [primary, ...fallbacks];
}

/// URL embed-страницы на сайте (для показа в WebView).
/// Приложение не качает данные, а открывает готовый график сайта.
String embedUrl(String kind, String symbol) {
  final base = Endpoints.primary;
  return '$base/embed/$kind?symbol=$symbol';
}
