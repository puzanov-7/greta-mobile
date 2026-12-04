import 'package:flutter/material.dart';

import '../core/api.dart';
import '../core/theme.dart';
import '../widgets/common.dart';
import '../widgets/footer.dart';

/// Токены: баланс + ЛИЧНЫЙ расход этого устройства (как в DeepSeek).
///
/// Показываем только то, что потратило ЭТО устройство
/// (этот guest), а не глобальную статистику сервера.
class WalletScreen extends StatefulWidget {
  const WalletScreen({super.key});

  @override
  State<WalletScreen> createState() => _WalletScreenState();
}

class _WalletScreenState extends State<WalletScreen> {
  bool _loading = true;
  String? _err;
  Map<String, dynamic> _wallet = {};
  Map<String, dynamic> _device = {};
  List<dynamic> _history = [];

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
      final d = await Api.instance.usage();
      if (mounted) {
        setState(() {
          _wallet = Map<String, dynamic>.from(d['wallet'] as Map);
          _device = Map<String, dynamic>.from(d['device'] as Map? ?? {});
          _history = d['history'] as List<dynamic>? ?? [];
        });
      }
    } catch (e) {
      if (mounted) setState(() => _err = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  /// Русские названия типов запросов (без латиницы).
  static const _ru = {
    'chart': 'График цены',
    'sentiment': 'Сентимент',
    'digest': 'Дайджест',
    'arena': 'Арена моделей',
    'forecasts_all': 'Все прогнозы',
    'forecast_one': 'Один прогноз',
    'news': 'Новости',
    'market': 'Обзор рынка',
    'guest_register': 'Бонус за регистрацию',
  };

  String _name(String k) => _ru[k] ?? k;

  String _kindLabel(String k) => switch (k) {
        'bonus' => 'Бонус',
        'spend' => 'Расход',
        'buy' => 'Покупка',
        'refund' => 'Возврат',
        _ => k,
      };

  IconData _kindIcon(String k) => switch (k) {
        'bonus' => Icons.card_giftcard,
        'buy' => Icons.add_card,
        'refund' => Icons.undo,
        _ => Icons.bolt,
      };

  @override
  Widget build(BuildContext context) {
    final balance = (_wallet['balance'] as num?)?.toInt() ?? 0;
    final spent = (_wallet['total_spent'] as num?)?.toInt() ?? 0;
    final dayTokens = (_device['tokens_24h'] as num?)?.toInt() ?? 0;
    final dayCalls = (_device['calls_24h'] as num?)?.toInt() ?? 0;
    final byEndpoint = _device['by_endpoint'] as List<dynamic>? ?? [];

    return StateBox(
      loading: _loading,
      error: _err,
      child: RefreshIndicator(
        onRefresh: _load,
        color: GretaColors.accent,
        child: ListView(
          padding: const EdgeInsets.all(14),
          children: [
            // ── Баланс ────────────────────────────────────────────
            Container(
              padding: const EdgeInsets.all(18),
              decoration: BoxDecoration(
                gradient: const LinearGradient(
                  colors: [Color(0xFF1A2742), Color(0xFF0F172A)],
                  begin: Alignment.topLeft,
                  end: Alignment.bottomRight,
                ),
                borderRadius: BorderRadius.circular(16),
                border: Border.all(
                    color: GretaColors.gold.withValues(alpha: 0.35)),
              ),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text('БАЛАНС ТОКЕНОВ',
                      style: TextStyle(
                          color: GretaColors.textDim,
                          fontSize: 10.5,
                          letterSpacing: 1.2,
                          fontWeight: FontWeight.w700)),
                  const SizedBox(height: 8),
                  Row(
                    crossAxisAlignment: CrossAxisAlignment.end,
                    children: [
                      const Icon(Icons.bolt, color: GretaColors.gold, size: 26),
                      const SizedBox(width: 6),
                      Text(fmtNum(balance),
                          style: const TextStyle(
                              color: GretaColors.gold,
                              fontSize: 32,
                              fontWeight: FontWeight.w800,
                              height: 1)),
                    ],
                  ),
                  const SizedBox(height: 12),
                  Text('Потрачено всего: ${fmtNum(spent)}',
                      style: const TextStyle(
                          color: GretaColors.textDim, fontSize: 11)),
                ],
              ),
            ),
            const SizedBox(height: 14),

            // ── Расход этого устройства ───────────────────────────
            GCard(
              padding: const EdgeInsets.all(14),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Text('ЭТО УСТРОЙСТВО · 24 Ч',
                      style: TextStyle(
                          color: GretaColors.textDim,
                          fontSize: 10.5,
                          letterSpacing: 1,
                          fontWeight: FontWeight.w700)),
                  const SizedBox(height: 10),
                  Row(
                    children: [
                      Expanded(
                        child: _BigStat(
                          label: 'Потрачено',
                          value: fmtNum(dayTokens),
                          unit: 'токенов',
                          color: GretaColors.gold,
                        ),
                      ),
                      const SizedBox(width: 10),
                      Expanded(
                        child: _BigStat(
                          label: 'Запросов',
                          value: fmtNum(dayCalls),
                          unit: 'шт',
                          color: GretaColors.accent,
                        ),
                      ),
                    ],
                  ),
                  if (byEndpoint.isEmpty) ...[
                    const SizedBox(height: 12),
                    const Text(
                      'Пока нет расходов — откройте график или арену.',
                      style: TextStyle(
                          color: GretaColors.textDim, fontSize: 11),
                    ),
                  ] else ...[
                    const SizedBox(height: 14),
                    const Text('ПО ТИПАМ ЗАПРОСОВ',
                        style: TextStyle(
                            color: GretaColors.textDim,
                            fontSize: 10,
                            letterSpacing: 1,
                            fontWeight: FontWeight.w600)),
                    const SizedBox(height: 8),
                    for (final e in byEndpoint)
                      _UsageRow(
                        name: _name((e['endpoint'] ?? '').toString()),
                        tokens: (e['tokens'] as num?)?.toInt() ?? 0,
                        calls: (e['calls'] as num?)?.toInt() ?? 0,
                      ),
                  ],
                ],
              ),
            ),
            const SizedBox(height: 14),

            // ── Пояснение ─────────────────────────────────────────
            GCard(
              padding: const EdgeInsets.all(12),
              child: Row(
                children: [
                  const Icon(Icons.info_outline,
                      color: GretaColors.accent, size: 18),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Text(
                      'Токены списываются только когда устройство онлайн '
                      'и получает данные. В офлайне расход нулевой.',
                      style: const TextStyle(
                          color: GretaColors.textDim,
                          fontSize: 11,
                          height: 1.35),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 18),

            const SizedBox(height: 24),
            const GretaFooter(compact: true),
          ],
        ),
      ),
    );
  }
}

