import 'package:flutter/material.dart';
import '../core/api.dart';
import '../core/theme.dart';
import '../widgets/common.dart';

/// Детальный прогноз по активу: модели арены + последние предсказания.
class ForecastScreen extends StatefulWidget {
  final String symbol;
  const ForecastScreen({super.key, required this.symbol});

  @override
  State<ForecastScreen> createState() => _ForecastScreenState();
}

class _ForecastScreenState extends State<ForecastScreen> {
  bool _loading = true;
  String? _err;
  Map<String, dynamic>? _data;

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
      final d = await Api.instance.forecast(widget.symbol);
      if (mounted) setState(() => _data = d);
    } catch (e) {
      if (mounted) setState(() => _err = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final models = (_data?['models'] as List<dynamic>?) ?? [];
    final preds = (_data?['predictions'] as List<dynamic>?) ?? [];

    return Scaffold(
      appBar: AppBar(
        title: Text(widget.symbol),
        actions: [
          IconButton(
              onPressed: _load, icon: const Icon(Icons.refresh)),
        ],
      ),
      body: StateBox(
        loading: _loading,
        error: _err,
        child: RefreshIndicator(
          onRefresh: _load,
          color: GretaColors.accent,
          child: ListView(
            padding: const EdgeInsets.all(14),
            children: [
              const _SectionTitle('РЕЙТИНГ МОДЕЛЕЙ'),
              const SizedBox(height: 10),
              for (final m in models) _ModelRow(m: Map<String, dynamic>.from(m as Map)),
              if (models.isEmpty)
                const StateBox(empty: 'Нет данных арены', child: SizedBox()),
              const SizedBox(height: 24),
              const _SectionTitle('ПОСЛЕДНИЕ ПРОГНОЗЫ'),
              const SizedBox(height: 10),
              for (final p in preds)
                _PredictionRow(p: Map<String, dynamic>.from(p as Map)),
              if (preds.isEmpty)
                const StateBox(empty: 'Прогнозов пока нет', child: SizedBox()),
            ],
          ),
        ),
      ),
    );
  }
}

class _SectionTitle extends StatelessWidget {
  final String text;
  const _SectionTitle(this.text);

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

class _ModelRow extends StatelessWidget {
  final Map<String, dynamic> m;
  const _ModelRow({required this.m});

  @override
  Widget build(BuildContext context) {
    final acc = ((m['accuracy'] as num?) ?? 0) * 100;
    final king = m['is_king'] == true;
    return Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: GCard(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
        child: Row(
          children: [
            if (king)
              const Padding(
                padding: EdgeInsets.only(right: 6),
                child: Icon(Icons.emoji_events,
                    color: GretaColors.gold, size: 16),
              ),
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text(m['display'] ?? m['model'] ?? '',
                      style: const TextStyle(
                          fontSize: 13.5, fontWeight: FontWeight.w600)),
                  const SizedBox(height: 2),
                  Text('опыт: ${fmtNum((m['samples'] as num?) ?? 0)}',
                      style: const TextStyle(
                          color: GretaColors.textDim, fontSize: 10.5)),
                ],
              ),
            ),
            Text(
              acc == 0 ? '—' : '${acc.toStringAsFixed(1)}%',
              style: TextStyle(
                  color: accuracyColor(acc),
                  fontSize: 15,
                  fontWeight: FontWeight.w700),
            ),
          ],
        ),
      ),
    );
  }
}

class _PredictionRow extends StatelessWidget {
  final Map<String, dynamic> p;
  const _PredictionRow({required this.p});

  @override
  Widget build(BuildContext context) {
    final ret = (p['predicted_return'] as num?)?.toDouble() ?? 0;
    final pct = ret * 100;
    final up = pct >= 0;
    return Padding(
      padding: const EdgeInsets.only(bottom: 8),
      child: GCard(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
        child: Row(
          children: [
            Expanded(
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Text('${p['model'] ?? ''} · ${p['timeframe'] ?? ''}',
                      style: const TextStyle(
                          fontSize: 12.5, fontWeight: FontWeight.w600)),
                  const SizedBox(height: 2),
                  Text(
                    'цена ${fmtPrice((p['anchor_price'] as num?) ?? 0)} · '
                    '${fmtDate((p['created_at'] as num?)?.toInt())}',
                    style: const TextStyle(
                        color: GretaColors.textDim, fontSize: 10.5),
                  ),
                ],
              ),
            ),
            Container(
              padding:
                  const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
              decoration: BoxDecoration(
                color: (up ? GretaColors.ok : GretaColors.err)
                    .withValues(alpha: 0.14),
                borderRadius: BorderRadius.circular(8),
              ),
              child: Text(
                '${up ? '+' : ''}${pct.toStringAsFixed(2)}%',
                style: TextStyle(
                    color: up ? GretaColors.ok : GretaColors.err,
                    fontSize: 12.5,
                    fontWeight: FontWeight.w700),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
