import 'package:flutter/material.dart';
import '../core/api.dart';
import '../core/theme.dart';
import '../widgets/common.dart';

/// Арена моделей: рейтинг по каждому активу + король.
class ArenaScreen extends StatefulWidget {
  const ArenaScreen({super.key});

  @override
  State<ArenaScreen> createState() => _ArenaScreenState();
}

class _ArenaScreenState extends State<ArenaScreen> {
  bool _loading = true;
  String? _err;
  List<dynamic> _items = [];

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
      final items = await Api.instance.arena();
      if (mounted) setState(() => _items = items);
    } catch (e) {
      if (mounted) setState(() => _err = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    return StateBox(
      loading: _loading,
      error: _err,
      child: RefreshIndicator(
        onRefresh: _load,
        color: GretaColors.accent,
        child: _buildList(),
      ),
    );
  }

  Widget _buildList() {
    final bySym = <String, List<dynamic>>{};
    for (final it in _items) {
      final s = (it as Map)['symbol'] as String? ?? '';
      bySym.putIfAbsent(s, () => []).add(it);
    }
    if (bySym.isEmpty) {
      return ListView(children: const [
        SizedBox(height: 120),
        StateBox(empty: 'Арена пока пуста', child: SizedBox()),
      ]);
    }
    return ListView(
      padding: const EdgeInsets.all(14),
      children: [
        for (final sym in bySym.keys) ...[
          Padding(
            padding: const EdgeInsets.only(bottom: 8, top: 4),
            child: Text(sym,
                style: const TextStyle(
                    color: GretaColors.gold,
                    fontSize: 15,
                    fontWeight: FontWeight.w800,
                    letterSpacing: 0.5)),
          ),
          for (final m in bySym[sym]!)
            _ArenaRow(m: Map<String, dynamic>.from(m as Map)),
          const SizedBox(height: 18),
        ],
      ],
    );
  }
}

class _ArenaRow extends StatelessWidget {
  final Map<String, dynamic> m;
  const _ArenaRow({required this.m});

  @override
  Widget build(BuildContext context) {
    final acc = ((m['accuracy'] as num?) ?? 0) * 100;
    final king = m['is_king'] == true;
    final rank = (m['rank'] as num?)?.toDouble() ?? 0;

    return Padding(
      padding: const EdgeInsets.only(bottom: 7),
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 10),
        decoration: BoxDecoration(
          color: king
              ? GretaColors.gold.withValues(alpha: 0.10)
              : GretaColors.surface,
          borderRadius: BorderRadius.circular(12),
          border: Border.all(
              color: king
                  ? GretaColors.gold.withValues(alpha: 0.45)
                  : GretaColors.border),
        ),
        child: Row(
          children: [
            SizedBox(
              width: 22,
              child: king
                  ? const Icon(Icons.emoji_events,
                      color: GretaColors.gold, size: 16)
                  : Text('—',
                      style: const TextStyle(
                          color: GretaColors.textDim, fontSize: 12)),
            ),
            const SizedBox(width: 6),
            Expanded(
              child: Text(m['display'] ?? m['model'] ?? '',
                  style: const TextStyle(
                      fontSize: 13, fontWeight: FontWeight.w600)),
            ),
            Column(
              crossAxisAlignment: CrossAxisAlignment.end,
              children: [
                Text(
                  acc == 0 ? '—' : '${acc.toStringAsFixed(1)}%',
                  style: TextStyle(
                      color: accuracyColor(acc),
                      fontSize: 14,
                      fontWeight: FontWeight.w700),
                ),
                Text('вес ${rank.toStringAsFixed(2)}',
                    style: const TextStyle(
                        color: GretaColors.textDim, fontSize: 9.5)),
              ],
            ),
          ],
        ),
      ),
    );
  }
}
