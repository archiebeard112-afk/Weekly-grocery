package com.weeklymeals

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature

/**
 * King Soopers' own website (cart and checkout, or digital coupons) shown inside the app with
 * Thyme Table's bar on top and the page darkened and trimmed to fit (see [KingSoopersStyle]).
 * The sign-in is kept in the app's own cookies, so you sign in once.
 *
 * If King Soopers blocks the built-in browser, the same page opens in a Chrome panel instead
 * (which uses your Chrome sign-in), and the app keeps using Chrome for a week before trying again.
 */
class KingSoopersActivity : ComponentActivity() {

    private var web: WebView? = null
    private var fellBack = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = KsPage.from(intent.getStringExtra(EXTRA_PAGE))
        if (KingSoopers.useChrome(this)) {
            openInChrome(page.url)
            return
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val w = web
                if (w != null && w.canGoBack()) w.goBack() else finish()
            }
        })

        setContent {
            WeeklyTheme {
                var progress by remember { mutableStateOf(0) }
                var menu by remember { mutableStateOf(false) }
                Column(Modifier.fillMaxSize().background(Look.Ink).systemBarsPadding()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { finish() }, modifier = Modifier.size(44.dp)) {
                            Icon(Icons.Filled.ArrowBack, "Back to Thyme Table", tint = MaterialTheme.colorScheme.onSurface)
                        }
                        Text(
                            page.title,
                            style = MaterialTheme.typography.titleLarge.copy(fontFamily = Look.Display),
                            fontWeight = FontWeight.ExtraBold, color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(Icons.Filled.Lock, null, tint = Look.Muted, modifier = Modifier.size(12.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("King Soopers", style = MaterialTheme.typography.labelMedium, color = Look.Muted)
                        Box {
                            IconButton(onClick = { menu = true }, modifier = Modifier.size(44.dp)) {
                                Icon(Icons.Filled.MoreVert, "More", tint = MaterialTheme.colorScheme.onSurface)
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Reload") }, onClick = { web?.reload(); menu = false })
                                DropdownMenuItem(
                                    text = { Text("Open in Chrome") },
                                    onClick = { menu = false; openInChrome(web?.url ?: page.url) },
                                )
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(2.dp)) {
                        if (progress in 1..99) {
                            LinearProgressIndicator(
                                progress = { progress / 100f }, modifier = Modifier.fillMaxSize(),
                                color = Look.Lime, trackColor = Look.Ink,
                            )
                        }
                    }
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx -> makeWebView(ctx, page) { progress = it } },
                    )
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun makeWebView(ctx: Context, page: KsPage, onProgress: (Int) -> Unit): WebView {
        val w = WebView(ctx)
        web = w
        w.setBackgroundColor(android.graphics.Color.rgb(0x0F, 0x11, 0x0F))
        w.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            mediaPlaybackRequiresUserGesture = true
        }
        // Darken their page the way the phone's dark mode would (this activity's theme is dark).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(w.settings, true)
        }
        // Stay signed in: keep King Soopers' cookies between visits.
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(w, true)
        }
        w.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) = onProgress(newProgress)
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val scheme = uri.scheme.orEmpty()
                if (scheme == "http" || scheme == "https") return false
                // tel:, mailto:, intent: and the like go to the phone's apps.
                try { startActivity(Intent(Intent.ACTION_VIEW, uri)) } catch (_: Exception) {}
                return true
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                KingSoopersStyle.apply(view)
                if (KingSoopers.isOrderConfirmation(url)) ordered()
            }

            override fun onPageCommitVisible(view: WebView, url: String) = KingSoopersStyle.apply(view)

            override fun onPageFinished(view: WebView, url: String) {
                KingSoopersStyle.apply(view)
                if (KingSoopers.looksBlocked(view.title)) blocked(url)
            }

            // Their site changes pages without a full load; keep the restyle and watch for the order confirmation.
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                KingSoopersStyle.apply(view)
                if (KingSoopers.isOrderConfirmation(url)) ordered()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                if (request.isForMainFrame && errorResponse.statusCode in setOf(401, 403, 429)) blocked(request.url.toString())
            }
        }
        w.loadUrl(page.url)
        return w
    }

    /** The order went through: tell the receipt, which marks it ordered. */
    private fun ordered() {
        setResult(RESULT_ORDERED)
    }

    /** King Soopers refused the built-in browser: use the Chrome panel instead, and keep doing so for a week. */
    private fun blocked(url: String) {
        if (fellBack) return
        KingSoopers.rememberBlocked(this)
        openInChrome(url)
    }

    private fun openInChrome(url: String) {
        fellBack = true
        KingSoopers.openChromePanel(this, url)
        if (!isFinishing) {
            setResult(RESULT_CHROME)
            finish()
        }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onDestroy() {
        web?.destroy()
        web = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PAGE = "page"
        /** The order confirmation page showed. */
        const val RESULT_ORDERED = Activity.RESULT_FIRST_USER + 1
        /** Handed off to the Chrome panel (we can't see what happens there). */
        const val RESULT_CHROME = Activity.RESULT_FIRST_USER + 2
    }
}

