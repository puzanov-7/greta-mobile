import 'package:flutter/material.dart';
import '../core/api.dart';
import '../core/endpoints.dart';
import '../core/app_update.dart';
import '../core/theme.dart';
import '../widgets/notify_settings.dart';
import '../widgets/common.dart';
import 'update_screen.dart';
import '../widgets/footer.dart';

class ProfileScreen extends StatefulWidget {
  final VoidCallback? onLoggedOut;
  const ProfileScreen({super.key, this.onLoggedOut});

  @override
  State<ProfileScreen> createState() => _ProfileScreenState();
}

class _ProfileScreenState extends State<ProfileScreen> {
  bool _loading = true;
  String? _err;
  Map<String, dynamic> _user = {};
  Map<String, dynamic> _wallet = {};
  String? _guestName;


  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _err = null;
    });
    try {
      final r = await Api.instance.me();
      final gn = await Api.instance.guestName();
      if (mounted) {
        setState(() {
          _user = Map<String, dynamic>.from(r['user'] as Map);
          _wallet = Map<String, dynamic>.from(r['wallet'] as Map);
          _guestName = gn;
        });
      }
    } catch (e) {
      if (mounted) setState(() => _err = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _checkUpdate() async {
    try {
      final v = await Api.instance.version();
      final upd = AppUpdate.fromJson(v);
      if (!mounted) return;
      if (!upd.hasUpdate) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('У вас последняя версия')),
        );
        return;
      }
      Navigator.push(
        context,
        MaterialPageRoute(
          builder: (_) => UpdateScreen(
            update: upd,
            force: upd.forceUpdate,
            onSkip: () => Navigator.pop(context),
          ),
        ),
      );
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text('Не удалось проверить: \${e.toString()}')),
      );
    }
  }

  @override
  Widget build(BuildContext context) {
    final name = _user['display_name'] ?? '—';
    final email = _user['email'] ?? '—';
    final plan = _user['plan'] ?? 'free';
    final created = (_user['created_at'] as num?)?.toInt();

    return StateBox(
      loading: _loading,
      error: _err,
      child: ListView(
        padding: const EdgeInsets.all(14),
        children: [
          const NotifySettingsCard(),
          const SizedBox(height: 12),
          Row(
            children: [
              CircleAvatar(
                radius: 28,
                backgroundColor: GretaColors.accent.withValues(alpha: 0.15),
                child: Text(
                  name.toString().isNotEmpty
                      ? name.toString()[0].toUpperCase()
                      : '?',
                  style: const TextStyle(
                      color: GretaColors.accent,
                      fontSize: 22,
                      fontWeight: FontWeight.w700),
                ),
              ),
              const SizedBox(width: 14),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                        _guestName ?? '$name',
                        style: const TextStyle(
                            fontSize: 18, fontWeight: FontWeight.w700)),
                    const SizedBox(height: 2),
                    Text('$email',
                        style: const TextStyle(
                            color: GretaColors.textDim, fontSize: 12)),
                  ],
                ),
              ),
            ],
          ),
          const SizedBox(height: 20),
          Row(
            children: [
              Expanded(
                  child: MetricTile(
                      label: 'План',
                      value: plan == 'free' ? 'Бесплатный' : '$plan')),
              const SizedBox(width: 10),
              Expanded(
                  child: MetricTile(
                      label: 'С нами с',
                      value: fmtDate(created))),
            ],
          ),
          const SizedBox(height: 10),
          Row(
            children: [
              Expanded(
                  child: MetricTile(
                      label: 'Баланс',
                      value: fmtNum((_wallet['balance'] as num?)?.toInt()),
                      color: GretaColors.gold)),
              const SizedBox(width: 10),
              Expanded(
                  child: MetricTile(
                      label: 'Потрачено',
                      value: fmtNum((_wallet['total_spent'] as num?)?.toInt()))),
            ],
          ),
          const SizedBox(height: 24),
          const Text('СЕРВЕР',
              style: TextStyle(
                  color: GretaColors.textDim,
                  fontSize: 11,
                  letterSpacing: 1,
                  fontWeight: FontWeight.w700)),
          const SizedBox(height: 8),
          // Основной адрес + резервные (по IP, если DNS не работает).
          Container(
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: GretaColors.surfaceAlt,
              borderRadius: BorderRadius.circular(10),
              border: Border.all(color: GretaColors.border),
            ),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                const Text('ОСНОВНОЙ СЕРВЕР',
                    style: TextStyle(color: GretaColors.textDim,
                        fontSize: 10, letterSpacing: 0.8)),
                const SizedBox(height: 4),
                Text(Endpoints.primary,
                    style: const TextStyle(fontSize: 12.5,
                        color: GretaColors.accent)),
                const SizedBox(height: 10),
                const Text('РЕЗЕРВНЫЕ (если DNS не работает)',
                    style: TextStyle(color: GretaColors.textDim,
                        fontSize: 10, letterSpacing: 0.8)),
                const SizedBox(height: 4),
                for (final fb in Endpoints.fallbacks)
                  Padding(
                    padding: const EdgeInsets.only(top: 2),
                    child: Text(fb,
                        style: const TextStyle(fontSize: 11.5,
                            color: GretaColors.textDim)),
                  ),
              ],
            ),
          ),
          const SizedBox(height: 10),
          TextButton.icon(
            onPressed: _load,
            icon: const Icon(Icons.refresh, size: 18),
            label: const Text('Проверить соединение'),
          ),
          const SizedBox(height: 24),
          TextButton.icon(
            onPressed: _checkUpdate,
            icon: const Icon(Icons.system_update, size: 18),
            label: const Text('Проверить обновления'),
          ),
                      const SizedBox(height: 16),
            // Подвал: кнопка сайта + © KVANTT LLC + e-mail
            const GretaFooter(),
            Center(
              child: Text('ГРЭТА · v${AppUpdate.currentVersion}',
                  style: const TextStyle(
                      color: GretaColors.textDim,
                      fontSize: 9.5)),
            ),
            const SizedBox(height: 20),
        ],
      ),
    );
  }
}
