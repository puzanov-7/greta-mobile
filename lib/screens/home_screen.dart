import 'package:flutter/material.dart';
import 'package:flutter_svg/flutter_svg.dart';
import '../core/api.dart';
import '../core/theme.dart';
import '../widgets/common.dart';
import 'forecast_screen.dart';
import 'arena_screen.dart';
import 'news_screen.dart';
import 'wallet_screen.dart';
import 'profile_screen.dart';

class HomeScreen extends StatefulWidget {
  const HomeScreen({super.key});

  @override
  State<HomeScreen> createState() => _HomeScreenState();
}

class _HomeScreenState extends State<HomeScreen> {
  int _tab = 0;

  @override
  Widget build(BuildContext context) {
    final pages = <Widget>[
      const _OverviewTab(),
      const ArenaScreen(),
      const NewsScreen(),
      const WalletScreen(),
      const ProfileScreen(),
    ];
    return Scaffold(
      appBar: AppBar(
        title: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            SvgPicture.asset('assets/greta-logo.svg', width: 26, height: 26),
            const SizedBox(width: 10),
            ShaderMask(
              shaderCallback: (b) => const LinearGradient(
                colors: [Color(0xFF4FC3F7), Color(0xFF00D4FF), Color(0xFF38BDF8)],
                stops: [0.0, 0.45, 1.0],
                begin: Alignment.centerLeft,
                end: Alignment.centerRight,
              ).createShader(b),
              child: const Text(
                'ГРЭТА',
                style: TextStyle(
                  color: Colors.white,
                  fontSize: 18,
                  fontWeight: FontWeight.w800,
                  letterSpacing: 1.5,
                ),
              ),
            ),
          ],
        ),
        actions: [
          Padding(
            padding: const EdgeInsets.only(right: 12),
            child: _BalanceChip(),
          ),
        ],
      ),
      body: pages[_tab],
      bottomNavigationBar: NavigationBar(
        selectedIndex: _tab,
        onDestinationSelected: (i) => setState(() => _tab = i),
        backgroundColor: GretaColors.surface,
        indicatorColor: GretaColors.accent.withValues(alpha: 0.2),
        destinations: const [
          NavigationDestination(
              icon: Icon(Icons.dashboard_outlined),
              selectedIcon: Icon(Icons.dashboard),
              label: 'Обзор'),
          NavigationDestination(
              icon: Icon(Icons.emoji_events_outlined),
              selectedIcon: Icon(Icons.emoji_events),
              label: 'Арена'),
          NavigationDestination(
              icon: Icon(Icons.newspaper_outlined),
              selectedIcon: Icon(Icons.newspaper),
              label: 'Новости'),
          NavigationDestination(
              icon: Icon(Icons.account_balance_wallet_outlined),
              selectedIcon: Icon(Icons.account_balance_wallet),
              label: 'Токены'),
          NavigationDestination(
              icon: Icon(Icons.person_outline),
              selectedIcon: Icon(Icons.person),
              label: 'Профиль'),
        ],
      ),
    );
  }
}

/// Баланс токенов в шапке — обновляется при каждом возврате на экран.
class _BalanceChip extends StatefulWidget {
  const _BalanceChip();

  @override
  State<_BalanceChip> createState() => _BalanceChipState();
}

class _BalanceChipState extends State<_BalanceChip> {
  int? _balance;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    try {
      final r = await Api.instance.wallet();
      final w = r['wallet'] as Map<String, dynamic>? ?? {};
      if (mounted) setState(() => _balance = w['balance'] as int?);
    } catch (_) {}
  }

  @override
  Widget build(BuildContext context) {
    return GestureDetector(
      onTap: _load,
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 10, vertical: 5),
        decoration: BoxDecoration(
          color: GretaColors.surfaceAlt,
          borderRadius: BorderRadius.circular(20),
          border: Border.all(color: GretaColors.border),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            const Icon(Icons.bolt, color: GretaColors.gold, size: 15),
            const SizedBox(width: 4),
            Text(
              _balance == null ? '—' : fmtNum(_balance),
              style: const TextStyle(
                  color: GretaColors.gold,
                  fontSize: 12.5,
                  fontWeight: FontWeight.w700),
            ),
          ],
        ),
      ),
    );
  }
}

