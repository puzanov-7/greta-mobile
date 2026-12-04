import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import 'core/api.dart';
import 'core/app_update.dart';
import 'core/network_monitor.dart';
import 'core/theme.dart';
import 'screens/home_screen.dart';
import 'screens/update_screen.dart';
import 'widgets/common.dart';

void main() async {
  WidgetsFlutterBinding.ensureInitialized();
  await Api.instance.load();
  runApp(const GretaApp());
}

class GretaApp extends StatefulWidget {
  const GretaApp({super.key});

  @override
  State<GretaApp> createState() => _GretaAppState();
}

class _GretaAppState extends State<GretaApp> with WidgetsBindingObserver {
  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    super.dispose();
  }

  /// Вернулись из фона — сразу пингуем (NAT мог убить соединение).
  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      NetworkMonitor.instance.resumeNow();
    } else if (state == AppLifecycleState.paused) {
      NetworkMonitor.instance.stop();
    } else if (state == AppLifecycleState.inactive) {
      // ничего
    }
  }

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'ГРЭТА',
      debugShowCheckedModeBanner: false,
      theme: buildGretaTheme(),
      home: const _Bootstrap(),
    );
  }
}

/// Запуск: проверка версии → гостевой вход → дашборд.
///
/// Версия без авторизации: пользователь сразу попадает в дашборд.
/// Когда включим полноценный вход — здесь появится экран логина,
/// а старое приложение само обновится через этот же механизм.
class _Bootstrap extends StatefulWidget {
  const _Bootstrap();

  @override
  State<_Bootstrap> createState() => _BootstrapState();
}

class _BootstrapState extends State<_Bootstrap> {
  String _status = 'Подключение к серверу…';
  String? _error;
  AppUpdate? _update;
  bool _ready = false;

  @override
  void initState() {
    super.initState();
    _boot();
    // heartbeat каждые 25 с, чтобы NAT не убил соединение
    NetworkMonitor.instance.pingAction = () => Api.instance.version();
    NetworkMonitor.instance.start();
  }

  @override
  void dispose() {
    NetworkMonitor.instance.stop();
    super.dispose();
  }

  /// Прогресс-сообщения при старте (демка автообновления).
  String _detail = '';

  Future<void> _boot() async {
    setState(() {
      _status = 'Проверяю обновления…';
      _detail = 'Соединяюсь с сервером';
      _error = null;
    });

    // 1) Проверяем версию (автообновление)
    try {
      setState(() => _detail = 'Сервер: gsign.duckdns.org');
      final v = await Api.instance.version();
      setState(() => _detail = 'Получена версия ${v['latest_version'] ?? '?'}');
      final upd = AppUpdate.fromJson(v);
      if (upd.maintenance) {
        setState(() => _error = 'Сервер на обслуживании. Попробуйте позже.');
        return;
      }
      if (upd.hasUpdate) {
        setState(() {
          _detail = 'Доступна версия ${upd.latestVersion}';
          _update = upd;
        });
        return;
      }
      setState(() => _detail = 'У вас последняя версия');
    } catch (_) {
      // Сервер недоступен — не блокируем запуск
      setState(() => _detail = 'Сервер недоступен, продолжаю');
    }

    // 2) Гостевой вход (привязка к устройству)
    try {
      setState(() {
        _status = 'Подготавливаю профиль…';
        _detail = 'Определяю устройство';
      });
      if (!Api.instance.isLoggedIn) {
        setState(() => _detail = 'Привязываю к устройству');
        final r = await Api.instance.guest('android');
        final gn = r['guest_name'];
        if (gn is String && gn.isNotEmpty) {
          setState(() => _detail = 'Добро пожаловать, $gn');
        }
      }
      await Future.delayed(const Duration(milliseconds: 350));
      if (mounted) setState(() => _ready = true);
    } catch (e) {
      if (mounted) {
        setState(() => _error = 'Не удалось подключиться.\n$e');
      }
    }
  }

  void _skipUpdate() {
    setState(() {
      _update = null;
      _error = null;
    });
    _boot();
  }

  @override
  Widget build(BuildContext context) {
    if (_update != null) {
      return UpdateScreen(
        update: _update!,
        force: _update!.forceUpdate,
        onSkip: _update!.forceUpdate ? null : _skipUpdate,
      );
    }
    if (_ready) {
      return const HomeScreen();
    }
    return Scaffold(
      body: SafeArea(
        child: Center(
          child: SingleChildScrollView(
            padding: const EdgeInsets.all(32),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                const Text('ГРЭТА',
                    style: TextStyle(
                        color: GretaColors.gold,
                        fontSize: 34,
                        fontWeight: FontWeight.w800,
                        letterSpacing: 3)),
                const SizedBox(height: 24),
                if (_error == null) ...[
                  const SizedBox(
                    width: 42,
                    height: 42,
                    child: CircularProgressIndicator(
                      color: GretaColors.accent,
                      strokeWidth: 3,
                    ),
                  ),
                  const SizedBox(height: 18),
                  Text(_status,
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                          color: GretaColors.text,
                          fontSize: 14,
                          fontWeight: FontWeight.w600)),
                  if (_detail.isNotEmpty) ...[
                    const SizedBox(height: 6),
                    Text(_detail,
                        textAlign: TextAlign.center,
                        style: const TextStyle(
                            color: GretaColors.textDim, fontSize: 11.5)),
                  ],
                  const SizedBox(height: 24),
                  // Индикатор прогресса (демка)
                  SizedBox(
                    width: 180,
                    child: LinearProgressIndicator(
                      minHeight: 3,
                      backgroundColor: GretaColors.border,
                      color: GretaColors.accent,
                    ),
                  ),
                ] else ...[
                  const Icon(Icons.cloud_off,
                      color: GretaColors.err, size: 46),
                  const SizedBox(height: 16),
                  Text(_error!,
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                          color: GretaColors.err, fontSize: 13, height: 1.4)),
                  const SizedBox(height: 22),
                  ElevatedButton(
                    onPressed: _boot,
                    child: const Text('Повторить'),
                  ),
                ],
                const SizedBox(height: 18),
                Text('v${AppUpdate.currentVersion}',
                    style: const TextStyle(
                        color: GretaColors.textDim, fontSize: 11)),
              ],
            ),
          ),
        ),
      ),
    );
  }
}
