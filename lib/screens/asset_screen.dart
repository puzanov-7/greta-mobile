import 'dart:async';

import 'package:flutter/material.dart';
import 'package:shared_preferences/shared_preferences.dart';

import '../core/endpoints.dart';
import '../core/local_db.dart';
import '../core/theme.dart';
import '../widgets/site_view.dart';

/// Экран актива: три вкладки, каждая — настоящая страница сайта
/// в нативном WebView.
///
///   • Рынок     — график цены с прогнозом и пробоями (Plotly сайта);
///   • Сентимент — график сентимента + список новостей под ним;
///   • Дайджест  — сгенерированный текст (обновляется раз в 15 минут).
///
/// Особенности:
///   • WebView занимает ВСЮ высоту — график крупный, интерактивный;
///   • автообновление каждые 60 секунд (плавно, без «прыжка» вьюпорта:
///     WebView не пересоздаётся, страница сама себя обновляет);
///   • зум/позиция графика сохраняются в локальной БД (Лавина) и
///     восстанавливаются при повторном открытии актива;
///   • показываются только те вкладки, что включены в настройках —
///     за выключенные токены не списываются.
class AssetScreen extends StatefulWidget {
  final String symbol;
  const AssetScreen({super.key, required this.symbol});

  @override
  State<AssetScreen> createState() => _AssetScreenState();
}

class _AssetScreenState extends State<AssetScreen>
    with SingleTickerProviderStateMixin, WidgetsBindingObserver {
  late TabController _tabs;

  /// Какие вкладки включены пользователем: [рынок, сентимент, дайджест].
  List<bool> _enabled = const [true, true, true];

  /// Индекс вкладки среди включённых (0..n-1).
  int _shown = 0;

  /// Таймер автообновления содержимого вкладок.
  Timer? _tick;

  /// Счётчик перезагрузок: передаём в _EmbedPage как key/refresh.
  int _reload = 0;

  static const _names = ['market', 'sentiment', 'digest'];
  static const _labels = ['Рынок', 'Сентимент', 'Дайджест'];

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);
    _tabs = TabController(length: 3, vsync: this);
    _tabs.addListener(() {
      if (!_tabs.indexIsChanging) setState(() {});
    });
    _loadTabs();
    _startTick();
  }

  @override
  void dispose() {
    WidgetsBinding.instance.removeObserver(this);
    _tick?.cancel();
    _tabs.dispose();
    super.dispose();
  }

  /// Автообновление: каждые 60 секунд. Сами данные на сервере меняются
  /// раз в 15 минут (прогноз) и раз в 5 минут (пробой), график — каждые
  /// 30 секунд. Чаще 60 секунд перезагружать страницу бессмысленно:
  /// Plotly-страница тяжёлая, а визуальных изменений не будет.
  void _startTick() {
    _tick?.cancel();
    _tick = Timer.periodic(const Duration(seconds: 60), (_) {
      if (!mounted) return;
      setState(() => _reload++);
    });
  }

  /// Загрузка настроек вкладок: сначала из локальной БД, затем из prefs.
  Future<void> _loadTabs() async {
    List<bool> enabled = const [true, true, true];
    try {
      if (LocalDb.isReady) {
        enabled = await LocalDb.tabs();
      } else {
        final prefs = await SharedPreferences.getInstance();
        enabled = [
          prefs.getBool('tab_market') ?? true,
          prefs.getBool('tab_sentiment') ?? true,
          prefs.getBool('tab_digest') ?? true,
        ];
      }
    } catch (_) {}
    if (!mounted) return;
    setState(() {
      _enabled = enabled;
      _shown = 0;
      // Пересоздаём контроллер под число включённых вкладок.
      _tabs.dispose();
      final n = enabled.where((e) => e).length.clamp(1, 3);
      _tabs = TabController(length: n, vsync: this);
      _tabs.addListener(() {
        if (!_tabs.indexIsChanging) setState(() {});
      });
    });
  }

  /// Индексы включённых вкладок в исходном порядке.
  List<int> get _visible {
    final out = <int>[];
    for (var i = 0; i < 3; i++) {
      if (_enabled[i]) out.add(i);
    }
    return out.isEmpty ? [0] : out;
  }

  @override
  Widget build(BuildContext context) {
    final vis = _visible;
    return Scaffold(
      backgroundColor: GretaColors.bg,
      appBar: AppBar(
        titleSpacing: 0,
        title: Row(
          children: [
            Text(widget.symbol,
                style: const TextStyle(
                    fontSize: 17, fontWeight: FontWeight.w700)),
            const Spacer(),
            // Индикатор автообновления: маленькая точка, мигает
            // при каждом тике.
            _LiveDot(key: ValueKey(_reload)),
          ],
        ),
        bottom: PreferredSize(
          preferredSize: const Size.fromHeight(42),
          child: Padding(
            padding: const EdgeInsets.fromLTRB(8, 0, 8, 6),
            child: Row(
              children: [
                for (var k = 0; k < vis.length; k++) ...[
                  Expanded(
                    child: GestureDetector(
                      onTap: () => _tabs.animateTo(k),
                      child: Container(
                        height: 34,
                        alignment: Alignment.center,
                        decoration: BoxDecoration(
                          color: _tabs.index == k
                              ? GretaColors.accent.withValues(alpha: 0.16)
                              : Colors.transparent,
                          borderRadius: BorderRadius.circular(9),
                          border: Border.all(
                            color: _tabs.index == k
                                ? GretaColors.accent
                                : GretaColors.border,
                          ),
                        ),
                        child: Text(
                          _labels[vis[k]],
                          style: TextStyle(
                            fontSize: 12.5,
                            fontWeight: _tabs.index == k
                                ? FontWeight.w700
                                : FontWeight.w500,
                            color: _tabs.index == k
                                ? GretaColors.accent
                                : GretaColors.textDim,
                          ),
                        ),
                      ),
                    ),
                  ),
                  if (k < vis.length - 1) const SizedBox(width: 6),
                ],
              ],
            ),
          ),
        ),
      ),
      // WebView на ВСЮ доступную высоту: график крупный, интерактивный.
      body: TabBarView(
        controller: _tabs,
        physics: const BouncingScrollPhysics(),
        children: [
          for (final idx in vis)
            _EmbedPage(
              key: ValueKey('${_names[idx]}-${widget.symbol}'),
              url: embedUrl(_names[idx], widget.symbol),
              symbol: widget.symbol,
              kind: _names[idx],
              reload: _reload,
            ),
        ],
      ),
    );
  }
}

