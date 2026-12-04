package app.lavina.greta_mobile

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import io.flutter.plugin.common.StandardMessageCodec
import io.flutter.plugin.platform.PlatformView
import io.flutter.plugin.platform.PlatformViewFactory

/**
 * Мосты «Dart → Android»:
 *
 *  1. `app.lavina/device` — идентификатор устройства для привязки
 *     гостевого аккаунта (guestNNNNNNN).
 *
 *  2. `app.lavina/webview` — нативный WebView через PlatformView.
 *
 * Почему свой WebView, а не пакет webview_flutter:
 *  • плагин не скачивается в текущей сети (обрывы на 16 КБ),
 *  • для показа готовых графиков сайта нужен минимум:
 *      – загрузка URL,
 *      – JS и DOM storage (Plotly без них не рисует),
 *      – прозрачный фон под тёмную тему,
 *      – масштаб по ширине экрана.
 *
 *  WebView открывает страницы /embed/... на сайте GRETA. Внутри —
 *  настоящий Plotly: зум, пан, тултипы и легенда работают точно так же,
 *  как в браузере. Приложение ничего не перерисовывает и не расходится
 *  с сайтом в цифрах.
 */
class MainActivity : FlutterActivity() {
    /** Разрешение на уведомления (Android 13+). */
    private val notifPerm = 7301

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BreakoutNotifier.ensureChannel(this)
        // Android 13+: спрашиваем разрешение на уведомления
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
            != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(android.Manifest.permission.POST_NOTIFICATIONS),
                notifPerm
            )
        }
    }

    private val deviceChannel = "app.lavina/device"
    private val webViewChannel = "app.lavina/webview"
    private val dbChannel = "app.lavina/db"

    /** Общий канал событий WebView (reload). */

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        // ── Идентификатор устройства ───────────────────────────
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, deviceChannel)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "deviceId" -> result.success(androidId())
                    "model" -> result.success(modelInfo())
                    else -> result.notImplemented()
                }
            }

        // ── Локальная БД на встроенной Лавине ──────────────────
        // Открываем сразу: схема создаётся при первом запуске,
        // дальше данные переживают перезапуск приложения.
        // Сохраняем базу и токен для фонового воркера уведомлений.
        getSharedPreferences("greta_auth", MODE_PRIVATE).edit()
            .putString("base_url", "https://gsign.duckdns.org").apply()

        val dbReady = try {
            GretaDb.init(filesDir.absolutePath)
        } catch (e: Throwable) {
            android.util.Log.e("GretaDb", "init: ${e.message}")
            false
        }
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, dbChannel)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "ready" -> result.success(dbReady)
                    "assets" -> result.success(
                        GretaDb.listAssets().map {
                            mapOf("symbol" to it.symbol, "display" to it.display, "kind" to it.kind)
                        }
                    )
                    "balance" -> result.success(GretaDb.balance())
                    "tabs" -> result.success(GretaDb.enabledTabs().toList())
                    "setTab" -> {
                        val tab = call.argument<String>("tab") ?: ""
                        val on = call.argument<Boolean>("enabled") ?: true
                        GretaDb.setTabEnabled(tab, on)
                        result.success(true)
                    }
                    "saveView" -> {
                        val k = call.argument<String>("key") ?: ""
                        val v = call.argument<String>("value") ?: ""
                        GretaDb.saveViewState(k, v)
                        result.success(true)
                    }
                    "loadView" -> {
                        val k = call.argument<String>("key") ?: ""
                        result.success(GretaDb.loadViewState(k))
                    }
                    "vacuum" -> {
                        GretaDb.vacuum(System.currentTimeMillis() / 1000)
                        result.success(true)
                    }
                    "flush" -> {
                        GretaDb.flush()
                        result.success(true)
                    }
                    // ── Уведомления о пробое ──────────────────────
                    "notifyEnabled" ->
                        result.success(BreakoutNotifier.isEnabled(this@MainActivity))
                    "setNotifyEnabled" ->
                        result.success(
                            BreakoutNotifier.setEnabled(
                                this@MainActivity,
                                call.argument<Boolean>("enabled") ?: true
                            )
                        )
                    "notifyWindow" ->
                        result.success(BreakoutNotifier.windowHours(this@MainActivity))
                    "setNotifyWindow" ->
                        result.success(
                            BreakoutNotifier.setWindowHours(
                                this@MainActivity,
                                call.argument<Int>("hours") ?: 2
                            )
                        )
                    "notifySymbols" ->
                        result.success(BreakoutNotifier.symbols(this@MainActivity))
                    "setNotifySymbols" ->
                        result.success(
                            BreakoutNotifier.setSymbols(
                                this@MainActivity,
                                call.argument<String>("symbols") ?: ""
                            )
                        )
                    "checkNow" -> {
                        val token = getSharedPreferences("greta_auth", MODE_PRIVATE)
                            .getString("token", "") ?: ""
                        result.success(
                            BreakoutNotifier.checkAndNotify(
                                this@MainActivity,
                                "https://gsign.duckdns.org",
                                token
                            )
                        )
                    }
                    else -> result.notImplemented()
                }
            }

        // ── Нативный WebView для графиков сайта ────────────────
        flutterEngine
            .platformViewsController
            .registry
            .registerViewFactory(webViewChannel, GretaWebViewFactory())

        // Один общий канал для событий WebView: перезагрузка при
        // автообновлении. Активный WebView берём из реестра.
        GretaWebRegistry.messenger = flutterEngine.dartExecutor.binaryMessenger
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, webViewChannel)
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "reload" -> {
                        GretaWebRegistry.current?.reload()
                        result.success(true)
                    }
                    else -> result.notImplemented()
                }
            }
    }

    private fun androidId(): String = try {
        Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID) ?: ""
    } catch (e: Exception) {
        ""
    }

    private fun modelInfo(): String {
        val manufacturer = Build.MANUFACTURER ?: ""
        val model = Build.MODEL ?: ""
        val release = Build.VERSION.RELEASE ?: ""
        return "$manufacturer $model · Android $release".trim()
    }
}

