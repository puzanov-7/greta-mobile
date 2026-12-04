import 'dart:async';

import 'package:flutter/material.dart';

import '../core/api.dart';
import '../core/theme.dart';
import '../widgets/common.dart';
import '../widgets/singularity_card.dart';

/// Арена: список активов → карточки 6 моделей (как «Карта здоровья» сайта).
class ArenaScreen extends StatefulWidget {
  const ArenaScreen({super.key});

  @override
  State<ArenaScreen> createState() => _ArenaScreenState();
}

class _ArenaScreenState extends State<ArenaScreen> {
  bool _loading = true;
  String? _err;
  List<dynamic> _assets = [];
  Timer? _poll;

  @override
  void initState() {
    super.initState();
    _load();
    _poll = Timer.periodic(const Duration(seconds: 30), (_) => _load(silent: true));
  }

  @override
  void dispose() {
    _poll?.cancel();
    super.dispose();
  }

  Future<void> _load({bool silent = false}) async {
    if (!silent) {
      setState(() {
        _loading = true;
        _err = null;
      });
    }
    try {
      final d = await Api.instance.overview();
      if (mounted) setState(() => _assets = d['assets'] as List<dynamic>? ?? []);
    } catch (e) {
      if (mounted && !silent) setState(() => _err = e.toString());
    } finally {
      if (mounted && !silent) setState(() => _loading = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    return StateBox(
      loading: _loading,
      error: _err,
      child: _assets.isEmpty
          ? const StateBox(empty: 'Нет данных арены', child: SizedBox())
          : RefreshIndicator(
              onRefresh: _load,
              color: GretaColors.accent,
              child: ListView(
                padding: const EdgeInsets.all(14),
                children: [
                  const Text('АКТИВЫ',
                      style: TextStyle(
                          color: GretaColors.textDim,
                          fontSize: 11,
                          letterSpacing: 1,
                          fontWeight: FontWeight.w600)),
                  const SizedBox(height: 10),
                  for (final a in _assets)
                    Padding(
                      padding: const EdgeInsets.only(bottom: 10),
                      child: GCard(
                        onTap: () => Navigator.push(
                          context,
                          MaterialPageRoute(
                            builder: (_) => SingularityScreen(
                                symbol: a['symbol'] as String),
                          ),
                        ),
                        child: Row(
                          children: [
                            Container(
                              width: 42,
                              height: 42,
                              decoration: BoxDecoration(
                                color: GretaColors.accent.withValues(alpha: 0.14),
                                borderRadius: BorderRadius.circular(11),
                              ),
                              child: Center(
                                child: Text(
                                  (a['symbol'] as String).replaceAll('USDT', ''),
                                  style: const TextStyle(
                                      color: GretaColors.accent,
                                      fontSize: 12,
                                      fontWeight: FontWeight.w800),
                                ),
                              ),
                            ),
                            const SizedBox(width: 12),
                            Expanded(
                              child: Column(
                                crossAxisAlignment: CrossAxisAlignment.start,
                                children: [
                                  Text(a['symbol'] as String,
                                      style: const TextStyle(
                                          fontSize: 15,
                                          fontWeight: FontWeight.w700)),
                                  Text('${a['models']} моделей · среднее',
                                      style: const TextStyle(
                                          color: GretaColors.textDim,
                                          fontSize: 11)),
                                ],
                              ),
                            ),
                            Text(
                              '${(((a['avg_accuracy'] as num?) ?? 0) * 100).toStringAsFixed(1)}%',
                              style: TextStyle(
                                  color: accuracyColor(
                                      ((a['avg_accuracy'] as num?) ?? 0) * 100),
                                  fontSize: 16,
                                  fontWeight: FontWeight.w700),
                            ),
                            const SizedBox(width: 6),
                            const Icon(Icons.chevron_right,
                                color: GretaColors.textDim, size: 20),
                          ],
                        ),
                      ),
                    ),
                ],
              ),
            ),
    );
  }
}

/// 6 моделей с живой динамикой — точная копия «Карты здоровья» сайта.
class SingularityScreen extends StatefulWidget {
  final String symbol;
  const SingularityScreen({super.key, required this.symbol});

  @override
  State<SingularityScreen> createState() => _SingularityScreenState();
}

class _SingularityScreenState extends State<SingularityScreen> {
  bool _loading = true;
  String? _err;
  List<dynamic> _models = [];
  Timer? _poll;

  @override
  void initState() {
    super.initState();
    _load();
    _poll = Timer.periodic(const Duration(seconds: 30), (_) => _load(silent: true));
  }

  @override
  void dispose() {
    _poll?.cancel();
    super.dispose();
  }

  Future<void> _load({bool silent = false}) async {
    if (!silent) {
      setState(() {
        _loading = true;
        _err = null;
      });
    }
    try {
      final d = await Api.instance.singularity(widget.symbol);
      if (mounted) setState(() => _models = d['models'] as List<dynamic>? ?? []);
    } catch (e) {
      if (mounted && !silent) setState(() => _err = e.toString());
    } finally {
      if (mounted && !silent) setState(() => _loading = false);
    }
  }

  /// Карточка модели: радар + живой процент.
  Widget _buildCard(dynamic m, int idx, int kingIdx, double best) {
    final model = m as Map;
    final radar = (model['radar'] as List<dynamic>? ?? [])
        .map((v) => (v as num).toDouble())
        .toList();
    return SingularityCard(
      name: model['display'] as String? ?? '',
      accuracy: (model['accuracy'] as num?)?.toDouble() ?? 0.0,
      radar: radar.length == 5 ? radar : List.filled(5, 0.1),
      isKing: idx == kingIdx && best > 0,
      hasData: model['has_data'] == true,
      idx: idx,
    );
  }

  @override
  Widget build(BuildContext context) {
    final isLandscape =
        MediaQuery.of(context).orientation == Orientation.landscape;
    // Король — наибольшая точность
    int kingIdx = -1;
    double best = -1;
    for (var i = 0; i < _models.length; i++) {
      final a = ((_models[i] as Map)['accuracy'] as num?)?.toDouble() ?? 0;
      if (a > best) {
        best = a;
        kingIdx = i;
      }
    }

    return Scaffold(
      appBar: AppBar(
        title: Text(widget.symbol),
        actions: [
          IconButton(
            onPressed: _loading ? null : _load,
            icon: const Icon(Icons.refresh),
          ),
        ],
      ),
      body: StateBox(
        loading: _loading,
        error: _err,
        child: _models.isEmpty
            ? const StateBox(
                empty: 'Данные о моделях появятся после нескольких пересчётов',
                child: SizedBox())
            : Column(
                children: [
                  const Padding(
                    padding: EdgeInsets.fromLTRB(14, 12, 14, 6),
                    child: Text(
                      'Карта здоровья · процессы внутри ИИ-ансамбля',
                      style: TextStyle(
                          color: GretaColors.textDim, fontSize: 11),
                    ),
                  ),
                  Expanded(
                    child: LayoutBuilder(
                      builder: (ctx, constraints) {
                        // 1-й дивизион — 6 прогнозных моделей
                        final forecast = _models
                            .where((m) => (m as Map)['division'] != 'context')
                            .toList();
                        // 2-й дивизион — контекстные (пробой)
                        final context = _models
                            .where((m) => (m as Map)['division'] == 'context')
                            .toList();
                        final cols = isLandscape ? 3 : 2;
                        const gap = 10.0;
                        final cardW = (constraints.maxWidth - 24 - gap * (cols - 1)) / cols;
                        final cardH = cardW / 0.78;

                        return ListView(
                          padding: const EdgeInsets.all(12),
                          children: [
                            const Text('ПРОГНОЗНЫЕ МОДЕЛИ',
                                style: TextStyle(
                                    color: GretaColors.textDim,
                                    fontSize: 10,
                                    letterSpacing: 1,
                                    fontWeight: FontWeight.w700)),
                            const SizedBox(height: 8),
                            Wrap(
                              spacing: gap,
                              runSpacing: gap,
                              children: [
                                for (var i = 0; i < forecast.length; i++)
                                  SizedBox(
                                    width: cardW,
                                    height: cardH,
                                    child: _buildCard(forecast[i], i, kingIdx, best),
                                  ),
                              ],
                            ),
                            if (context.isNotEmpty) ...[
                              const SizedBox(height: 18),
                              const Text('КОНТЕКСТНЫЕ МОДЕЛИ',
                                  style: TextStyle(
                                      color: GretaColors.gold,
                                      fontSize: 10,
                                      letterSpacing: 1,
                                      fontWeight: FontWeight.w700)),
                              const SizedBox(height: 8),
                              Wrap(
                                spacing: gap,
                                runSpacing: gap,
                                children: [
                                  for (var i = 0; i < context.length; i++)
                                    SizedBox(
                                      width: cardW,
                                      height: cardH,
                                      child: _buildCard(context[i], 100 + i, kingIdx, best),
                                    ),
                                ],
                              ),
                            ],
                          ],
                        );
                      },
                    ),
                  ),
                ],
              ),
      ),
    );
  }
}
