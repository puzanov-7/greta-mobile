// Настройки push-уведомлений о пробое.
//
// Пользователь выбирает:
//   • включены ли уведомления;
//   • за сколько часов до пробоя предупреждать (1–24);
//   • какие активы отслеживать (по умолчанию — все).
//
// Настройки хранятся нативно (SharedPreferences через MethodChannel)
// и используются фоновым воркером BreakoutWorker.

import 'package:flutter/material.dart';

import '../core/local_db.dart';
import '../core/theme.dart';

class NotifySettingsCard extends StatefulWidget {
  const NotifySettingsCard({super.key});

  @override
  State<NotifySettingsCard> createState() => _NotifySettingsCardState();
}

class _NotifySettingsCardState extends State<NotifySettingsCard> {
  bool _on = true;
  int _hours = 2;
  bool _allSymbols = true;
  bool _btc = true;
  bool _xau = true;
  bool _checking = false;
  int? _found;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    final on = await LocalDb.notifyEnabled();
    final h = await LocalDb.notifyWindowHours();
    final syms = await LocalDb.notifySymbols();
    if (!mounted) return;
    setState(() {
      _on = on;
      _hours = h;
      _allSymbols = syms.isEmpty;
      _btc = syms.isEmpty || syms.contains('BTCUSDT');
      _xau = syms.isEmpty || syms.contains('XAUUSDT');
    });
  }

  Future<void> _saveSymbols() async {
    final list = <String>[];
    if (_btc) list.add('BTCUSDT');
    if (_xau) list.add('XAUUSDT');
    await LocalDb.setNotifySymbols(_allSymbols ? '' : list.join(','));
  }

  Future<void> _checkNow() async {
    setState(() {
      _checking = true;
      _found = null;
    });
    final n = await LocalDb.checkBreakoutsNow();
    if (!mounted) return;
    setState(() {
      _checking = false;
      _found = n;
    });
  }

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.fromLTRB(14, 12, 14, 12),
      decoration: BoxDecoration(
        color: GretaColors.surface,
        borderRadius: BorderRadius.circular(14),
        border: Border.all(color: GretaColors.border),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              const Icon(Icons.notifications_active_outlined,
                  size: 18, color: GretaColors.accent),
              const SizedBox(width: 8),
              const Text('Уведомления о пробое',
                  style:
                      TextStyle(fontSize: 14, fontWeight: FontWeight.w700)),
              const Spacer(),
              Switch(
                value: _on,
                activeColor: GretaColors.accent,
                onChanged: (v) async {
                  setState(() => _on = v);
                  await LocalDb.setNotifyEnabled(v);
                },
              ),
            ],
          ),
          if (_on) ...[
            const SizedBox(height: 4),
            Text(
              'Приходит push на главный экран, когда до выхода из флэта '
              'остаётся меньше выбранного времени.',
              style: TextStyle(
                  fontSize: 11.5, color: GretaColors.textDim, height: 1.35),
            ),
            const SizedBox(height: 12),
            Row(
              children: [
                const Text('За сколько часов',
                    style: TextStyle(fontSize: 12.5)),
                const Spacer(),
                Text('$_hours ч',
                    style: const TextStyle(
                        fontSize: 12.5,
                        fontWeight: FontWeight.w700,
                        color: GretaColors.accent)),
              ],
            ),
            Slider(
              value: _hours.toDouble(),
              min: 1,
              max: 24,
              divisions: 23,
              activeColor: GretaColors.accent,
              label: '$_hours ч',
              onChanged: (v) => setState(() => _hours = v.round()),
              onChangeEnd: (v) async {
                await LocalDb.setNotifyWindowHours(v.round());
              },
            ),
            const SizedBox(height: 2),
            const Text('Активы',
                style: TextStyle(fontSize: 12.5, fontWeight: FontWeight.w600)),
            const SizedBox(height: 6),
            Wrap(
              spacing: 8,
              runSpacing: 6,
              children: [
                _chip('Все', _allSymbols, () async {
                  setState(() {
                    _allSymbols = true;
                    _btc = true;
                    _xau = true;
                  });
                  await _saveSymbols();
                }),
                _chip('BTCUSDT', !_allSymbols && _btc, () async {
                  setState(() {
                    _allSymbols = false;
                    _btc = !_btc;
                  });
                  await _saveSymbols();
                }),
                _chip('XAUUSDT', !_allSymbols && _xau, () async {
                  setState(() {
                    _allSymbols = false;
                    _xau = !_xau;
                  });
                  await _saveSymbols();
                }),
              ],
            ),
            const SizedBox(height: 12),
            SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: _checking ? null : _checkNow,
                icon: _checking
                    ? const SizedBox(
                        width: 14,
                        height: 14,
                        child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.refresh, size: 16),
                label: Text(
                  _found == null
                      ? 'Проверить сейчас'
                      : 'Проверено · найдено $_found',
                  style: const TextStyle(fontSize: 12.5),
                ),
                style: OutlinedButton.styleFrom(
                  foregroundColor: GretaColors.accent,
                  side: BorderSide(
                      color: GretaColors.accent.withValues(alpha: 0.5)),
                  padding: const EdgeInsets.symmetric(vertical: 10),
                ),
              ),
            ),
          ],
        ],
      ),
    );
  }

  Widget _chip(String label, bool on, VoidCallback tap) {
    return GestureDetector(
      onTap: tap,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 6),
        decoration: BoxDecoration(
          color: on
              ? GretaColors.accent.withValues(alpha: 0.16)
              : Colors.transparent,
          borderRadius: BorderRadius.circular(8),
          border: Border.all(
              color: on ? GretaColors.accent : GretaColors.border),
        ),
        child: Text(label,
            style: TextStyle(
                fontSize: 11.5,
                fontWeight: on ? FontWeight.w700 : FontWeight.w500,
                color: on ? GretaColors.accent : GretaColors.textDim)),
      ),
    );
  }
}