/// Одна embed-страница в WebView.
///
/// WebView НЕ пересоздаётся при смене вкладки (ключ стабилен по типу
/// и символу) — иначе терялись бы зум и позиция. Перезагрузка для
/// автообновления идёт через параметр `reload`.
class _EmbedPage extends StatefulWidget {
  final String url;
  final String symbol;
  final String kind;
  final int reload;

  const _EmbedPage({
    super.key,
    required this.url,
    required this.symbol,
    required this.kind,
    required this.reload,
  });

  @override
  State<_EmbedPage> createState() => _EmbedPageState();
}

class _EmbedPageState extends State<_EmbedPage> {
  bool _first = true;

  @override
  void initState() {
    super.initState();
    Timer(const Duration(milliseconds: 1200), () {
      if (mounted) setState(() => _first = false);
    });
  }

  @override
  Widget build(BuildContext context) {
    return Stack(
      children: [
        Positioned.fill(
          child: SiteView(
            url: widget.url,
            symbol: widget.symbol,
            kind: widget.kind,
            reload: widget.reload,
          ),
        ),
        if (_first)
          Positioned.fill(
            child: Container(
              color: GretaColors.bg,
              child: Center(
                child: Column(
                  mainAxisSize: MainAxisSize.min,
                  children: const [
                    SizedBox(
                      width: 28,
                      height: 28,
                      child: CircularProgressIndicator(
                          strokeWidth: 2.5, color: GretaColors.accent),
                    ),
                    SizedBox(height: 12),
                    Text('Загружаю данные с сайта…',
                        style: TextStyle(
                            color: GretaColors.textDim, fontSize: 11.5)),
                  ],
                ),
              ),
            ),
          ),
      ],
    );
  }
}

/// Мигающая точка «живых данных».
class _LiveDot extends StatefulWidget {
  const _LiveDot({super.key});

  @override
  State<_LiveDot> createState() => _LiveDotState();
}

class _LiveDotState extends State<_LiveDot>
    with SingleTickerProviderStateMixin {
  late AnimationController _c;

  @override
  void initState() {
    super.initState();
    _c = AnimationController(
        vsync: this, duration: const Duration(milliseconds: 900))
      ..forward();
  }

  @override
  void dispose() {
    _c.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    return FadeTransition(
      opacity: Tween(begin: 1.0, end: 0.15).animate(_c),
      child: Container(
        width: 7,
        height: 7,
        margin: const EdgeInsets.only(right: 12),
        decoration: const BoxDecoration(
          color: Color(0xFF34D399),
          shape: BoxShape.circle,
          boxShadow: [
            BoxShadow(color: Color(0x6634D399), blurRadius: 6),
          ],
        ),
      ),
    );
  }
}
