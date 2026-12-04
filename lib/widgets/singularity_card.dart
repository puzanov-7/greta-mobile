import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../core/theme.dart';

/// Карточка модели — точная копия «Карты здоровья» сайта.
///
/// 5 осей (формулы сайта):
///   Т — точность (сходимость с движением цены)
///   К — качество (инверсия MAE)
///   О — опыт (лог числа проверок)
///   С — самопроверка (валидные внутренние метрики)
///   Н — экономичность (инверсия расхода токенов)
///
/// Живая динамика: процент «дышит» ±0.4 % вокруг реальной базы —
/// та же формула, что на сайте:
///   hit_live = hit + 0.004·sin(t/37 + idx·1.9) + 0.0018·sin(t/7.3 + idx)
class SingularityCard extends StatefulWidget {
  final String name;
  final double accuracy;    // 0..1
  final List<double> radar; // 5 осей 0..1
  final bool isKing;
  final bool hasData;
  final int idx;

  const SingularityCard({
    super.key,
    required this.name,
    required this.accuracy,
    required this.radar,
    this.isKing = false,
    this.hasData = true,
    this.idx = 0,
  });

  @override
  State<SingularityCard> createState() => _SingularityCardState();
}

class _SingularityCardState extends State<SingularityCard>
    with SingleTickerProviderStateMixin {
  late AnimationController _grow;
  late Animation<double> _growAnim;
  Timer? _tick;
  late double _phaseBase;

  @override
  void initState() {
    super.initState();
    _phaseBase = DateTime.now().millisecondsSinceEpoch / 1000.0;
    _grow = AnimationController(
        vsync: this, duration: const Duration(milliseconds: 900));
    _growAnim = CurvedAnimation(parent: _grow, curve: Curves.easeOutCubic);
    _grow.forward();
    // Живая динамика — каждые 700 мс (как на сайте)
    _tick = Timer.periodic(const Duration(milliseconds: 700), (_) {
      if (mounted) setState(() {});
    });
  }

  @override
  void dispose() {
    _tick?.cancel();
    _grow.dispose();
    super.dispose();
  }

  /// Формула «дыхания» с сайта.
  double get _liveHit {
    final t = DateTime.now().millisecondsSinceEpoch / 1000.0;
    final v = widget.accuracy +
        0.004 * math.sin(t / 37.0 + widget.idx * 1.9) +
        0.0018 * math.sin(t / 7.3 + widget.idx);
    return v.clamp(0.0, 1.0);
  }

  /// Цвет — по реальной точности (пороги сайта).
  Color get _color {
    if (!widget.hasData) return GretaColors.textDim;
    final h = widget.accuracy;
    if (h >= 0.56) return const Color(0xFF34D399); // зелёный
    if (h >= 0.52) return const Color(0xFF7DD3FC); // голубой
    if (h >= 0.50) return const Color(0xFFFBBF24); // жёлтый
    if (h >= 0.46) return const Color(0xFFFB923C); // оранжевый
    return const Color(0xFFF87171);                // красный
  }

  @override
  Widget build(BuildContext context) {
    final pct = _liveHit * 100;
    return Container(
      padding: const EdgeInsets.all(10),
      decoration: BoxDecoration(
        color: GretaColors.surface,
        borderRadius: BorderRadius.circular(14),
        border: Border.all(
          color: widget.isKing
              ? GretaColors.gold.withValues(alpha: 0.55)
              : GretaColors.border,
          width: widget.isKing ? 1.5 : 1,
        ),
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          // Заголовок
          Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              Flexible(
                child: Text(
                  widget.name,
                  maxLines: 1,
                  overflow: TextOverflow.ellipsis,
                  style: const TextStyle(
                      fontSize: 11.5, fontWeight: FontWeight.w700),
                ),
              ),
              if (widget.isKing)
                const Padding(
                  padding: EdgeInsets.only(left: 3),
                  child: Icon(Icons.emoji_events,
                      color: GretaColors.gold, size: 12),
                )
              else if (widget.hasData)
                const Padding(
                  padding: EdgeInsets.only(left: 3),
                  child: Icon(Icons.close,
                      color: GretaColors.err, size: 11),
                ),
            ],
          ),
          const SizedBox(height: 6),
          // Радар
          AspectRatio(
            aspectRatio: 1,
            child: AnimatedBuilder(
              animation: _growAnim,
              builder: (ctx, _) => CustomPaint(
                painter: _SingularityPainter(
                  values: widget.radar,
                  progress: _growAnim.value,
                  color: _color,
                  isKing: widget.isKing,
                ),
              ),
            ),
          ),
          const SizedBox(height: 6),
          // Процент (живой)
          Text(
            widget.hasData ? '${pct.toStringAsFixed(3)}%' : '—',
            style: TextStyle(
                color: _color,
                fontSize: 13.5,
                fontWeight: FontWeight.w800),
          ),
        ],
      ),
    );
  }
}

