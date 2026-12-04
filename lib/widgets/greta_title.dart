// Заголовок «ГРЭТА» в стиле Wayland-Yutani.
//
// Отличия от обычного Text:
//   • курсив (italic);
//   • широкий трекинг 0.18em;
//   • наклон вправо (skewX -10°) — фирменный «сдвиг» W-Y;
//   • трёхслойное неоновое свечение: близкое бирюзовое, среднее
//     бирюзовое, дальнее синее;
//   • тонкие градиентные линии над и под названием (через CustomPaint).
//
// Заменяет прежний ShaderMask-градиент: тот «обрезал» кириллические
// заглавные сверху и не давал наклона.

import 'dart:math' as math;

import 'package:flutter/material.dart';

class GretaTitle extends StatelessWidget {
  /// Размер шрифта. По умолчанию — как в шапке приложения.
  final double fontSize;
  final bool withLines;
  final bool withLogo;

  const GretaTitle({
    super.key,
    this.fontSize = 20,
    this.withLines = true,
    this.withLogo = true,
  });

  @override
  Widget build(BuildContext context) {
    final text = Text(
      'ГРЭТА',
      style: TextStyle(
        fontSize: fontSize,
        fontWeight: FontWeight.w700,
        fontStyle: FontStyle.italic,
        letterSpacing: fontSize * 0.18,
        height: 1.0,
        color: Colors.white,
        // Свечение в три слоя — как в CSS text-shadow.
        shadows: const [
          Shadow(color: Color(0x8C00F0FF), blurRadius: 8),   // близкое
          Shadow(color: Color(0x4000F0FF), blurRadius: 24),  // среднее
          Shadow(color: Color(0x260055FF), blurRadius: 48),  // дальнее
        ],
      ),
    );

    Widget content = withLines
        ? CustomPaint(
            painter: _LinesPainter(),
            child: Padding(
              padding: EdgeInsets.symmetric(
                horizontal: fontSize * 0.3,
                vertical: fontSize * 0.22,
              ),
              child: text,
            ),
          )
        : text;

    // Наклон вправо: skewX(-10°)
    content = Transform(
      alignment: Alignment.center,
      transform: Matrix4.skewX(-10 * math.pi / 180),
      child: content,
    );

    if (!withLogo) return content;
    return Row(
      mainAxisSize: MainAxisSize.min,
      children: [
        const _GretaMark(),
        SizedBox(width: fontSize * 0.5),
        content,
      ],
    );
  }
}

/// Тонкие градиентные линии над и под названием.
class _LinesPainter extends CustomPainter {
  static const _accent = Color(0xFF00F0FF);

  @override
  void paint(Canvas canvas, Size size) {
    final p = Paint()
      ..shader = const LinearGradient(
        colors: [
          Color(0x0000F0FF),
          _accent,
          _accent,
          Color(0x0000F0FF),
        ],
        stops: [0.0, 0.15, 0.85, 1.0],
      ).createShader(Rect.fromLTWH(0, 0, size.width, 1))
      ..strokeWidth = 1.0
      ..style = PaintingStyle.stroke;

    // верхняя линия
    canvas.drawLine(
      Offset(0, size.height * 0.18),
      Offset(size.width, size.height * 0.18),
      p,
    );
    // нижняя линия
    canvas.drawLine(
      Offset(0, size.height * 0.95),
      Offset(size.width, size.height * 0.95),
      p,
    );
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}

/// Логотип: окружность с орбитой и спутником (как у ГРЭТА).
class _GretaMark extends StatelessWidget {
  const _GretaMark();

  @override
  Widget build(BuildContext context) {
    return SizedBox(
      width: 24,
      height: 24,
      child: CustomPaint(painter: _MarkPainter()),
    );
  }
}

class _MarkPainter extends CustomPainter {
  static const _accent = Color(0xFF38BDF8);

  @override
  void paint(Canvas canvas, Size size) {
    final c = Offset(size.width / 2, size.height / 2);
    final r = size.width * 0.34;

    // планета
    final planet = Paint()
      ..color = _accent.withValues(alpha: 0.9)
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1.4;
    canvas.drawCircle(c, r, planet);

    // орбита (эллипс под наклоном)
    final orbit = Paint()
      ..color = _accent.withValues(alpha: 0.55)
      ..style = PaintingStyle.stroke
      ..strokeWidth = 1.1;
    canvas.save();
    canvas.translate(c.dx, c.dy);
    canvas.rotate(-0.5);
    canvas.drawOval(
      Rect.fromCenter(
          center: Offset.zero, width: size.width * 0.92, height: size.height * 0.42),
      orbit,
    );
    canvas.restore();

    // спутник
    final moon = Paint()..color = _accent;
    canvas.drawCircle(
      Offset(size.width * 0.80, size.height * 0.30),
      size.width * 0.075,
      moon,
    );
  }

  @override
  bool shouldRepaint(covariant CustomPainter oldDelegate) => false;
}