class _BigStat extends StatelessWidget {
  final String label;
  final String value;
  final String unit;
  final Color color;
  const _BigStat({
    required this.label,
    required this.value,
    required this.unit,
    required this.color,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: color.withValues(alpha: 0.08),
        borderRadius: BorderRadius.circular(10),
        border: Border.all(color: color.withValues(alpha: 0.25)),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(label,
              style: const TextStyle(
                  color: GretaColors.textDim, fontSize: 9.5)),
          const SizedBox(height: 4),
          Row(
            crossAxisAlignment: CrossAxisAlignment.end,
            children: [
              Text(value,
                  style: TextStyle(
                      color: color,
                      fontSize: 18,
                      fontWeight: FontWeight.w800,
                      height: 1)),
              const SizedBox(width: 3),
              Text(unit,
                  style: const TextStyle(
                      color: GretaColors.textDim, fontSize: 9.5)),
            ],
          ),
        ],
      ),
    );
  }
}

class _UsageRow extends StatelessWidget {
  final String name;
  final int tokens;
  final int calls;
  const _UsageRow(
      {required this.name, required this.tokens, required this.calls});

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: Row(
        children: [
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(name,
                    style: const TextStyle(
                        fontSize: 12, fontWeight: FontWeight.w600)),
                Text('$calls вызовов',
                    style: const TextStyle(
                        color: GretaColors.textDim, fontSize: 9.5)),
              ],
            ),
          ),
          Text(fmtNum(tokens),
              style: const TextStyle(
                  color: GretaColors.gold,
                  fontSize: 12,
                  fontWeight: FontWeight.w700)),
        ],
      ),
    );
  }
}

class _HistoryRow extends StatelessWidget {
  final Map<String, dynamic> h;
  final String Function(String) kindLabel;
  final IconData Function(String) kindIcon;
  final String Function(String) endpointName;
  const _HistoryRow({
    required this.h,
    required this.kindLabel,
    required this.kindIcon,
    required this.endpointName,
  });

  @override
  Widget build(BuildContext context) {
    final kind = (h['kind'] ?? '').toString();
    final tokens = (h['tokens'] as num?)?.toInt() ?? 0;
    final positive = tokens >= 0;
    final desc = (h['description'] as String?)?.isNotEmpty == true
        ? h['description'] as String
        : endpointName((h['endpoint'] ?? '').toString());
    return Padding(
      padding: const EdgeInsets.only(bottom: 6),
      child: GCard(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
        child: Row(
          children: [
            Icon(kindIcon(kind),
                size: 18,
                color: positive ? GretaColors.ok : GretaColors.textDim),
            const SizedBox(width: 10),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(desc,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: const TextStyle(fontSize: 12)),
                  Text(fmtDate((h['created_at'] as num?)?.toInt()),
                      style: const TextStyle(
                          color: GretaColors.textDim, fontSize: 9.5)),
                ],
              ),
            ),
            Text(
              '${positive ? '+' : ''}${fmtNum(tokens)}',
              style: TextStyle(
                  color: positive ? GretaColors.ok : GretaColors.err,
                  fontSize: 12.5,
                  fontWeight: FontWeight.w700),
            ),
          ],
        ),
      ),
    );
  }
}
