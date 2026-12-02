import 'package:flutter/material.dart';
import '../core/api.dart';
import '../core/theme.dart';
import '../widgets/common.dart';

/// Кошелёк токенов: баланс, тарифы, история операций.
class WalletScreen extends StatefulWidget {
  const WalletScreen({super.key});

  @override
  State<WalletScreen> createState() => _WalletScreenState();
}

class _WalletScreenState extends State<WalletScreen> {
  bool _loading = true;
  String? _err;
  Map<String, dynamic> _wallet = {};
  Map<String, dynamic> _pricing = {};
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
      final w = await Api.instance.wallet();
      final p = await Api.instance.pricing();
      final h = await Api.instance.history();
      if (mounted) {
        setState(() {
          _wallet = Map<String, dynamic>.from(w['wallet'] as Map);
          _pricing = p;
          _history = h;
        });
      }
    } catch (e) {
      if (mounted) setState(() => _err = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  String _kindLabel(String kind) {
    switch (kind) {
      case 'bonus':
        return 'Бонус';
      case 'spend':
        return 'Расход';
      case 'buy':
        return 'Покупка';
      case 'refund':
        return 'Возврат';
      default:
        return kind;
    }
  }

  IconData _kindIcon(String kind) {
    switch (kind) {
      case 'bonus':
        return Icons.card_giftcard;
      case 'buy':
        return Icons.add_card;
      case 'refund':
        return Icons.undo;
      default:
        return Icons.bolt;
    }
  }

  @override
  Widget build(BuildContext context) {
    final balance = (_wallet['balance'] as num?)?.toInt() ?? 0;
    final spent = (_wallet['total_spent'] as num?)?.toInt() ?? 0;
    final bought = (_wallet['total_bought'] as num?)?.toInt() ?? 0;
    final costs = (_pricing['costs'] as Map<String, dynamic>?) ?? {};

    return StateBox(
      loading: _loading,
      error: _err,
      child: RefreshIndicator(
        onRefresh: _load,
        color: GretaColors.accent,
        child: ListView(
          padding: const EdgeInsets.all(14),
          children: [
            // ── Баланс ──────────────────────────────────────────
            Container(
              padding: const EdgeInsets.all(20),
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
                      const Icon(Icons.bolt,
                          color: GretaColors.gold, size: 28),
                      const SizedBox(width: 6),
                      Text(fmtNum(balance),
                          style: const TextStyle(
                              color: GretaColors.gold,
                              fontSize: 34,
                              fontWeight: FontWeight.w800,
                              height: 1)),
                    ],
                  ),
                  const SizedBox(height: 14),
                  Row(
                    children: [
                      _Stat('Потрачено', fmtNum(spent)),
                      const SizedBox(width: 24),
                      _Stat('Получено', fmtNum(bought)),
                    ],
                  ),
                ],
              ),
            ),
            const SizedBox(height: 20),

            // ── Статус биллинга ─────────────────────────────────
            GCard(
              padding: const EdgeInsets.all(14),
              child: Row(
                children: [
                  const Icon(Icons.info_outline,
                      color: GretaColors.accent, size: 20),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Text(
                      (_pricing['note'] as String?) ??
                          'Сервис пока бесплатный.',
                      style: const TextStyle(
                          color: GretaColors.textDim,
                          fontSize: 11.5,
                          height: 1.35),
                    ),
                  ),
                ],
              ),
            ),
            const SizedBox(height: 20),

            // ── Тариф запросов ──────────────────────────────────
            const _SectionLabel('СТОИМОСТЬ ЗАПРОСОВ'),
            const SizedBox(height: 8),
            GCard(
              padding: const EdgeInsets.symmetric(vertical: 4),
              child: Column(
                children: [
                  _CostRow('Прогноз по активу', costs['forecast_one'], '10'),
                  _CostRow('Все прогнозы', costs['forecasts_all'], '50'),
                  _CostRow('Арена моделей', costs['arena'], '30'),
                  _CostRow('Новости', costs['news'], '5'),
                  _CostRow('График рынка', costs['market'], '20'),
                ],
              ),
            ),
            const SizedBox(height: 20),

            // ── История ─────────────────────────────────────────
            const _SectionLabel('ИСТОРИЯ'),
            const SizedBox(height: 8),
            if (_history.isEmpty)
              const StateBox(empty: 'Операций пока нет', child: SizedBox())
            else
              for (final h in _history)
                _HistoryRow(
                  h: Map<String, dynamic>.from(h as Map),
                  kindLabel: _kindLabel,
                  kindIcon: _kindIcon,
                ),
          ],
        ),
      ),
    );
  }
}

class _Stat extends StatelessWidget {
  final String label;
  final String value;
  const _Stat(this.label, this.value);

  @override
  Widget build(BuildContext context) {
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text(label,
            style: const TextStyle(
                color: GretaColors.textDim, fontSize: 10)),
        const SizedBox(height: 2),
        Text(value,
            style: const TextStyle(
                fontSize: 14, fontWeight: FontWeight.w600)),
      ],
    );
  }
}

class _SectionLabel extends StatelessWidget {
  final String text;
  const _SectionLabel(this.text);

  @override
  Widget build(BuildContext context) {
    return Text(text,
        style: const TextStyle(
            color: GretaColors.textDim,
            fontSize: 11,
            letterSpacing: 1,
            fontWeight: FontWeight.w700));
  }
}

class _CostRow extends StatelessWidget {
  final String name;
  final dynamic raw;
  final String fallback;
  const _CostRow(this.name, this.raw, this.fallback);

  @override
  Widget build(BuildContext context) {
    final v = raw == null ? fallback : '$raw';
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
      child: Row(
        children: [
          Expanded(
              child: Text(name,
                  style: const TextStyle(fontSize: 12.5))),
          Text('$v ток.',
              style: const TextStyle(
                  color: GretaColors.gold,
                  fontSize: 12,
                  fontWeight: FontWeight.w600)),
        ],
      ),
    );
  }
}

class _HistoryRow extends StatelessWidget {
  final Map<String, dynamic> h;
  final String Function(String) kindLabel;
  final IconData Function(String) kindIcon;
  const _HistoryRow({
    required this.h,
    required this.kindLabel,
    required this.kindIcon,
  });

  @override
  Widget build(BuildContext context) {
    final kind = (h['kind'] ?? '').toString();
    final tokens = (h['tokens'] as num?)?.toInt() ?? 0;
    final positive = tokens >= 0;
    return Padding(
      padding: const EdgeInsets.only(bottom: 7),
      child: GCard(
        padding:
            const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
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
                  Text(h['description'] ?? kindLabel(kind),
                      style: const TextStyle(fontSize: 12)),
                  Text(fmtDate((h['created_at'] as num?)?.toInt()),
                      style: const TextStyle(
                          color: GretaColors.textDim, fontSize: 10)),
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