/** Which King Soopers page to open. */
enum class KsPage(val url: String, val title: String) {
    Checkout(KING_SOOPERS_CART, "Checkout"),
    Coupons("https://www.kingsoopers.com/savings/cl/coupons/", "Coupons");

    companion object {
        fun from(name: String?) = entries.firstOrNull { it.name == name } ?: Checkout
    }
}

/** How the checkout panel was closed, for the receipt's "Did you place the order?" question. */
enum class KsOutcome { Ordered, Closed }

/** Opens a King Soopers page in the app and reports back how it ended. */
class OpenKingSoopers : ActivityResultContract<KsPage, KsOutcome>() {
    override fun createIntent(context: Context, input: KsPage) =
        Intent(context, KingSoopersActivity::class.java).putExtra(KingSoopersActivity.EXTRA_PAGE, input.name)

    override fun parseResult(resultCode: Int, intent: Intent?) =
        if (resultCode == KingSoopersActivity.RESULT_ORDERED) KsOutcome.Ordered else KsOutcome.Closed
}

object KingSoopers {
    private const val PREFS = "king_soopers_browser"
    private const val BLOCKED_UNTIL = "blocked_until"
    private const val WEEK = 7L * 24 * 60 * 60 * 1000

    /** Their bot check answers with a bare "Access Denied" page. */
    fun looksBlocked(title: String?): Boolean {
        val t = title.orEmpty().lowercase()
        return "access denied" in t || "request blocked" in t || "pardon our interruption" in t
    }

    /** The page you land on after Place order. */
    fun isOrderConfirmation(url: String?): Boolean {
        val path = runCatching { Uri.parse(url).path.orEmpty().lowercase() }.getOrDefault("")
        return "order-confirmation" in path || ("checkout" in path && "confirmation" in path)
    }

    fun useChrome(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(BLOCKED_UNTIL, 0L) > System.currentTimeMillis()

    fun rememberBlocked(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(BLOCKED_UNTIL, System.currentTimeMillis() + WEEK).apply()
    }

    /** The Chrome panel, in Thyme Table's dark colors. Falls back to any browser if there's no Custom Tabs browser. */
    fun openChromePanel(ctx: Context, url: String) {
        val dark = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(android.graphics.Color.rgb(0x0F, 0x11, 0x0F))
            .setNavigationBarColor(android.graphics.Color.rgb(0x0F, 0x11, 0x0F))
            .build()
        val tab = CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(dark)
            .setColorScheme(CustomTabsIntent.COLOR_SCHEME_DARK)
            .setShowTitle(true)
            .build()
        try {
            tab.launchUrl(ctx, Uri.parse(url))
        } catch (_: Exception) {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {}
        }
    }
}

/**
 * Trims King Soopers' page to the task at hand: their site header, footer, ads and
 * "you might also like" rows are hidden, text uses the phone's font like the rest of the app,
 * and buttons get the app's rounded, finger-sized shape. Best effort: if their site changes,
 * the page still works, it just looks more like their normal site.
 */
object KingSoopersStyle {
    private val css = """
        [role="banner"], header.kds-Header, footer, [role="contentinfo"],
        [class*="Carousel" i], [data-testid*="carousel" i], [data-qa*="carousel" i],
        [class*="Recommendation" i], [data-testid*="recommend" i], [data-qa*="recommend" i],
        [class*="AdSlot" i], [id*="ad-slot" i], [data-testid*="ad-slot" i], iframe[title*="advert" i],
        [class*="SmartBanner" i], [class*="AppBanner" i], [id*="survey" i], [class*="Survey" i]
          { display: none !important; }
        html, body, button, input, select, textarea
          { font-family: Roboto, system-ui, -apple-system, sans-serif !important; }
        button, .kds-Button, a.kds-Button
          { border-radius: 999px !important; min-height: 44px; }
        input, select, textarea { border-radius: 12px !important; }
        [class*="Card" i] { border-radius: 16px !important; }
    """.trimIndent()

    private val js = """
        (function () {
          var id = 'thyme-table-style';
          var css = ${org.json.JSONObject.quote(css)};
          function add() {
            if (document.getElementById(id)) return;
            var s = document.createElement('style');
            s.id = id; s.textContent = css;
            (document.head || document.documentElement).appendChild(s);
          }
          add();
          if (!window.__thymeObs && document.documentElement) {
            window.__thymeObs = new MutationObserver(add);
            window.__thymeObs.observe(document.documentElement, { childList: true, subtree: false });
          }
        })();
    """.trimIndent()

    fun apply(view: WebView) {
        view.evaluateJavascript(js, null)
    }
}
