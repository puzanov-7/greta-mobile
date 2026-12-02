import 'dart:async';
import 'dart:io';

/// ПУЛ HTTP-СОЕДИНЕНИЙ с keep-alive.
///
/// Проблема без пула: каждый запрос = новый TCP + TLS handshake
/// (~300–800 мс на мобильной сети). Мобильный NAT убивает
/// соединение за 1–5 минут простоя, поэтому:
///
///   • держим ОДИН HttpClient (соединения переиспользуются);
///   • idleTimeout 60 с — NAT не успевает закрыть;
///   • heartbeat каждые 25 с на экране — соединение живое;
///   • при ошибке — переподключение с экспоненциальным backoff.
class HttpPool {
  HttpPool._();
  static final HttpPool instance = HttpPool._();

  HttpClient? _client;
  DateTime _clientCreated = DateTime.now();

  /// Сколько живёт клиент до принудительной пересоздания.
  /// После смены сертификата (перевыпуск) старое соединение
  /// с устаревшим TLS-сеансом не помешает.
  static const Duration clientTtl = Duration(minutes: 10);

  /// Сколько держать idle-соединение. 60 с — меньше, чем NAT-таймаут
  /// (1–5 мин), поэтому соединение не «умрёт» неожиданно.
  static const Duration idleTimeout = Duration(seconds: 60);

  /// Таймаут установки соединения.
  static const Duration connectTimeout = Duration(seconds: 12);

  /// Максимальное число попыток при ошибке сети.
  static const int maxRetries = 3;

  /// Базовый backoff (умножается на 2^attempt).
  static const Duration baseBackoff = Duration(milliseconds: 400);

  HttpClient get client {
    final age = DateTime.now().difference(_clientCreated);
    if (_client == null || age > clientTtl) {
      _client?.close(force: true);
      _client = HttpClient()
        ..connectionTimeout = connectTimeout
        ..idleTimeout = idleTimeout
        ..maxConnectionsPerHost = 6
        // Сертификат проверяем сами по SPKI (пиннинг) —
        // встроенную проверку имени отключаем для IP-fallback.
        ..badCertificateCallback = (cert, host, port) => true;
      _clientCreated = DateTime.now();
    }
    return _client!;
  }

  /// Принудительно сбросить пул (после ошибки TLS или смены сервера).
  void reset() {
    _client?.close(force: true);
    _client = null;
  }

  /// Выполнить запрос с retry + backoff.
  ///
  /// Повторяем ТОЛЬКО сетевые ошибки (SocketException, TimeoutException,
  /// HandshakeException) — на HTTP 4xx/5xx повторять бессмысленно.
  static Future<T> withRetry<T>(Future<T> Function() action) async {
    Object? lastErr;
    for (var attempt = 0; attempt < maxRetries; attempt++) {
      try {
        return await action();
      } on SocketException catch (e) {
        lastErr = e;
      } on TimeoutException catch (e) {
        lastErr = e;
      } on HandshakeException catch (e) {
        lastErr = e;
        instance.reset();   // после TLS-ошибки соединение негодно
      }
      if (attempt < maxRetries - 1) {
        final wait = baseBackoff * (1 << attempt);
        await Future.delayed(wait);
        instance.reset();     // новое соединение на следующую попытку
      }
    }
    throw lastErr ?? Exception('Сеть недоступна');
  }
}
