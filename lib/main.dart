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

  Future<void> _boot() async {
    setState(() {
      _status = 'Проверка версии…';
      _error = null;
    });

    // 1) Проверяем версию
    try {
      final v = await Api.instance.version();
      final upd = AppUpdate.fromJson(v);
      if (upd.maintenance) {
        setState(() => _error = 'Сервер на обслуживании. Попробуйте позже.');
        return;
      }
      if (upd.hasUpdate) {
        setState(() => _update = upd);
        return;
      }
    } catch (_) {
      // Сервер недоступен или старый — не блокируем запуск
    }

    // 2) Гостевой вход
    try {
      setState(() => _status = 'Вход…');
      if (!Api.instance.isLoggedIn) {
        await Api.instance.guest('android');
      }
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
                  const CircularProgressIndicator(color: GretaColors.accent),
                  const SizedBox(height: 18),
                  Text(_status,
                      textAlign: TextAlign.center,
                      style: const TextStyle(
                          color: GretaColors.textDim, fontSize: 13)),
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
