// Локальная база ГРЭТА на встроенной СУБД «Лавина».
//
// Мост: Dart → MethodChannel("app.lavina/db") → Kotlin GretaDb → JNI → Rust.
// Даёт мгновенный отклик и работу без сети: данные, полученные с сервера,
// кэшируются и читаются локально.

import 'package:flutter/services.dart';

class LocalAsset {
  final String symbol;
  final String display;
  final String kind;
  const LocalAsset(this.symbol, this.display, this.kind);
}

class LocalDb {
  static const _ch = MethodChannel('app.lavina/db');
  static bool _ready = false;

  static bool get isReady => _ready;

  /// Открыть БД (вызывается один раз при старте).
  static Future<bool> init() async {
    try {
      _ready = await _ch.invokeMethod<bool>('ready') ?? false;
    } catch (_) {
      _ready = false;
    }
    return _ready;
  }

  /// Активы из локальной базы.
  static Future<List<LocalAsset>> assets() async {
    if (!_ready) return const [];
    try {
      final raw = await _ch.invokeMethod<List>('assets');
      if (raw == null) return const [];
      return raw
          .whereType<Map>()
          .map((m) => LocalAsset(
                (m['symbol'] ?? '') as String,
                (m['display'] ?? '') as String,
                (m['kind'] ?? '') as String,
              ))
          .toList();
    } catch (_) {
      return const [];
    }
  }

  /// Баланс токенов (локальная копия).
  static Future<int> balance() async {
    if (!_ready) return 0;
    try {
      return await _ch.invokeMethod<int>('balance') ?? 0;
    } catch (_) {
      return 0;
    }
  }

  /// Включённые вкладки: [рынок, сентимент, дайджест].
  static Future<List<bool>> tabs() async {
    if (!_ready) return const [true, true, true];
    try {
      final raw = await _ch.invokeMethod<List>('tabs') ?? [true, true, true];
      return raw.map((e) => e == true).toList();
    } catch (_) {
      return const [true, true, true];
    }
  }

  static Future<void> setTab(String tab, bool enabled) async {
    if (!_ready) return;
    try {
      await _ch.invokeMethod('setTab', {'tab': tab, 'enabled': enabled});
    } catch (_) {}
  }

  /// Сохранить настройки графика (зум, позиция, тип).
  static Future<void> saveView(String key, String value) async {
    if (!_ready) return;
    try {
      await _ch.invokeMethod('saveView', {'key': key, 'value': value});
    } catch (_) {}
  }

  /// Прочитать настройки графика.
  static Future<String?> loadView(String key) async {
    if (!_ready) return null;
    try {
      return await _ch.invokeMethod<String>('loadView', {'key': key});
    } catch (_) {
      return null;
    }
  }

  /// Очистка старых данных по TTL.
  static Future<void> vacuum() async {
    if (!_ready) return;
    try {
      await _ch.invokeMethod('vacuum');
    } catch (_) {}
  }

  /// Сбросить на диск.
  static Future<void> flush() async {
    if (!_ready) return;
    try {
      await _ch.invokeMethod('flush');
    } catch (_) {}
  }

  // ── Уведомления о пробое ─────────────────────────────────────

  /// Включены ли уведомления.
  static Future<bool> notifyEnabled() async {
    try {
      return await _ch.invokeMethod<bool>('notifyEnabled') ?? true;
    } catch (_) {
      return true;
    }
  }

  static Future<void> setNotifyEnabled(bool on) async {
    try {
      await _ch.invokeMethod('setNotifyEnabled', {'enabled': on});
    } catch (_) {}
  }

  /// За сколько часов до пробоя уведомлять.
  static Future<int> notifyWindowHours() async {
    try {
      return await _ch.invokeMethod<int>('notifyWindow') ?? 2;
    } catch (_) {
      return 2;
    }
  }

  static Future<void> setNotifyWindowHours(int h) async {
    try {
      await _ch.invokeMethod('setNotifyWindow', {'hours': h});
    } catch (_) {}
  }

  /// Отслеживаемые активы через запятую; пусто — все.
  static Future<String> notifySymbols() async {
    try {
      return await _ch.invokeMethod<String>('notifySymbols') ?? '';
    } catch (_) {
      return '';
    }
  }

  static Future<void> setNotifySymbols(String s) async {
    try {
      await _ch.invokeMethod('setNotifySymbols', {'symbols': s});
    } catch (_) {}
  }

  /// Немедленная проверка (для кнопки «Проверить сейчас»).
  /// Возвращает число найденных пробоев.
  static Future<int> checkBreakoutsNow() async {
    try {
      return await _ch.invokeMethod<int>('checkNow') ?? 0;
    } catch (_) {
      return 0;
    }
  }
}
