import 'package:flutter/material.dart';
import 'package:intl/intl.dart';
import '../core/theme.dart';

/// Форматирование чисел с пробелами: 1234567 → «1 234 567».
String fmtNum(num? v) {
  if (v == null) return '—';
  final f = NumberFormat('#,##0', 'ru_RU');
  return f.format(v).replaceAll(',', ' ');
}

String fmtPrice(num? v) {
  if (v == null || v == 0) return '—';
  final digits = v < 10 ? 4 : (v < 1000 ? 2 : 0);
  return NumberFormat('#,##0.${'0' * digits}', 'ru_RU')
      .format(v)
      .replaceAll(',', ' ');
}

String fmtDate(int? ts) {
  if (ts == null || ts == 0) return '—';
  final d = DateTime.fromMillisecondsSinceEpoch(ts * 1000, isUtc: true).toLocal();
  return DateFormat('dd.MM HH:mm').format(d);
}

/// Карточка со значениями темы.
class GCard extends StatelessWidget {
  final Widget child;
  final EdgeInsets padding;
  final VoidCallback? onTap;
  const GCard({
    super.key,
    required this.child,
    this.padding = const EdgeInsets.all(16),
    this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final body = Container(
      padding: padding,
      decoration: BoxDecoration(
        color: GretaColors.surface,
        borderRadius: BorderRadius.circular(14),
        border: Border.all(color: GretaColors.border),
      ),
      child: child,
    );
    if (onTap == null) return body;
    return InkWell(
      borderRadius: BorderRadius.circular(14),
      onTap: onTap,
      child: body,
    );
  }
}

/// Метрика: заголовок + значение (+ цвет).
class MetricTile extends StatelessWidget {
  final String label;
  final String value;
  final Color? color;
  final String? hint;
  const MetricTile({
    super.key,
    required this.label,
    required this.value,
    this.color,
    this.hint,
  });

  @override
  Widget build(BuildContext context) {
    return GCard(
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        mainAxisSize: MainAxisSize.min,
        children: [
          Text(
            label.toUpperCase(),
            style: const TextStyle(
              color: GretaColors.textDim,
              fontSize: 10.5,
              fontWeight: FontWeight.w600,
              letterSpacing: 0.6,
            ),
          ),
          const SizedBox(height: 6),
          Text(
            value,
            style: TextStyle(
              color: color ?? GretaColors.text,
              fontSize: 20,
              fontWeight: FontWeight.w700,
            ),
          ),
          if (hint != null) ...[
            const SizedBox(height: 2),
            Text(hint!,
                style: const TextStyle(
                    color: GretaColors.textDim, fontSize: 10.5)),
          ],
        ],
      ),
    );
  }
}

/// Состояние загрузки / пусто / ошибка.
class StateBox extends StatelessWidget {
  final bool loading;
  final String? error;
  final String? empty;
  final Widget child;
  const StateBox({
    super.key,
    this.loading = false,
    this.error,
    this.empty,
    required this.child,
  });

  @override
  Widget build(BuildContext context) {
    if (loading) {
      return const Padding(
        padding: EdgeInsets.all(40),
        child: Center(
            child: CircularProgressIndicator(color: GretaColors.accent)),
      );
    }
    if (error != null) {
      return Padding(
        padding: const EdgeInsets.all(24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Icon(Icons.cloud_off, color: GretaColors.err, size: 34),
            const SizedBox(height: 10),
            Text(error!,
                textAlign: TextAlign.center,
                style: const TextStyle(color: GretaColors.err, fontSize: 13)),
          ],
        ),
      );
    }
    if (empty != null) {
      return Padding(
        padding: const EdgeInsets.all(32),
        child: Center(
          child: Text(empty!,
              style: const TextStyle(color: GretaColors.textDim, fontSize: 13)),
        ),
      );
    }
    return child;
  }
}

/// Цвет по точности (0..100).
Color accuracyColor(num v) {
  if (v >= 55) return GretaColors.ok;
  if (v >= 50) return GretaColors.accent;
  if (v >= 45) return GretaColors.warn;
  return GretaColors.err;
}


/// Компактная подпись цены для оси графика.
/// 59846.77 → 59 847 ; 1234.5 → 1 235 ; 0.1234 → 0.1234
String fmtAxis(double v, double ref) {
  if (v.abs() >= 1000) {
    final s = v.toStringAsFixed(0);
    return s.replaceAllMapped(
        RegExp(r'(\d)(?=(\d{3})+$)'), (m) => '${m[1]} ');
  }
  if (v.abs() >= 1) return v.toStringAsFixed(2);
  return v.toStringAsFixed(4);
}
