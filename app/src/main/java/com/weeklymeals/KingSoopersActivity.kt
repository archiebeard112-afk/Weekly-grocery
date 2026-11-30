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
import androidx.compose.material3.TextButton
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
    /** Their page is asking you to sign in (e.g. "Sign In To Clip"). */
    private val signedOut = mutableStateOf(false)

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
                    if (signedOut.value) {
                        Row(
                            Modifier.fillMaxWidth().background(Look.Card).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Can't sign in here? You may already be signed in on Chrome.",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = {
                                KingSoopers.rememberChrome(this@KingSoopersActivity)
                                openInChrome(web?.url ?: page.url)
                            }) { Text("Use Chrome", color = Look.Lime, fontWeight = FontWeight.Bold) }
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
            // Their sign-in can open a pop-up window: show it in this same view.
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            // Look like ordinary Chrome on this phone: their sign-in turns away browsers marked as an in-app WebView.
            userAgentString = KingSoopers.chromeUserAgent(userAgentString)
        }
        w.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface
            fun signedOut(yes: Boolean) { runOnUiThread { signedOut.value = yes } }
        }, "ThymeTable")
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
                if (KingSoopers.isSignInPage(url)) signedOut.value = true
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
    private const val TRY_BUILT_IN = "try_built_in"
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

    /** Drops the "; wv" WebView marker (and the old "Version/4.0" token) from the WebView's user agent. */
    fun chromeUserAgent(ua: String): String =
        ua.replace("; wv)", ")").replace(Regex("""Version/\d+(\.\d+)* """), "")

    fun isSignInPage(url: String?): Boolean {
        val u = url.orEmpty().lowercase()
        return "/signin" in u || "/sign-in" in u || "login." in u
    }

    /** You chose Chrome (where you're already signed in): keep using it for these pages. */
    fun rememberChrome(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(TRY_BUILT_IN).apply()
    }

    /** Opt back in to the restyled built-in view (King Soopers often refuses sign-in there). */
    fun forgetChrome(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(TRY_BUILT_IN, true).remove(BLOCKED_UNTIL).apply()
    }

    /**
     * Chrome by default: King Soopers won't let you sign in inside an app's own browser, and
     * Chrome already has you signed in. The built-in view is used only if you opt back in
     * (and isn't blocked right now).
     */
    fun useChrome(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return !p.getBoolean(TRY_BUILT_IN, false) || p.getLong(BLOCKED_UNTIL, 0L) > System.currentTimeMillis()
    }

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
        header, [role="banner"], footer, [role="contentinfo"],
        [class*="KrogerHeader" i], [class*="SiteHeader" i], [class*="GlobalHeader" i], [id*="header-root" i],
        [class*="Carousel" i], [data-testid*="carousel" i], [data-qa*="carousel" i],
        [class*="Recommendation" i], [data-testid*="recommend" i], [data-qa*="recommend" i],
        [class*="AdSlot" i], [id*="ad-slot" i], [data-testid*="ad-slot" i], iframe[title*="advert" i],
        [class*="SmartBanner" i], [class*="AppBanner" i], [id*="survey" i], [class*="Survey" i],
        [class*="ScrollToTop" i], [aria-label*="back to top" i], [aria-label*="scroll to top" i],
        .thyme-hide
          { display: none !important; }
        html, body, button, input, select, textarea
          { font-family: Roboto, system-ui, -apple-system, sans-serif !important; }
        button, .kds-Button, a.kds-Button
          { border-radius: 999px !important; min-height: 44px; }
        input, select, textarea { border-radius: 12px !important; }
        [class*="Card" i] { border-radius: 16px !important; }
        body { padding-top: 0 !important; }
    """.trimIndent()

    // The style sheet, plus two jobs the style sheet can't do by name:
    // hide the site's top bar (the bar holding the cart link and the logo, at the top of the page),
    // and on the coupons page the store bar ("Pickup at …"); then tell the app whether
    // the page is asking you to sign in.
    private val js = """
        (function () {
          var id = 'thyme-table-style';
          var css = ${org.json.JSONObject.quote(css)};
          var coupons = location.pathname.indexOf('/savings') === 0;
          function topBar(el) {
            var best = null;
            for (var n = el; n && n !== document.body; n = n.parentElement) {
              var r = n.getBoundingClientRect();
              if (r.top + window.scrollY > 40 || r.height > 260) break;
              if (r.width >= window.innerWidth * 0.9) best = n;
            }
            return best;
          }
          function tidy() {
            if (!document.getElementById(id)) {
              var s = document.createElement('style');
              s.id = id; s.textContent = css;
              (document.head || document.documentElement).appendChild(s);
            }
            var cart = document.querySelector('a[href$="/cart"], a[href*="/cart?"], a[aria-label*="cart" i]');
            var bar = cart && topBar(cart);
            if (bar) bar.classList.add('thyme-hide');
            if (coupons) {
              var btns = document.querySelectorAll('button, a');
              for (var i = 0; i < btns.length; i++) {
                var t = (btns[i].innerText || '').trim();
                if (/^(Pickup at|Delivery to|In-Store at|Shop In-Store)/i.test(t)) {
                  var b = btns[i];
                  for (var n = b; n && n !== document.body; n = n.parentElement) {
                    var r = n.getBoundingClientRect();
                    if (r.height > 180) break;
                    if (r.width >= window.innerWidth * 0.9) { n.classList.add('thyme-hide'); break; }
                  }
                }
              }
            }
            if (window.ThymeTable) {
              var txt = document.body ? document.body.innerText : '';
              window.ThymeTable.signedOut(/Sign In To Clip|Sign in to clip|Sign In to Check ?out/.test(txt));
            }
          }
          tidy();
          if (!window.__thymeTimer) window.__thymeTimer = setInterval(tidy, 1200);
        })();
    """.trimIndent()

    fun apply(view: WebView) {
        view.evaluateJavascript(js, null)
    }
}
