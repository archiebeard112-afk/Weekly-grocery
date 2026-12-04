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
    /** What their page reported, for "Send details to Claude". */
    private val consoleLog = ArrayDeque<String>()
    private val loadErrors = ArrayDeque<String>()
    private var desktop by mutableStateOf(false)
    /** Show King Soopers' page as they built it (no tidy-up), for when the tidy-up hides something you need. */
    private var plain by mutableStateOf(false)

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
                                    text = { Text(if (desktop) "Phone sign-in" else "Try desktop sign-in") },
                                    onClick = { menu = false; toggleDesktop() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Send details to Claude") },
                                    onClick = { menu = false; copyDetails() },
                                )
                                DropdownMenuItem(
                                    text = { Text("Open in Chrome this time") },
                                    onClick = { menu = false; openInChrome(web?.url ?: page.url) },
                                )
                                DropdownMenuItem(
                                    text = { Text("Always open in Chrome") },
                                    onClick = {
                                        menu = false
                                        KingSoopers.setChrome(this@KingSoopersActivity, true)
                                        openInChrome(web?.url ?: page.url)
                                    },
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
                                KingSoopers.setChrome(this@KingSoopersActivity, true)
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
        // Don't tell King Soopers' servers this is an app (the X-Requested-With header): some payment and
        // bot checks refuse requests that carry it.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            WebSettingsCompat.setRequestedWithHeaderOriginAllowList(w.settings, emptySet())
        }
        // Note every failed background request (in every frame, including payment frames) for the details report.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            androidx.webkit.WebViewCompat.addDocumentStartJavaScript(w, KingSoopersStyle.NET_LOG, setOf("*"))
        }
        w.addJavascriptInterface(object {
            @android.webkit.JavascriptInterface
            fun signedOut(yes: Boolean) { runOnUiThread { signedOut.value = yes } }
        }, "ThymeTable")
        // Their pages are darkened the way the phone's dark mode would (this activity's theme is dark): see styleFor.
        // Stay signed in: keep King Soopers' cookies between visits.
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(w, true)
        }
        w.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) = onProgress(newProgress)

            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                if (m.message().startsWith("[net]")) note(loadErrors, m.message().take(300))
                else note(consoleLog, "${m.messageLevel()} ${KingSoopers.shortUrl(m.sourceId())}:${m.lineNumber()} ${m.message().take(240)}")
                return true
            }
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
                styleFor(view, url)
                if (KingSoopers.isOrderConfirmation(url)) ordered()
            }

            override fun onPageCommitVisible(view: WebView, url: String) = styleFor(view, url)

            override fun onPageFinished(view: WebView, url: String) {
                styleFor(view, url)
                if (KingSoopers.looksBlocked(view.title)) blocked(url)
                if (KingSoopers.isSignInPage(url)) signedOut.value = true
            }

            // Their site changes pages without a full load; keep the restyle and watch for the order confirmation.
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                styleFor(view, url)
                if (KingSoopers.isOrderConfirmation(url)) ordered()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: android.webkit.WebResourceError) {
                note(loadErrors, "${if (request.isForMainFrame) "PAGE " else ""}${error.errorCode} ${error.description} ${KingSoopers.shortUrl(request.url.toString())}")
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, errorResponse: WebResourceResponse) {
                note(loadErrors, "${if (request.isForMainFrame) "PAGE " else ""}HTTP ${errorResponse.statusCode} ${KingSoopers.shortUrl(request.url.toString())}")
                if (request.isForMainFrame && errorResponse.statusCode in setOf(401, 403, 429)) blocked(request.url.toString())
            }
        }
        w.loadUrl(page.url)
        return w
    }

    private val darkenable = WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)

    /**
     * Restyle every page except sign-in, which is left exactly as King Soopers sends it
     * (no darkening, nothing hidden) so nothing of ours can get in its way.
     */
    private fun styleFor(view: WebView, url: String) {
        val signIn = KingSoopers.isSignInPage(url)
        if (darkenable) WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.settings, !signIn)
        if (signIn) view.setBackgroundColor(android.graphics.Color.WHITE)
        else view.setBackgroundColor(android.graphics.Color.rgb(0x0F, 0x11, 0x0F))
        if (plain) view.evaluateJavascript(KingSoopersStyle.UNDO, null) else KingSoopersStyle.apply(view)
    }

    /** Desktop Chrome's look for their site, in case their phone sign-in is the part that refuses us. */
    private fun toggleDesktop() {
        val w = web ?: return
        desktop = !desktop
        w.settings.userAgentString = if (desktop) KingSoopers.DESKTOP_UA else KingSoopers.chromeUserAgent(WebSettingsDefaultUa.get(this))
        w.reload()
    }

    private fun note(list: ArrayDeque<String>, line: String) {
        runOnUiThread {
            list.addLast(line)
            while (list.size > 40) list.removeFirst()
        }
    }

    /** Copies what went wrong (no passwords or cookies) so you can paste it to Claude. */
    private fun copyDetails() {
        val w = web ?: return
        w.evaluateJavascript(KingSoopersStyle.SNAPSHOT) { snap ->
            val webViewVersion = runCatching { WebViewCompatVersion.get(this) }.getOrDefault("?")
            val report = buildString {
                appendLine("Thyme Table · King Soopers view details")
                appendLine("Page: ${KingSoopers.shortUrl(w.url)}")
                appendLine("Title: ${w.title}")
                appendLine("Desktop mode: $desktop · WebView $webViewVersion · Android ${android.os.Build.VERSION.RELEASE}")
                appendLine("User agent: ${w.settings.userAgentString}")
                appendLine("Page check: ${snap.orEmpty().trim('"').replace("\\n", "\n")}")
                appendLine("Load errors:")
                loadErrors.forEach { appendLine("  $it") }
                appendLine("Console:")
                consoleLog.forEach { appendLine("  $it") }
            }
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("King Soopers details", report))
            android.widget.Toast.makeText(this, "Copied. Paste it in your chat with Claude.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** The order went through: tell the receipt, which marks it ordered. */
    private fun ordered() {
        setResult(RESULT_ORDERED)
    }

    /** King Soopers refused the built-in browser: use the Chrome panel this time (your app/Chrome choice stays as it is). */
    private fun blocked(url: String) {
        if (fellBack) return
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
    private const val PREFER_CHROME = "prefer_chrome"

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
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val host = uri.host.orEmpty().lowercase()
        val path = uri.path.orEmpty().lowercase()
        return host.startsWith("login.") || host.startsWith("auth.") || host.startsWith("signin.") ||
            "signin" in path || "sign-in" in path || "login" in path || path.startsWith("/auth")
    }

    /** host + path only: no query string, which can carry sign-in tokens. */
    fun shortUrl(url: String?): String {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return url.orEmpty().substringBefore('?')
        return (uri.host.orEmpty() + uri.path.orEmpty()).take(120)
    }

    const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /** You chose Chrome (where you're already signed in): keep using it for these pages. */
    /** Your choice: open King Soopers in Chrome (true) or in the app's own view (false, the default). */
    fun setChrome(ctx: Context, chrome: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(PREFER_CHROME, chrome).apply()
    }

    fun useChrome(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(PREFER_CHROME, false)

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
        header:not(.thyme-keep), [role="banner"]:not(.thyme-keep), [class*="espot" i]:not(.thyme-keep),
        [id*="espot" i]:not(.thyme-keep), [data-testid*="espot" i]:not(.thyme-keep), [class*="KrogerHeader" i]:not(.thyme-keep),
        [class*="SiteHeader" i]:not(.thyme-keep), [class*="GlobalHeader" i]:not(.thyme-keep), [id*="header-root" i]:not(.thyme-keep),
        [class*="Carousel" i]:not(.thyme-keep), [data-testid*="carousel" i]:not(.thyme-keep), [data-qa*="carousel" i]:not(.thyme-keep),
        [class*="Recommendation" i]:not(.thyme-keep), [data-testid*="recommend" i]:not(.thyme-keep), [data-qa*="recommend" i]:not(.thyme-keep),
        [class*="AdSlot" i]:not(.thyme-keep), [id*="ad-slot" i]:not(.thyme-keep), [data-testid*="ad-slot" i]:not(.thyme-keep),
        iframe[title*="advert" i]:not(.thyme-keep), [class*="SmartBanner" i]:not(.thyme-keep), [class*="AppBanner" i]:not(.thyme-keep),
        [id*="survey" i]:not(.thyme-keep), [class*="Survey" i]:not(.thyme-keep), [class*="ScrollToTop" i]:not(.thyme-keep),
        [aria-label*="back to top" i]:not(.thyme-keep), [aria-label*="scroll to top" i]:not(.thyme-keep), nav[aria-label*="breadcrumb" i]:not(.thyme-keep),
        [class*="Breadcrumb" i]:not(.thyme-keep), [data-testid*="breadcrumb" i]:not(.thyme-keep), [data-qa*="breadcrumb" i]:not(.thyme-keep),
        .thyme-hide:not(.thyme-keep)
          { display: none !important; }
        html, body, button, input, select, textarea
          { font-family: Roboto, system-ui, -apple-system, sans-serif !important; }
        button, .kds-Button, a.kds-Button
          { border-radius: 999px !important; min-height: 44px; }
        input, select, textarea { border-radius: 12px !important; }
        [class*="Card" i] { border-radius: 16px !important; }
        body { padding-top: 0 !important; }
        /* Coupons as two-column tiles (Archie's pick "C"), using King Soopers' own card class names:
           picture on top, the name once (their description repeats it), end date, then a full-width Clip.
           Colors stay dark or lime text only: the phone's dark mode turns light fills (like a lime button) dark green. */
        html body .thyme-grid { display: grid !important; width: 100% !important; margin-left: 0 !important; margin-right: 0 !important; box-sizing: border-box !important; grid-template-columns: 1fr 1fr !important; gap: 10px !important;
          align-items: stretch !important; list-style: none !important; padding-left: 0 !important; padding-right: 0 !important; }
        html body .thyme-grid > * { width: auto !important; max-width: none !important; min-width: 0 !important; margin: 0 !important;
          flex: none !important; padding: 0 !important; }
        html body .CouponCardNew { height: 100% !important; border-radius: 16px !important; border: 0 !important;
          border-style: none !important; background: #1A1D1A !important; box-shadow: none !important; overflow: hidden !important; }
        html body .CouponCard-content { padding: 10px !important; margin: 0 !important; width: auto !important;
          display: flex !important; flex-direction: column !important; height: 100% !important; box-sizing: border-box !important; }
        html body .CouponCard-content > .flex-row { flex-direction: column !important; align-items: flex-start !important; gap: 8px !important; }
        html body .CouponCard-content button[data-testid^="CouponCard-image"]
          { width: 64px !important; height: 64px !important; min-height: 0 !important; padding: 0 !important;
            border-radius: 12px !important; overflow: hidden !important; background: #fff !important; }
        html body .CouponCard-content .CouponCard-image { width: 64px !important; height: 64px !important; }
        html body .CouponCard-content .CouponCard-image img { width: 56px !important; height: 56px !important; object-fit: contain !important; }
        html body .CouponCard-Info { padding: 0 !important; width: 100% !important; overflow: visible !important; }
        html body .CouponCard-Infos { margin: 0 !important; }
        html body .CouponCard-heading, html body .CouponCard-heading *
          { font-size: 14px !important; line-height: 1.3 !important; font-weight: 700 !important; margin: 0 0 4px !important;
            white-space: normal !important; overflow: visible !important; text-overflow: clip !important;
            -webkit-line-clamp: unset !important; font-family: Roboto, system-ui, sans-serif !important; }
        html body .CouponCard-heading * { vertical-align: baseline !important; position: static !important; top: auto !important; }
        html body .CouponCard-heading .thyme-cents::before { content: "."; }
        html body .CouponCard-Description { display: block !important; text-align: left !important; padding: 0 !important; margin: 0 0 4px !important;
          min-height: 0 !important; height: auto !important; background: transparent !important; border: 0 !important; }
        html body .CouponCard-Description, html body .CouponCard-Description *
          { font-size: 13px !important; line-height: 1.3 !important; font-weight: 500 !important; white-space: normal !important;
            overflow: visible !important; text-overflow: clip !important; -webkit-line-clamp: unset !important; text-decoration: none !important;
            font-family: Roboto, system-ui, sans-serif !important; }
        html body .CouponCard-Description.thyme-dupe { display: none !important; }
        html body .CouponCard-Info [class*="CouponExpiration"], html body .CouponCard-Info [class*="CouponExpiration"] ~ span
          { font-size: 12px !important; line-height: 1.3 !important; }
        html body .ButtonFeedback-empty { display: none !important; }
        html body .CouponCard-ButtonSection { height: auto !important; width: 100% !important; align-self: stretch !important; align-items: stretch !important; margin-top: auto !important; padding-top: 8px !important;
          flex-direction: column !important; gap: 6px !important; }
        html body .CouponCard-ButtonSection button { position: static !important; width: 100% !important; min-height: 40px !important;
          height: 40px !important; margin: 0 !important; padding: 0 8px !important; justify-content: center !important;
          font-size: 14px !important; border-radius: 999px !important; }
        html body [class*="CouponCard-viewQualifyingProduct"], html body [data-testid^="ShopAllItems"] { display: none !important; }
        html body .CouponActionButton { background: transparent !important; border: 2px solid #D4F25A !important; color: #D4F25A !important; font-weight: 700 !important; }
        html body .CouponActionButton * { color: #D4F25A !important; background: transparent !important; }
        html body .CouponActionButton.thyme-clipped { border-color: #4a514a !important; color: #A3A89F !important; }
        html body .CouponActionButton.thyme-clipped * { color: #A3A89F !important; }
    """.trimIndent()

    // The style sheet, plus two jobs the style sheet can't do by name:
    // hide the site's top bar (the bar holding the cart link and the logo, at the top of the page),
    // and on the coupons page the store bar ("Pickup at …"); then tell the app whether
    // the page is asking you to sign in.
    private val js = """
        (function () {
          var id = 'thyme-table-style';
          var css = ${org.json.JSONObject.quote(css)};
          var RESTYLE = false;
          var coupons = location.pathname.indexOf('/savings') === 0;
          var signIn = /(^|\.)(login|auth|signin)\./i.test(location.hostname) || /signin|sign-in|login|^\/auth/i.test(location.pathname);
          function topBar(el) {
            var best = null;
            for (var n = el; n && n !== document.body; n = n.parentElement) {
              // Never the whole page: while their page is still loading, the app's outer box is
              // small and at the top too, and hiding it left the cart page blank.
              if (isPage(n)) break;
              var r = n.getBoundingClientRect();
              if (r.top + window.scrollY > 40 || r.height > 260) break;
              if (r.width >= window.innerWidth * 0.9) best = n;
            }
            return best;
          }
          // Never hide anything holding the order's own buttons (Check Out Delivery, Continue, Place Order).
          var orderBtn = /^(Check ?Out\b|Continue(?! Shopping)|Place Order|Reserve)/i;
          function holdsOrderButton(el) {
            var bs = el.querySelectorAll('button, a, [role="button"]');
            for (var i = 0; i < bs.length; i++) if (orderBtn.test((bs[i].textContent || '').trim())) return true;
            return false;
          }
          function markKeep() {
            var bs = document.querySelectorAll('button, a, [role="button"]');
            for (var i = 0; i < bs.length; i++) {
              if (!orderBtn.test((bs[i].textContent || '').trim())) continue;
              for (var n = bs[i]; n && n !== document.body; n = n.parentElement) {
                if (!n.classList.contains('thyme-keep')) n.classList.add('thyme-keep');
                n.classList.remove('thyme-hide');
              }
            }
          }
          function hideEl(el) {
            if (el && !holdsOrderButton(el)) el.classList.add('thyme-hide');
          }
          function isPage(n) {
            return n.parentElement === document.body || n.tagName === 'MAIN' ||
              !!n.querySelector('main, [role="main"], h1') || /^(root|app|__next|content)$/i.test(n.id || '');
          }
          // Their sign-in form was on the page but not showing: force it (and its boxes) to draw,
          // readable dark text on white, and move anything covering it out of the way.
          var signInCss = ':root{color-scheme:only light !important}' +
            'html,body{height:auto !important;min-height:100% !important;max-height:none !important;overflow:visible !important}' +
            'body{background:#fff !important;color:#111 !important}' +
            'input,select,textarea,label,button{opacity:1 !important;visibility:visible !important}' +
            'input[type=text],input[type=email],input[type=password],input[type=tel]{color:#111 !important;background:#fff !important;border:1px solid #767676 !important;min-height:44px}';
          function showSignInForm() {
            if (!document.getElementById('thyme-signin')) {
              var st = document.createElement('style');
              st.id = 'thyme-signin'; st.textContent = signInCss;
              (document.head || document.documentElement).appendChild(st);
            }
            var pw = document.querySelector('input[type=password]');
            for (var n = pw; n; n = n.parentElement) {
              var cs = getComputedStyle(n);
              // The page squashed itself to ~100px tall and clipped the form: let every box around it grow.
              if (cs.overflow !== 'visible' || cs.overflowY !== 'visible') n.style.setProperty('overflow', 'visible', 'important');
              if (cs.maxHeight !== 'none') n.style.setProperty('max-height', 'none', 'important');
              if (n !== pw && n.getBoundingClientRect().height < 200) n.style.setProperty('height', 'auto', 'important');
              if (cs.clipPath && cs.clipPath !== 'none') n.style.setProperty('clip-path', 'none', 'important');
              if (cs.position === 'fixed' || cs.position === 'absolute') { if (n !== pw && n.getBoundingClientRect().height < 200) n.style.setProperty('position', 'static', 'important'); }
              if (parseFloat(cs.opacity) < 0.99) n.style.setProperty('opacity', '1', 'important');
              if (cs.visibility === 'hidden') n.style.setProperty('visibility', 'visible', 'important');
              if (cs.transform && cs.transform !== 'none') n.style.setProperty('transform', 'none', 'important');
            }
            if (pw) {
              var r = pw.getBoundingClientRect();
              var top = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
              if (top && top !== pw && !pw.contains(top) && !top.contains(pw)) {
                top.style.setProperty('pointer-events', 'none', 'important');
                top.style.setProperty('opacity', '0', 'important');
              }
            }
          }
          function tidy() {
            signIn = /(^|\.)(login|auth|signin)\./i.test(location.hostname) || /signin|sign-in|login|^\/auth/i.test(location.pathname);
            if (signIn) {
              var old = document.getElementById(id);
              if (old) old.remove();
              var hidden = document.querySelectorAll('.thyme-hide');
              for (var k = 0; k < hidden.length; k++) hidden[k].classList.remove('thyme-hide');
              showSignInForm();
              if (window.ThymeTable) window.ThymeTable.signedOut(true);
              return;
            }
            // Archie's choice (2026-11-30): King Soopers' own mobile page, just in dark mode. The tidy-up below
            // (hidden banners, coupon tiles) stays here switched off, in case we want parts of it back.
            if (!RESTYLE) {
              var leftover = document.getElementById(id); if (leftover) leftover.remove();
              if (window.ThymeTable) {
                var t0 = document.body ? document.body.innerText : '';
                window.ThymeTable.signedOut(/Sign In To Clip|Sign in to clip|Sign In to Check ?out/.test(t0));
              }
              return;
            }
            if (!document.getElementById(id)) {
              var s = document.createElement('style');
              s.id = id; s.textContent = css;
              (document.head || document.documentElement).appendChild(s);
            }
            var cart = document.querySelector('a[href$="/cart"], a[href*="/cart?"], a[aria-label*="cart" i]');
            // Undo any hide that has since grown into the page itself.
            var hid = document.querySelectorAll('.thyme-hide');
            for (var z = 0; z < hid.length; z++) if (isPage(hid[z])) hid[z].classList.remove('thyme-hide');
            var bar = cart && topBar(cart);
            if (bar) hideEl(bar);
            if (coupons) {
              var btns = document.querySelectorAll('button, a');
              for (var i = 0; i < btns.length; i++) {
                var t = (btns[i].innerText || '').trim();
                if (/^(Pickup at|Delivery to|In-Store at|Shop In-Store)/i.test(t)) {
                  var b = btns[i];
                  for (var n = b; n && n !== document.body; n = n.parentElement) {
                    var r = n.getBoundingClientRect();
                    if (r.height > 180) break;
                    if (r.width >= window.innerWidth * 0.9) { hideEl(n); break; }
                  }
                }
              }
              // Coupon cards: compact, readable text (titles wrap instead of being cut off with "…").
              var clips = document.querySelectorAll('button, a');
              for (var c = 0; c < clips.length; c++) {
                if (!/^(Clip|Unclip|Sign In To Clip|Clipped)$/i.test((clips[c].innerText || '').trim())) continue;
                for (var k2 = clips[c].parentElement, d = 0; k2 && k2 !== document.body && d < 8; k2 = k2.parentElement, d++) {
                  if (k2.querySelector('img') && k2.getBoundingClientRect().height < 1100) {
                    if (!k2.classList.contains('thyme-coupon')) {
                      k2.classList.add('thyme-coupon');
                      var t2 = k2.querySelector('h1, h2, h3, h4, [class*="title" i], [class*="Title"]');
                      if (t2) t2.classList.add('thyme-title');
                    }
                    // Their deal cards put the price in the heading and the product name in the description;
                    // other cards repeat the heading there. Show the description only when it adds the name,
                    // and mark the cents so "$4 99" reads "$4.99".
                    var cardBox = k2.closest('.CouponCardNew') || k2;
                    var hd = cardBox.querySelector('.CouponCard-heading');
                    var ds = cardBox.querySelector('.CouponCard-Description');
                    if (hd && ds) {
                      var norm = function (x) { return (x || '').replace(/\s+/g, ' ').trim().toLowerCase(); };
                      var ht2 = norm(hd.textContent), dt2 = norm(ds.textContent);
                      ds.classList.toggle('thyme-dupe', !dt2 || ht2 === dt2 || ht2.indexOf(dt2) === 0 || dt2.indexOf(ht2) === 0);
                    }
                    if (hd && /^\s*\$\s*\d+\s*\d\d\s*$/.test(hd.textContent || '') && !hd.querySelector('.thyme-cents')) {
                      var hk = hd.querySelectorAll('*');
                      for (var hz = hk.length - 1; hz >= 0; hz--) {
                        if (hk[hz].children.length === 0 && /^\d\d$/.test((hk[hz].textContent || '').trim())) { hk[hz].classList.add('thyme-cents'); break; }
                      }
                    }
                    clips[c].classList.toggle('thyme-clipped', /^(Unclip|Clipped)$/i.test((clips[c].innerText || '').trim()));
                    break;
                  }
                }
              }
            }
            // Promo boxes and sections we don't need, found by their heading: the "Here to Save?" card,
            // "This Week's Top Deals", and the cart's "Forgetting Something?" (Past Items / Seasonal Favorites).
            // Never a box holding the order total or a checkout / continue button.
            var keep = /Estimated Total|Subtotal|Check ?out|Continue|Place Order|Reserve|Clip/i;
            var heads = document.querySelectorAll('h1, h2, h3, h4, p, span, div');
            for (var h = 0; h < heads.length; h++) {
              var el = heads[h];
              if (el.children.length > 2) continue;
              var ht = (el.innerText || '').trim();
              if (!/^(Here to Save|Ways to Save|This Week.s Top Deals|Forg[eo]tt?(ing)? Something|Did You Forget|Past Items|Seasonal Favorites)/i.test(ht)) continue;
              var box = null;
              for (var m = el; m && m !== document.body; m = m.parentElement) {
                // (Not isPage here: the "Here to Save?" heading is itself an h1, which isPage counts as the page.)
                if (m.tagName === 'MAIN' || m.parentElement === document.body || m.querySelector('main, [role="main"], input')) break;
                var mr = m.getBoundingClientRect();
                if (mr.height > (/^(Forg|Did You|Past|Seasonal)/i.test(ht) ? 900 : 520)) break;
                if (/Loaded Savings|Coupons Clipped|Search Coupons|Digital Coupons/i.test(m.innerText || '') && m !== el) break;
                var mt = m.innerText || '';
                // Their rows have "Add" buttons; the check is only for the order's own controls.
                if (keep.test(mt.replace(/Continue Shopping/ig, ''))) break;
                if (mr.width >= window.innerWidth * 0.8) box = m;
              }
              if (box) hideEl(box);
            }
            // Picture banners (coupons' Top Deals, the cart's holiday ad): a wide, short box around a big
            // picture with no buttons or text fields in it.
            var imgs = document.querySelectorAll('img');
            for (var q = 0; q < imgs.length; q++) {
              var im = imgs[q];
              var ir = im.getBoundingClientRect();
              if (im.closest('.thyme-coupon')) continue;
              var big = ir.width >= window.innerWidth * 0.4 && ir.height > 0;
              var deal = /top deals|weekly ad|ways to save|banner|promo|espot|holiday/i.test((im.alt || '') + ' ' + (im.src || ''));
              if (!big && !deal) continue;
              var holder = null;
              for (var u = im; u && u !== document.body; u = u.parentElement) {
                if (isPage(u) || u.querySelector('button, input')) break;
                var ur = u.getBoundingClientRect();
                if (ur.height > 320) break;
                if (keep.test(u.innerText || '')) break;
                if (ur.width >= window.innerWidth * 0.8 && ur.width / Math.max(ur.height, 1) > 1.6) holder = u;
              }
              if (holder) hideEl(holder);
            }
            // Their site footer goes, but a bottom bar holding the checkout / continue button stays.
            // Two coupon tiles to a row: the box whose parent holds several cards is one cell of the grid.
            var first = document.querySelector('.CouponCardNew');
            for (var cell = first; cell && cell.parentElement && cell.parentElement !== document.body; cell = cell.parentElement) {
              if (cell.parentElement.querySelectorAll('.CouponCardNew').length >= 2) { cell.parentElement.classList.add('thyme-grid'); break; }
            }
            var foots = document.querySelectorAll('footer, [role="contentinfo"]');
            for (var f = 0; f < foots.length; f++) {
              if (!/Check ?out|Continue|Place Order|Reserve|Estimated Total/i.test(foots[f].innerText || '')) hideEl(foots[f]);
            }
            // Boxes left empty by the hiding above would leave a gap: hide them too.
            var hs = document.querySelectorAll('.thyme-hide');
            for (var e = 0; e < hs.length; e++) {
              for (var pn = hs[e].parentElement; pn && pn !== document.body && !isPage(pn); pn = pn.parentElement) {
                var shown = false;
                for (var ch = 0; ch < pn.children.length; ch++) {
                  var c2 = pn.children[ch];
                  if (!c2.classList.contains('thyme-hide') && c2.offsetHeight > 0 && c2.tagName !== 'SCRIPT' && c2.tagName !== 'STYLE') { shown = true; break; }
                }
                if (shown) break;
                hideEl(pn);
              }
            }
            markKeep();
            // Undo any earlier hide (from before the button loaded) that now holds an order button.
            var hz2 = document.querySelectorAll('.thyme-hide');
            for (var y = 0; y < hz2.length; y++) if (holdsOrderButton(hz2[y])) hz2[y].classList.remove('thyme-hide');
            if (window.ThymeTable) {
              var txt = document.body ? document.body.innerText : '';
              window.ThymeTable.signedOut(/Sign In To Clip|Sign in to clip|Sign In to Check ?out/.test(txt));
            }
          }
          tidy();
          if (!window.__thymeTimer) window.__thymeTimer = setInterval(tidy, 1200);
        })();
    """.trimIndent()

    /** Logs failed fetch / XHR calls to the console as "[net] status url body" (digits masked, short). */
    val NET_LOG = """
        (function () {
          if (window.__thymeNet) return; window.__thymeNet = 1;
          function mask(t) { return String(t || '').replace(/\d{5,}/g, '#').replace(/\s+/g, ' ').slice(0, 200); }
          function short(u) { try { var x = new URL(u, location.href); return x.host + x.pathname.slice(0, 80); } catch (e) { return String(u).slice(0, 80); } }
          var of = window.fetch;
          if (of) window.fetch = function (i, o) {
            var u = typeof i === 'string' ? i : (i && i.url) || '';
            return of.apply(this, arguments).then(function (r) {
              if (!r.ok) { try { r.clone().text().then(function (t) { console.warn('[net] ' + r.status + ' ' + short(u) + ' ' + mask(t)); }); } catch (e) {} }
              return r;
            }, function (e) { console.warn('[net] failed ' + short(u) + ' ' + mask(e && e.message)); throw e; });
          };
          var oo = XMLHttpRequest.prototype.open, os = XMLHttpRequest.prototype.send;
          XMLHttpRequest.prototype.open = function (m, u) { this.__thymeU = u; return oo.apply(this, arguments); };
          XMLHttpRequest.prototype.send = function () {
            var x = this;
            x.addEventListener('loadend', function () {
              if (x.status >= 400 || x.status === 0) {
                var body = ''; try { body = x.responseType === '' || x.responseType === 'text' ? x.responseText : ''; } catch (e) {}
                console.warn('[net] ' + x.status + ' ' + short(x.__thymeU) + ' ' + mask(body));
              }
            });
            return os.apply(this, arguments);
          };
        })();
    """.trimIndent()

    /** Takes our tidy-up off the page: stops it re-running and shows everything it hid. */
    val UNDO = """
        (function () {
          if (window.__thymeTimer) { clearInterval(window.__thymeTimer); window.__thymeTimer = null; }
          var s = document.getElementById('thyme-table-style'); if (s) s.remove();
          var h = document.querySelectorAll('.thyme-hide');
          for (var i = 0; i < h.length; i++) h[i].classList.remove('thyme-hide');
        })();
    """.trimIndent()

    /** A quick look at the page for the details report: is anything there, and is there a sign-in form? */
    val SNAPSHOT = """
        (function () {
          var b = document.body;
          var inputs = document.querySelectorAll('input');
          var types = [];
          for (var i = 0; i < inputs.length && i < 8; i++) types.push(inputs[i].type + (inputs[i].offsetHeight ? '' : '(hidden)'));
          var frames = document.querySelectorAll('iframe');
          var fh = [];
          for (var j = 0; j < frames.length && j < 8; j++) {
            var fr = frames[j].getBoundingClientRect();
            var hostp = '?'; try { var fu = new URL(frames[j].src); hostp = fu.host + fu.pathname.slice(0, 40); } catch (e) {}
            fh.push(hostp + ' ' + Math.round(fr.width) + 'x' + Math.round(fr.height));
          }
          return 'ready=' + document.readyState + ' elements=' + document.getElementsByTagName('*').length +
            ' textChars=' + (b ? b.innerText.length : 0) + ' inputs=[' + types.join(',') + ']' +
            ' iframes=[' + fh.join(',') + '] scripts=' + document.scripts.length +
            ' ourStyle=' + !!document.getElementById('thyme-table-style') +
            ' signInFix=' + !!document.getElementById('thyme-signin') +
            ' dark=' + (window.matchMedia && matchMedia('(prefers-color-scheme: dark)').matches) +
            ' height=' + (b ? b.scrollHeight : 0) + '/' + window.innerHeight + pwInfo() + cardInfo() + buttonsInfo();
          // Checkout / continue buttons on the page, and whether our tidy-up hid them.
          function buttonsInfo() {
            var out = [];
            var bs = document.querySelectorAll('button, a, [role="button"]');
            for (var i = 0; i < bs.length && out.length < 12; i++) {
              var t = (bs[i].innerText || '').trim().replace(/\s+/g, ' ');
              if (!/check ?out|continue|place order|reserve|delivery|pickup/i.test(t) || t.length > 60) continue;
              var hid = bs[i].closest('.thyme-hide');
              var none = '';
              for (var an = bs[i]; an && an !== document.documentElement; an = an.parentElement) {
                if (getComputedStyle(an).display === 'none') {
                  none = ' NONE@' + an.tagName.toLowerCase() + '.' + String(an.className).slice(0, 70) +
                    (an.getAttribute('data-testid') ? '[' + an.getAttribute('data-testid') + ']' : '');
                  break;
                }
              }
              var r = bs[i].getBoundingClientRect();
              out.push('"' + t + '" ' + Math.round(r.width) + 'x' + Math.round(r.height) + '@' + Math.round(r.top + window.scrollY) +
                (hid ? ' HIDDEN-BY-APP(' + hid.tagName.toLowerCase() + '.' + String(hid.className).slice(0, 50) + ')' : '') + none);
            }
            return '\nbuttons: ' + (out.length ? out.join(' | ') : 'none');
          }
          // The shape of one coupon card (tags, classes, short text), to restyle the cards to fit the app.
          function cardInfo() {
            var card = document.querySelector('.thyme-coupon');
            if (!card) return ' card=none';
            function walk(n, depth) {
              if (depth > 9) return '';
              var cls = String(n.className || '').replace(/\s+/g, '.').slice(0, 60);
              var tid = n.getAttribute('data-testid') || n.getAttribute('data-qa') || '';
              var r = n.getBoundingClientRect();
              var own = '';
              for (var k = 0; k < n.childNodes.length; k++) if (n.childNodes[k].nodeType === 3) own += n.childNodes[k].textContent;
              own = own.trim().slice(0, 40);
              var out = '\n' + new Array(depth + 1).join(' ') + n.tagName.toLowerCase() + (cls ? '.' + cls : '') +
                (tid ? '[' + tid + ']' : '') + ' ' + Math.round(r.width) + 'x' + Math.round(r.height) +
                ' ' + getComputedStyle(n).position.slice(0, 3) + (own ? ' "' + own + '"' : '');
              for (var c = 0; c < n.children.length && c < 12; c++) out += walk(n.children[c], depth + 1);
              return out;
            }
            var p = card.parentElement;
            var g = document.querySelector('.thyme-grid');
            var gi = g ? g.tagName.toLowerCase() + '.' + String(g.className).slice(0, 80) + ' kids=' + g.children.length +
              ' display=' + getComputedStyle(g).display + ' w=' + Math.round(g.getBoundingClientRect().width) : 'none';
            var up = '';
            for (var a = card, d = 0; a && a !== document.body && d < 8; a = a.parentElement, d++)
              up += '\n  ^ ' + a.tagName.toLowerCase() + '.' + String(a.className).slice(0, 60) + ' kids=' + a.children.length +
                ' cards=' + a.querySelectorAll('.CouponCardNew').length + ' ' + getComputedStyle(a).display + ' w=' + Math.round(a.getBoundingClientRect().width);
            return '\ngrid=' + gi + up + '\ncardParent=' + (p ? p.tagName.toLowerCase() + '.' + String(p.className).slice(0, 60) + ' kids=' + p.children.length : '') +
              '\ncard:' + walk(card, 0).slice(0, 5000);
          }
          function pwInfo() {
            var pw = document.querySelector('input[type=password]');
            if (!pw) return ' pw=none';
            var r = pw.getBoundingClientRect();
            var chain = [];
            for (var n = pw, i = 0; n && i < 14; n = n.parentElement, i++) {
              var cs = getComputedStyle(n);
              var rr = n.getBoundingClientRect();
              chain.push(n.tagName.toLowerCase() + (n.id ? '#' + n.id : '') + '{h' + Math.round(rr.height) + ' ov:' + cs.overflowY + ' pos:' + cs.position + ' op' + cs.opacity + ' disp:' + cs.display + '}');
            }
            var top = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
            return ' pw@' + Math.round(r.left) + ',' + Math.round(r.top) + ' ' + Math.round(r.width) + 'x' + Math.round(r.height) +
              ' onTop=' + (top ? top.tagName.toLowerCase() + (top.id ? '#' + top.id : '') + '.' + String(top.className).slice(0, 40) : 'none') +
              ' chain=' + chain.join(' < ');
          }
        })();
    """.trimIndent()

    fun apply(view: WebView) {
        view.evaluateJavascript(js, null)
    }
}

/** The phone's own WebView user agent (before we change it). */
object WebSettingsDefaultUa {
    fun get(ctx: Context): String = android.webkit.WebSettings.getDefaultUserAgent(ctx)
}

/** Which WebView (Chrome) version the phone has, for the details report. */
object WebViewCompatVersion {
    fun get(ctx: Context): String = androidx.webkit.WebViewCompat.getCurrentWebViewPackage(ctx)?.versionName ?: "?"
}
