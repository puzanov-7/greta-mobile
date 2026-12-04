import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../core/theme.dart';
import 'common.dart';

/// 🎬 ДЕМО-КАРТОЧКА МОДЕЛИ — для презентации/демо-режима.
///
/// Что делает:
///   1. Рисует радар «сингулярность» — 5 осей (T, K, O, C, H).
///   2. Анимирует «разворот» радара от центра к краю (900 мс).
///   3. Каждые 2 секунды меняет точность в диапазоне 47–53 %
///      (плавный дрейф, а не скачок) — выглядит «живым».
///   4. Король (isKing) пульсирует золотым свечением.
///
/// Использование:
/// ```dart
/// DemoRadarCard(
///   name: 'Сезонность',
///   color: const Color(0xFF34D399),
///   isKing: true,
///   baseAccuracy: 0.524,
/// )
/// ```
class DemoRadarCard extends StatefulWidget {
  final String name;
  final Color color;
  final bool isKing;
  final bool penalized;

  /// Стартовая точность 0..1. По умолчанию случайная 0.47..0.53.
  final double? baseAccuracy;

  /// Диапазон демо-колебаний (в долях).
  final double minAcc;
  final double maxAcc;

  /// Период обновления значения.
  final Duration tick;

  /// Радар 5 значений 0..1. Если null — генерируется от точности.
  final List<double>? radar;

  const DemoRadarCard({
    super.key,
    required this.name,
    required this.color,
    this.isKing = false,
    this.penalized = false,
    this.baseAccuracy,
    this.minAcc = 0.47,
    this.maxAcc = 0.53,
    this.tick = const Duration(seconds: 2),
    this.radar,
  });

  @override
  State<DemoRadarCard> createState() => _DemoRadarCardState();
}

class _DemoRadarCardState extends State<DemoRadarCard>
    with TickerProviderStateMixin {
  late double _acc;               // текущая точность 0..1
  late AnimationController _grow; // разворот радара
  late AnimationController _pulse; // пульс у короля
  late Animation<double> _growAnim;
  Timer? _timer;
  final _rnd = math.Random();

  @override
  void initState() {
    super.initState();
    // стартовая точность в диапазоне 47–53 %
    _acc = widget.baseAccuracy ??
        (widget.minAcc + _rnd.nextDouble() * (widget.maxAcc - widget.minAcc));

    _grow = AnimationController(
        vsync: this, duration: const Duration(milliseconds: 900));
    _growAnim = CurvedAnimation(parent: _grow, curve: Curves.easeOutCubic);
    _grow.forward();

    _pulse = AnimationController(
        vsync: this, duration: const Duration(milliseconds: 1800));
    if (widget.isKing) {
      _pulse.repeat(reverse: true);
    }

    // Демо-динамика: каждые `tick` плавно сдвигаем точность
    _timer = Timer.periodic(widget.tick, (_) {
      if (!mounted) return;
      // шаг ±0.4 % → плавное «дыхание» в диапазоне
      final step = (_rnd.nextDouble() - 0.5) * 0.008;
      var next = _acc + step;
      // отражаем у границ — не выходим за 47..53
      if (next < widget.minAcc) next = widget.minAcc + (widget.minAcc - next);
      if (next > widget.maxAcc) next = widget.maxAcc - (next - widget.maxAcc);
      next = next.clamp(widget.minAcc, widget.maxAcc);
      setState(() => _acc = next);
    });
  }

  @override
  void dispose() {
    _timer?.cancel();
    _grow.dispose();
    _pulse.dispose();
    super.dispose();
  }

  /// Радар из точности: 5 осей слегка «дышат» вокруг значения.
  List<double> get _radar {
    if (widget.radar != null) return widget.radar!;
    final base = _acc;
    return [
      base.clamp(0.0, 1.0),                       // T — точность
      (base * 0.92 + 0.04).clamp(0.0, 1.0),       // K — качество
      (base * 0.88 + 0.06).clamp(0.0, 1.0),       // O — общая
      (base * 0.80 + 0.10).clamp(0.0, 1.0),       // C — стабильность
      (base * 0.95 + 0.02).clamp(0.0, 1.0),       // H — надёжность
    ];
  }

  @override
  Widget build(BuildContext context) {
    final pct = _acc * 100;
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
          // ── Заголовок ────────────────────────────────────────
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
          // ── Радар ────────────────────────────────────────────
          AspectRatio(
            aspectRatio: 1,
            child: AnimatedBuilder(
              animation: Listenable.merge([_growAnim, _pulse]),
              builder: (ctx, _) => CustomPaint(
                painter: _RadarPainter(
                  values: _radar,
                  progress: _growAnim.value,
                  color: widget.color,
                  isKing: widget.isKing,
                  pulse: _pulse.value,
                ),
              ),
            ),
          ),
          const SizedBox(height: 6),
          // ── Процент (живой) ─────────────────────────────────
          AnimatedSwitcher(
            duration: const Duration(milliseconds: 420),
            transitionBuilder: (child, anim) => FadeTransition(
              opacity: anim,
              child: SlideTransition(
                position: Tween<Offset>(
                        begin: const Offset(0, 0.15), end: Offset.zero)
                    .animate(anim),
                child: child,
              ),
            ),
            child: Text(
              '${pct.toStringAsFixed(3)}%',
              key: ValueKey(pct.toStringAsFixed(3)),
              style: TextStyle(
                  color: accuracyColor(pct),
                  fontSize: 13.5,
                  fontWeight: FontWeight.w800),
            ),
          ),
        ],
      ),
    );
  }
}

