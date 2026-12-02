import 'dart:async';
import 'dart:io';

/// Мониторинг сети: heartbeat, статус соединения, переподключение.
///
/// Мобильный NAT убивает TCP-соединение за 1–5 минут простоя.
/// Поэтому:
///   • пока приложение на переднем плане — шлём пинг каждые 25 с;
///   • при ошибке — статус «переподключение», повтор через 3/6/12 с;
///   • при возврате из фона — сразу пинг (проверяем, живо ли).
class NetworkMonitor {
  NetworkMonitor._();
  static final NetworkMonitor instance = NetworkMonitor._();

  /// Период heartbeat. Должен быть МЕНЬШЕ NAT-таймаута (60–300 с).
  static const Duration heartbeatPeriod = Duration(seconds: 25);

  Timer? _timer;
  bool _online = true;
  int _consecutiveFailures = 0;

  final _statusCtrl = StreamController<bool>.broadcast();
  Stream<bool> get statusStream => _statusCtrl.stream;
  bool get isOnline => _online;

  /// Пинг-функция задаётся извне (чтобы не тянуть api.dart).
  Future<void> Function()? pingAction;
  void Function(bool online)? onStatusChange;

  void start() {
    stop();
    _timer = Timer.periodic(heartbeatPeriod, (_) => _tick());
  }

  void stop() {
    _timer?.cancel();
    _timer = null;
  }

  /// Вызывается, когда приложение вернулось из фона.
  Future<void> resumeNow() => _tick();

  Future<void> _tick() async {
    final action = pingAction;
    if (action == null) return;
    try {
      await action();
      _consecutiveFailures = 0;
      if (!_online) _setOnline(true);
    } on SocketException {
      _bumpFailure();
    } on TimeoutException {
      _bumpFailure();
    } on HttpException {
      _bumpFailure();
    } catch (_) {
      // Прочие ошибки (например, 401) — сеть жива, просто запрос отклонён
      _consecutiveFailures = 0;
      if (!_online) _setOnline(true);
    }
  }

  void _bumpFailure() {
    _consecutiveFailures++;
    if (_consecutiveFailures >= 2 && _online) _setOnline(false);
  }

  void _setOnline(bool v) {
    _online = v;
    _statusCtrl.add(v);
    onStatusChange?.call(v);
  }

  void dispose() {
    stop();
    _statusCtrl.close();
  }
}
