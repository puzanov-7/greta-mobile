import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../core/theme.dart';

/// Нативный WebView с сайта GRETA.
///
/// Показывает готовую страницу `/embed/*` — тот же Plotly, что на сайте:
/// зум двумя пальцами, панорама, тултипы, легенда. Приложение ничего
/// не перерисовывает, поэтому цифры и вид совпадают с десктопом.
///
/// Реализовано через PlatformView (`app.lavina/webview`) — без сторонних
/// плагинов, которые не скачиваются в текущей сети.
///
/// Сохранение вида:
///   • после жестов зума/панорамы WebView сообщает состояние через
///     MethodChannel `app.lavina/webview`;
///   • состояние кладётся в SharedPreferences (быстро) и в локальную
///     Лавину (долговременно, для восстановления после переустановки
///     настроек аккаунта);
///   • при повторном открытии актива состояние передаётся в WebView
///     и применяется к графику.
class SiteView extends StatefulWidget {
  final String url;
  final bool charge;

  /// Символ актива — часть ключа сохранения вида.
  final String symbol;

  /// Тип вкладки: `chart` / `sentiment` / `digest`.
  final String kind;

  /// Счётчик перезагрузки: меняется → WebView перезагружает страницу
  /// без пересоздания (чтобы не терять зум).
  final int reload;

  const SiteView({
    super.key,
    required this.url,
    this.charge = true,
    this.symbol = '',
    this.kind = '',
    this.reload = 0,
  });

  @override
  State<SiteView> createState() => _SiteViewState();
}

class _SiteViewState extends State<SiteView> {
  static const _ch = MethodChannel('app.lavina/webview');

  String? _token;
  String? _savedView;
  bool _ready = false;

  String get _viewKey =>
      'view_${widget.kind}_${widget.symbol}'.replaceAll(RegExp(r'[^a-zA-Z0-9_]'), '_');

  @override
  void initState() {
    super.initState();
    _ch.setMethodCallHandler(_onNative);
    _boot();
  }

  @override
  void didUpdateWidget(covariant SiteView old) {
    super.didUpdateWidget(old);
    // Автообновление: просим WebView перечитать страницу.
    if (old.reload != widget.reload && _ready) {
      _ch.invokeMethod('reload').catchError((_) => null);
    }
  }

  @override
  void dispose() {
    _ch.setMethodCallHandler(null);
    super.dispose();
  }

  Future<void> _boot() async {
    try {
      final prefs = await SharedPreferences.getInstance();
      final t = prefs.getString('greta_token');
      final v = prefs.getString(_viewKey);
      if (!mounted) return;
      setState(() {
        _token = t;
        _savedView = v;
        _ready = true;
      });
    } catch (_) {
      if (mounted) setState(() => _ready = true);
    }
  }

  /// Нативные события: сохранение вида графика.
  Future<dynamic> _onNative(MethodCall call) async {
    if (call.method == 'viewState') {
      final args = call.arguments;
      if (args is String && args.isNotEmpty && args != 'null') {
        try {
          final prefs = await SharedPreferences.getInstance();
          await prefs.setString(_viewKey, args);
        } catch (_) {}
      }
    }
    return null;
  }

  @override
  Widget build(BuildContext context) {
    if (!_ready) {
      return const ColoredBox(
        color: GretaColors.bg,
        child: Center(
          child: SizedBox(
            width: 26,
            height: 26,
            child: CircularProgressIndicator(
                strokeWidth: 2.5, color: GretaColors.accent),
          ),
        ),
      );
    }
    return AndroidView(
      viewType: 'app.lavina/webview',
      creationParams: {
        'url': widget.url,
        'token': _token ?? '',
        'viewState': _savedView ?? '',
      },
      creationParamsCodec: const StandardMessageCodec(),
    );
  }
}
