import 'dart:math' as math;
import 'package:flutter/material.dart';
import '../core/theme.dart';
import 'common.dart';

/// Карточка модели с радаром «сингулярность» — как на десктопе.
///
/// 5 осей: T (точность), A (активность), O (общая), B (база), H (надёжность).
/// Анимация: радар «разворачивается» от центра к краю (900 мс),
/// затем пульсирует лёгким свечением у победителя.
class RadarCard extends StatefulWidget {
  final String name;
  final List<double> radar;   // 5 значений 0..1
  final double accuracy;      // 0..1
  final bool isKing;
  final bool penalized;
  final Color color;
  const RadarCard({
    super.key,
    required this.name,
    required this.radar,
    required this.accuracy,
    required this.color,
    this.isKing = false,
    this.penalized = false,
  });

  @override
  State<RadarCard> createState() => _RadarCardState();
}

class _RadarCardState extends State<RadarCard>
    with SingleTickerProviderStateMixin {
  late AnimationController _ctrl;
  late Animation<double> _grow;

  @override
  void initState() {
    super.initState();
    _ctrl = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 900),
    );
    _grow = CurvedAnimation(parent: _ctrl, curve: Curves.easeOutCubic);
    _ctrl.forward();
    if (widget.isKing) {
      // Пульсация победителя — повтор
      _ctrl.addStatusListener((s) {
        if (s == AnimationStatus.completed) {
          Future.delayed(const Duration(milliseconds: 900), () {
            if (mounted) _ctrl.forward(from: 0.4);
          });
        }
      });
    }
  }

  @override
  void dispose() {
    _ctrl.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final accPct = widget.accuracy * 100;
    final accLabel = widget.accuracy > 0
        ? '${accPct.toStringAsFixed(3)}%'
        : '—';
    final accColor = widget.accuracy > 0 ? accuracyColor(accPct) : GretaColors.err;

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
                ),
              if (widget.penalized)
                const Padding(
                  padding: EdgeInsets.only(left: 3),
                  child: Text('✕',
                      style: TextStyle(color: GretaColors.err, fontSize: 11)),
                ),
            ],
          ),
          const SizedBox(height: 6),
          // Радар
          AspectRatio(
            aspectRatio: 1,
            child: AnimatedBuilder(
              animation: _grow,
              builder: (ctx, _) => CustomPaint(
                painter: _RadarPainter(
                  values: widget.radar,
                  progress: _grow.value,
                  color: widget.color,
                  isKing: widget.isKing,
                ),
              ),
            ),
          ),
          const SizedBox(height: 6),
          Text(
            accLabel,
            style: TextStyle(
                color: accColor, fontSize: 14, fontWeight: FontWeight.w800),
          ),
        ],
      ),
    );
  }
}

class _RadarPainter extends CustomPainter {
  final List<double> values;
  final double progress;
  final Color color;
  final bool isKing;

  _RadarPainter({
    required this.values,
    required this.progress,
    required this.color,
    required this.isKing,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final cx = size.width / 2;
    final cy = size.height / 2;
    final r = math.min(cx, cy) - 4;
    final n = values.length;

    // Сетка (ромбы)
    final gridPaint = Paint()
      ..color = GretaColors.border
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
    // Оси
    for (var i = 0; i < n; i++) {
      final a = -math.pi / 2 + (2 * math.pi * i / n);
      canvas.drawLine(
        Offset(cx, cy),
        Offset(cx + r * math.cos(a), cy + r * math.sin(a)),
        gridPaint,
      );
    }

    // Область значений (с анимацией)
    final fill = Paint()
      ..color = color.withValues(alpha: isKing ? 0.35 : 0.22)
      ..style = PaintingStyle.fill;
    final stroke = Paint()
      ..color = color
      ..style = PaintingStyle.stroke
      ..strokeWidth = isKing ? 2.2 : 1.6;

    final path = Path();
    for (var i = 0; i < n; i++) {
      final v = (values[i].clamp(0.0, 1.0)) * progress;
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

    // Подписи осей
    final labels = ['T', 'A', 'O', 'B', 'H'];
    for (var i = 0; i < n && i < labels.length; i++) {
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
        Offset(cx + (r + 6) * math.cos(a) - tp.width / 2,
            cy + (r + 6) * math.sin(a) - tp.height / 2),
      );
    }
  }

  @override
  bool shouldRepaint(_RadarPainter old) =>
      old.progress != progress || old.values != values;
}
