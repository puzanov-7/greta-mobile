import 'dart:io';
import 'package:flutter/foundation.dart';

/// Автообновление приложения.
///
/// При запуске приложение спрашивает `GET /api/mobile/version` и
/// сравнивает `latest_version` со своей. Если на сервере новее —
/// показывает экран обновления со ссылкой на APK с GitHub.
///
/// `min_supported` — принудительное обновление: если версия ниже,
/// приложение не пускает в дашборд.
class AppUpdate {
  /// Текущая версия приложения. Меняется при сборке.
  static const String currentVersion = '1.0.9';
  static const int currentBuild = 10;

  final String latestVersion;
  final int latestBuild;
  final String minSupported;
  final String apkUrl;
  final String pageUrl;
  final String changelog;
  final bool maintenance;

  AppUpdate({
    required this.latestVersion,
    required this.latestBuild,
    required this.minSupported,
    required this.apkUrl,
    required this.pageUrl,
    required this.changelog,
    required this.maintenance,
  });

  /// Есть ли новая версия.
  bool get hasUpdate => latestBuild > currentBuild;

  /// Обязательно ли обновиться (текущая ниже минимальной).
  bool get forceUpdate {
    final cur = _parse(currentVersion);
    final min = _parse(minSupported);
    return _compare(cur, min) < 0;
  }

  static AppUpdate fromJson(Map<String, dynamic> j) => AppUpdate(
        latestVersion: (j['latest_version'] ?? '').toString(),
        latestBuild: (j['latest_build'] as num?)?.toInt() ?? 0,
        minSupported: (j['min_supported'] ?? '').toString(),
        apkUrl: (j['apk_url'] ?? '').toString(),
        pageUrl: (j['page_url'] ?? '').toString(),
        changelog: (j['changelog'] ?? '').toString(),
        maintenance: j['maintenance'] == true,
      );

  static List<int> _parse(String v) {
    final clean = v.split('+').first.trim();
    return clean.split('.').map((p) => int.tryParse(p) ?? 0).toList();
  }

  static int _compare(List<int> a, List<int> b) {
    final n = a.length > b.length ? a.length : b.length;
    for (var i = 0; i < n; i++) {
      final x = i < a.length ? a[i] : 0;
      final y = i < b.length ? b[i] : 0;
      if (x != y) return x < y ? -1 : 1;
    }
    return 0;
  }

  /// Платформа поддерживается?
  static bool get isAndroid => !kIsWeb && Platform.isAndroid;
}