class _SingularityPainter extends CustomPainter {
  final List<double> values;
  final double progress;
  final Color color;
  final bool isKing;

  _SingularityPainter({
    required this.values,
    required this.progress,
    required this.color,
    required this.isKing,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final cx = size.width / 2;
    final cy = size.height / 2;
    final r = math.min(cx, cy) - 8;
    const labels = ['Т', 'К', 'О', 'С', 'Н'];
    final n = labels.length;

    // Сетка
    final gridPaint = Paint()
      ..color = GretaColors.border.withValues(alpha: 0.7)
      ..style = PaintingStyle.stroke
      ..strokeWidth = 0.8;

    for (var ring = 1; ring <= 4; ring++) {
      final rr = r * ring / 4;
      final path = Path();
      for (var i = 0; i < n; i++) {
        final a = -math.pi / 2 + (2 * math.pi * i / n);
        final x = cx + rr * math.cos(a);
        final y = cy + rr * math.sin(a);
        if (i == 0) {
          path.moveTo(x, y);
        } else {
          path.lineTo(x, y);
        }
      }
      path.close();
      canvas.drawPath(path, gridPaint);
    }
    for (var i = 0; i < n; i++) {
      final a = -math.pi / 2 + (2 * math.pi * i / n);
      canvas.drawLine(
          Offset(cx, cy),
          Offset(cx + r * math.cos(a), cy + r * math.sin(a)),
          gridPaint);
    }

    // Область значений
    final fill = Paint()
      ..color = color.withValues(alpha: 0.28)
      ..style = PaintingStyle.fill;
    final stroke = Paint()
      ..color = color
      ..style = PaintingStyle.stroke
      ..strokeWidth = isKing ? 2.2 : 1.6;

    if (values.length >= n) {
      final path = Path();
      for (var i = 0; i < n; i++) {
        final v = values[i].clamp(0.0, 1.0) * progress;
        final a = -math.pi / 2 + (2 * math.pi * i / n);
        final x = cx + r * v * math.cos(a);
        final y = cy + r * v * math.sin(a);
        if (i == 0) {
          path.moveTo(x, y);
        } else {
          path.lineTo(x, y);
        }
      }
      path.close();
      canvas.drawPath(path, fill);
      canvas.drawPath(path, stroke);
    }

    // Подписи осей
    for (var i = 0; i < n; i++) {
      final a = -math.pi / 2 + (2 * math.pi * i / n);
      final tp = TextPainter(
        text: TextSpan(
            text: labels[i],
            style: const TextStyle(
                color: GretaColors.textDim, fontSize: 7.5)),
        textDirection: TextDirection.ltr,
      )..layout();
      tp.paint(
        canvas,
        Offset(cx + (r + 8) * math.cos(a) - tp.width / 2,
            cy + (r + 8) * math.sin(a) - tp.height / 2),
      );
    }
  }

  @override
  bool shouldRepaint(_SingularityPainter old) => true;
}