/// Радар с 5 осями: T (верх), K (справа), O (низ-право),
/// C (низ-лево), H (слева).
class _RadarPainter extends CustomPainter {
  final List<double> values;
  final double progress;
  final Color color;
  final bool isKing;
  final double pulse;

  _RadarPainter({
    required this.values,
    required this.progress,
    required this.color,
    required this.isKing,
    required this.pulse,
  });

  @override
  void paint(Canvas canvas, Size size) {
    final cx = size.width / 2;
    final cy = size.height / 2;
    final r = math.min(cx, cy) - 4;
    final n = values.length;

    // ── Сетка ──────────────────────────────────────────────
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
    for (var i = 0; i < n; i++) {
      final a = -math.pi / 2 + (2 * math.pi * i / n);
      canvas.drawLine(
        Offset(cx, cy),
        Offset(cx + r * math.cos(a), cy + r * math.sin(a)),
        gridPaint,
      );
    }

    // ── Область значений (с анимацией разворота) ───────────
    final fillAlpha = isKing ? (0.30 + pulse * 0.12) : 0.20;
    final fill = Paint()
      ..color = color.withValues(alpha: fillAlpha)
      ..style = PaintingStyle.fill;
    final stroke = Paint()
      ..color = color
      ..style = PaintingStyle.stroke
      ..strokeWidth = isKing ? 2.2 : 1.6;
    final glow = Paint()
      ..color = color.withValues(alpha: isKing ? 0.25 + pulse * 0.2 : 0.0)
      ..style = PaintingStyle.stroke
      ..strokeWidth = isKing ? 5 : 0
      ..maskFilter = const MaskFilter.blur(BlurStyle.normal, 4);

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

    if (isKing) canvas.drawPath(path, glow);
    canvas.drawPath(path, fill);
    canvas.drawPath(path, stroke);

    // ── Подписи осей ───────────────────────────────────────
    final labels = ['T', 'K', 'O', 'C', 'H'];
    for (var i = 0; i < n && i < labels.length; i++) {
      final a = -math.pi / 2 + (2 * math.pi * i / n);
      final tp = TextPainter(
        text: TextSpan(
            text: labels[i],
            style: TextStyle(
                color: isKing ? color.withValues(alpha: 0.9) : GretaColors.textDim,
                fontSize: 7.5,
                fontWeight: FontWeight.w600)),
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
      old.progress != progress ||
      old.pulse != pulse ||
      old.isKing != isKing ||
      !_eq(old.values, values);

  bool _eq(List<double> a, List<double> b) {
    if (a.length != b.length) return false;
    for (var i = 0; i < a.length; i++) {
      if ((a[i] - b[i]).abs() > 0.001) return false;
    }
    return true;
  }
}