/// Обзор: карточки активов + быстрый переход к прогнозу.
class _OverviewTab extends StatefulWidget {
  const _OverviewTab();

  @override
  State<_OverviewTab> createState() => _OverviewTabState();
}

class _OverviewTabState extends State<_OverviewTab> {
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
      final items = await Api.instance.forecasts();
      if (mounted) setState(() => _items = items);
    } catch (e) {
      if (mounted) setState(() => _err = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    if (_loading) return const StateBox(loading: true, child: SizedBox());
    if (_err != null) {
      return StateBox(
        error: _err,
        child: const SizedBox(),
      );
    }

    // Группируем по символу: король + текущая точность.
    final bySym = <String, List<dynamic>>{};
    for (final it in _items) {
      final s = (it as Map)['symbol'] as String? ?? '';
      bySym.putIfAbsent(s, () => []).add(it);
    }

    return RefreshIndicator(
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
          for (final sym in bySym.keys)
            Padding(
              padding: const EdgeInsets.only(bottom: 12),
              child: _AssetCard(
                symbol: sym,
                models: bySym[sym]!,
                onTap: () => Navigator.push(
                  context,
                  MaterialPageRoute(
                      builder: (_) => ForecastScreen(symbol: sym)),
                ).then((_) => _load()),
              ),
            ),
          if (bySym.isEmpty)
            const StateBox(
                empty: 'Прогнозы появятся после пересчёта моделей',
                child: SizedBox()),
        ],
      ),
    );
  }
}

class _AssetCard extends StatelessWidget {
  final String symbol;
  final List<dynamic> models;
  final VoidCallback onTap;
  const _AssetCard(
      {required this.symbol, required this.models, required this.onTap});

  @override
  Widget build(BuildContext context) {
    final king = models.firstWhere(
      (m) => (m as Map)['is_king'] == true,
      orElse: () => models.isNotEmpty ? models.first : null,
    );
    final kingMap = king == null ? null : Map<String, dynamic>.from(king as Map);
    final acc = ((kingMap?['accuracy'] as num?) ?? 0) * 100;

    return GCard(
      onTap: onTap,
      child: Row(
        children: [
          Container(
            width: 44,
            height: 44,
            decoration: BoxDecoration(
              color: GretaColors.gold.withValues(alpha: 0.14),
              borderRadius: BorderRadius.circular(12),
            ),
            child: Center(
              child: Text(
                symbol.replaceAll('USDT', ''),
                style: const TextStyle(
                    color: GretaColors.gold,
                    fontSize: 12,
                    fontWeight: FontWeight.w800),
              ),
            ),
          ),
          const SizedBox(width: 14),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(symbol,
                    style: const TextStyle(
                        fontSize: 15, fontWeight: FontWeight.w700)),
                const SizedBox(height: 3),
                Text(
                  kingMap == null
                      ? 'нет данных'
                      : 'Король: ${kingMap['display'] ?? kingMap['model']}',
                  style: const TextStyle(
                      color: GretaColors.textDim, fontSize: 11.5),
                ),
              ],
            ),
          ),
          Column(
            crossAxisAlignment: CrossAxisAlignment.end,
            children: [
              Text(
                acc == 0 ? '—' : '${acc.toStringAsFixed(1)}%',
                style: TextStyle(
                    color: accuracyColor(acc),
                    fontSize: 17,
                    fontWeight: FontWeight.w700),
              ),
              const Text('точность',
                  style:
                      TextStyle(color: GretaColors.textDim, fontSize: 10)),
            ],
          ),
          const SizedBox(width: 6),
          const Icon(Icons.chevron_right, color: GretaColors.textDim, size: 20),
        ],
      ),
    );
  }
}
