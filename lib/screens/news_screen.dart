import 'package:flutter/material.dart';
import '../core/api.dart';
import '../core/theme.dart';
import '../widgets/common.dart';

class NewsScreen extends StatefulWidget {
  const NewsScreen({super.key});

  @override
  State<NewsScreen> createState() => _NewsScreenState();
}

class _NewsScreenState extends State<NewsScreen> {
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
      final items = await Api.instance.news();
      if (mounted) setState(() => _items = items);
    } catch (e) {
      if (mounted) setState(() => _err = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Color _sentColor(String s) {
    switch (s.toLowerCase()) {
      case 'positive':
      case 'позитив':
        return GretaColors.ok;
      case 'negative':
      case 'негатив':
        return GretaColors.err;
      default:
        return GretaColors.textDim;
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
        child: _items.isEmpty
            ? ListView(children: const [
                SizedBox(height: 120),
                StateBox(empty: 'Новостей пока нет', child: SizedBox()),
              ])
            : ListView.separated(
                padding: const EdgeInsets.all(14),
                itemCount: _items.length,
                separatorBuilder: (_, __) => const SizedBox(height: 8),
                itemBuilder: (ctx, i) {
                  final n = Map<String, dynamic>.from(_items[i] as Map);
                  final sent = (n['sentiment'] ?? '').toString();
                  final score = (n['score'] as num?)?.toDouble() ?? 0;
                  final title = (n['title_ru'] as String?)?.isNotEmpty == true
                      ? n['title_ru'] as String
                      : (n['title'] as String? ?? '');
                  return GCard(
                    padding: const EdgeInsets.all(12),
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        Row(
                          children: [
                            Container(
                              padding: const EdgeInsets.symmetric(
                                  horizontal: 6, vertical: 2),
                              decoration: BoxDecoration(
                                color: GretaColors.gold.withValues(alpha: 0.14),
                                borderRadius: BorderRadius.circular(6),
                              ),
                              child: Text(n['symbol'] ?? '',
                                  style: const TextStyle(
                                      color: GretaColors.gold,
                                      fontSize: 9.5,
                                      fontWeight: FontWeight.w700)),
                            ),
                            const Spacer(),
                            Text(fmtDate((n['published'] as num?)?.toInt()),
                                style: const TextStyle(
                                    color: GretaColors.textDim, fontSize: 10)),
                          ],
                        ),
                        const SizedBox(height: 6),
                        Text(title,
                            style: const TextStyle(
                                fontSize: 13, height: 1.35)),
                        const SizedBox(height: 6),
                        Row(
                          children: [
                            Icon(Icons.circle,
                                size: 7, color: _sentColor(sent)),
                            const SizedBox(width: 5),
                            Text(
                              '${n['source'] ?? ''} · ${sent.isEmpty ? 'нейтрально' : sent}'
                              '${score != 0 ? ' ${score.toStringAsFixed(2)}' : ''}',
                              style: TextStyle(
                                  color: _sentColor(sent), fontSize: 10.5),
                            ),
                          ],
                        ),
                      ],
                    ),
                  );
                },
              ),
      ),
    );
  }
}
