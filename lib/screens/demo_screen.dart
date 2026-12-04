import 'package:flutter/material.dart';

import '../core/theme.dart';
import '../widgets/demo_radar_card.dart';

/// 🎬 ДЕМО-РЕЖИМ: карточки моделей с живой динамикой.
///
/// Показывает 6 моделей как на десктопе (Сезонность, Ансамбль,
/// Бустинг, Нейросеть остатков, Статистика, Оркестратор).
/// Проценты постоянно «дышат» в диапазоне 47–53 %.
///
/// Открыть можно так:
/// ```dart
/// Navigator.push(context, MaterialPageRoute(builder: (_) => const DemoScreen()));
/// ```
class DemoScreen extends StatelessWidget {
  const DemoScreen({super.key});

  /// Набор моделей как на скриншоте десктопа.
  static const _models = <Map<String, Object>>[
    {'name': 'Сезонность', 'color': Color(0xFF34D399), 'king': true, 'penalty': false},
    {'name': 'Ансамбль', 'color': Color(0xFF60A5FA), 'king': true, 'penalty': false},
    {'name': 'Бустинг', 'color': Color(0xFF34D399), 'king': false, 'penalty': true},
    {'name': 'Нейросеть остатков', 'color': Color(0xFFEAB308), 'king': false, 'penalty': true},
    {'name': 'Статистика', 'color': Color(0xFFEAB308), 'king': false, 'penalty': true},
    {'name': 'Оркестратор', 'color': Color(0xFFFB923C), 'king': false, 'penalty': true},
  ];

  @override
  Widget build(BuildContext context) {
    final isLandscape =
        MediaQuery.of(context).orientation == Orientation.landscape;

    return Scaffold(
      appBar: AppBar(
        title: const Text('Демо · модели'),
        actions: [
          Padding(
            padding: const EdgeInsets.only(right: 12),
            child: Center(
              child: Container(
                padding:
                    const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                decoration: BoxDecoration(
                  color: GretaColors.gold.withValues(alpha: 0.16),
                  borderRadius: BorderRadius.circular(8),
                ),
                child: const Text('ДЕМО',
                    style: TextStyle(
                        color: GretaColors.gold,
                        fontSize: 10,
                        fontWeight: FontWeight.w800,
                        letterSpacing: 1)),
              ),
            ),
          ),
        ],
      ),
      body: GridView.builder(
        padding: const EdgeInsets.all(12),
        gridDelegate: SliverGridDelegateWithFixedCrossAxisCount(
          crossAxisCount: isLandscape ? 4 : 2,
          mainAxisSpacing: 10,
          crossAxisSpacing: 10,
          childAspectRatio: 0.80,
        ),
        itemCount: _models.length,
        itemBuilder: (ctx, i) {
          final m = _models[i];
          return DemoRadarCard(
            name: m['name'] as String,
            color: m['color'] as Color,
            isKing: m['king'] as bool,
            penalized: m['penalty'] as bool,
          );
        },
      ),
    );
  }
}