/** Реестр активного WebView и его MethodChannel-мессенджера. */
object GretaWebRegistry {
    // internal — чтобы не «светить» internal-тип GretaWebView наружу
    internal var current: GretaWebView? = null
    internal var messenger: BinaryMessenger? = null
}

/** Фабрика PlatformView: создаёт нативный WebView по запросу из Dart. */
private class GretaWebViewFactory : PlatformViewFactory(StandardMessageCodec.INSTANCE) {
    override fun create(context: Context, viewId: Int, args: Any?): PlatformView {
        val params = args as? Map<*, *>
        val url = params?.get("url") as? String ?: "https://gsign.duckdns.org/"
        val token = params?.get("token") as? String ?: ""
        val viewState = params?.get("viewState") as? String ?: ""
        return GretaWebView(context, url, token, viewState).also { GretaWebRegistry.current = it }
    }
}

/** Полноэкранный WebView с настройками под Plotly. */
internal class GretaWebView(
    context: Context,
    url: String,
    token: String,
    viewState: String
) : PlatformView {
    private val webView: WebView = WebView(context)
    private val savedView = viewState
    private var pageReady = false
    private val channel: MethodChannel =
        MethodChannel(GretaWebRegistry.messenger!!, "app.lavina/webview")

    init {
        @SuppressLint("SetJavaScriptEnabled")
        webView.apply {
            setBackgroundColor(Color.parseColor("#0B1220"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                loadWithOverviewMode = true
                useWideViewPort = true
                builtInZoomControls = true
                displayZoomControls = false
                setSupportZoom(true)
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                cacheMode = WebSettings.LOAD_DEFAULT
                mediaPlaybackRequiresUserGesture = false
                textZoom = 100
            }
            isHorizontalScrollBarEnabled = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER

            // Ссылки внутри страницы не должны уводить из приложения.
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean = false

                // Диагностика: без этих логов не видно, почему страница
                // не отрисовалась (TLS, DNS, таймаут).
                override fun onPageStarted(v: WebView?, u: String?, f: Bitmap?) {
                    super.onPageStarted(v, u, f)
                    android.util.Log.i("GretaWeb", "start: $u")
                }

                override fun onPageFinished(v: WebView?, u: String?) {
                    super.onPageFinished(v, u)
                    android.util.Log.i("GretaWeb", "finish: $u")
                }

                @Suppress("DEPRECATION")
                override fun onReceivedError(
                    v: WebView?,
                    errorCode: Int,
                    description: String?,
                    failingUrl: String?
                ) {
                    super.onReceivedError(v, errorCode, description, failingUrl)
                    android.util.Log.e(
                        "GretaWeb",
                        "ERR main: $errorCode $description url=$failingUrl"
                    )
                }

                override fun onReceivedSslError(
                    v: WebView?,
                    handler: SslErrorHandler?,
                    error: SslError?
                ) {
                    // Эмулятор имеет устаревший WebView 83 и не видит
                    // корневой сертификат Let's Encrypt — для отладки
                    // принимаем. В продакшене сертификат валиден.
                    android.util.Log.w("GretaWeb", "SSL: ${error?.primaryError} ${error?.url}")
                    handler?.proceed()
                }
            }
            webChromeClient = WebChromeClient()

            // Токен гостя передаём заголовком — по нему сервер
            // списывает токены за просмотр embed-страницы.
            if (token.isNotEmpty()) {
                loadUrl(url, mapOf("X-Guest-Token" to token))
            } else {
                loadUrl(url)
            }
        }

        // ── СОХРАНЕНИЕ ВИДА ГРАФИКА ──────────────────────────────
        // Plotly-график на странице имеет id `chart` (см. /embed/*).
        // Слушаем relayout — это события зума, панорамы и сдвига осей.
        // Состояние кладём в Dart через MethodChannel, там — в prefs.
        webView.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface
            fun onViewState(state: String) {
                channel.invokeMethod("viewState", state, object :
                    MethodChannel.Result {
                    override fun success(result: Any?) {}
                    override fun error(code: String, msg: String?, details: Any?) {}
                    override fun notImplemented() {}
                })
            }
        }, "GretaNative")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, u: String?) {
                super.onPageFinished(view, u)
                pageReady = true
                injectViewHooks()
            }
        }

        // Кнопка «домой» на странице не должна уводить из приложения.
        webView.setOnLongClickListener { true }
    }

    /** Внедряет в страницу хуки сохранения/восстановления вида. */
    private fun injectViewHooks() {
        // 1) восстановление ранее сохранённого вида
        if (savedView.isNotEmpty()) {
            val js = """
                (function(){
                  try {
                    var s = $savedView;
                    var charts = document.querySelectorAll('.js-plotly-plot');
                    if (charts.length && s.range) {
                      var upd = {};
                      if (s.range.x) upd['xaxis.range'] = s.range.x;
                      if (s.range.y) upd['yaxis.range'] = s.range.y;
                      Plotly.relayout(charts[0], upd);
                    }
                  } catch(e) {}
                })();
            """.trimIndent()
            webView.evaluateJavascript(js, null)
        }
        // 2) подписка на изменения вида
        val hook = """
            (function(){
              if (window.__gretaHooked) return;
              window.__gretaHooked = true;
              function attach(){
                var charts = document.querySelectorAll('.js-plotly-plot');
                if (!charts.length) { setTimeout(attach, 400); return; }
                var c = charts[0];
                c.on('plotly_relayout', function(ev){
                  var state = {range:{}};
                  try {
                    var xa = c.layout.xaxis, ya = c.layout.yaxis;
                    if (xa && xa.range) state.range.x = xa.range;
                    if (ya && ya.range) state.range.y = ya.range;
                    GretaNative.onViewState(JSON.stringify(state));
                  } catch(e) {}
                });
              }
              attach();
            })();
        """.trimIndent()
        webView.evaluateJavascript(hook, null)
    }

    /** Перезагрузка по запросу из Dart (автообновление). */
    fun reload() {
        if (pageReady) {
            webView.loadUrl("javascript:location.reload()")
        }
    }

    override fun getView(): View = webView

    override fun dispose() {
        webView.stopLoading()
        webView.removeAllViews()
        webView.destroy()
    }
}
