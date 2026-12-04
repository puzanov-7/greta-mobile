import 'dart:convert';
import 'dart:io';

import 'package:crypto/crypto.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Идентификатор устройства для привязки гостевого аккаунта.
///
/// Схема:
///   1. Нативный код (MainActivity.kt) отдаёт `Settings.Secure.ANDROID_ID` —
///      он стабилен между переустановками приложения на одном устройстве.
///   2. Добавляем имя пакета и соль → SHA-256.
///   3. Хеш уходит на сервер: одно устройство = один `guestNNNNNNN`.
///
/// Если нативный канал недоступен (например, при запуске в тестах) —
/// используем UUID в SharedPreferences. Он сбрасывается при переустановке,
/// но это лучше, чем ничего.
class DeviceId {
  static const _channel = MethodChannel('app.lavina/device');
  static const _kFallback = 'greta_device_fallback_id';
  static const _kCached = 'greta_device_hash';

  static const String packageId = 'app.lavina.greta_mobile';
  static const String appSalt = 'greta-binding-v1';

  static String? _cachedHash;
  static String? _cachedModel;

  /// SHA-256(android_id | package | salt) — стабилен на устройстве.
  static Future<String> hash() async {
    if (_cachedHash != null) return _cachedHash!;

    final prefs = await SharedPreferences.getInstance();
    final cached = prefs.getString(_kCached);
    if (cached != null && cached.isNotEmpty) {
      _cachedHash = cached;
      return cached;
    }

    final raw = await _rawDeviceId(prefs);
    final h = sha256.convert(utf8.encode('$raw|$packageId|$appSalt')).toString();
    _cachedHash = h;
    await prefs.setString(_kCached, h);
    return h;
  }

  /// Человекочитаемая модель — для журнала на сервере.
  static Future<String> model() async {
    if (_cachedModel != null) return _cachedModel!;
    if (!Platform.isAndroid) {
      _cachedModel = Platform.operatingSystem;
      return _cachedModel!;
    }
    try {
      final m = await _channel.invokeMethod<String>('model');
      _cachedModel = (m == null || m.isEmpty) ? 'Android' : m;
    } catch (_) {
      _cachedModel = 'Android';
    }
    return _cachedModel!;
  }

  /// Сырой стабильный идентификатор.
  static Future<String> _rawDeviceId(SharedPreferences prefs) async {
    if (Platform.isAndroid) {
      try {
        final id = await _channel.invokeMethod<String>('deviceId');
        if (id != null && id.isNotEmpty) return 'android:$id';
      } catch (_) {
        // канал недоступен — падаем на fallback
      }
    }
    var fb = prefs.getString(_kFallback);
    if (fb == null || fb.isEmpty) {
      fb = _randomHex(32);
      await prefs.setString(_kFallback, fb);
    }
    return 'fallback:$fb';
  }

  static String _randomHex(int bytes) {
    final rnd = DateTime.now().microsecondsSinceEpoch;
    final h = sha256.convert(utf8.encode('$rnd|$packageId')).toString();
    return h.substring(0, bytes * 2);
  }
}
