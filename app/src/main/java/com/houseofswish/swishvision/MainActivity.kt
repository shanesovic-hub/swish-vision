package com.houseofswish.swishvision

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

/**
 * Swish Quest, as an app. Shows the live Swish Quest site (same accounts, players and data)
 * and adds Swish Vision: a "Track with camera" button that opens the camera tracker and
 * saves the result through Swish Quest's own Log Session save.
 *
 * Camera sessions are delivered reliably: stored on the phone first, then handed to the page
 * only once Swish Quest is signed in and loaded, retried until the page confirms, and never
 * counted twice. They survive the app being closed or the page being reloaded.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        const val HOME = "https://swish-quest.web.app/"
        private val OUR_HOSTS = setOf("swish-quest.web.app", "swish-quest.firebaseapp.com")
        // Ask for the newest Swish Quest page every time (not a copy kept from an earlier visit),
        // so website updates show up in the app right away.
        private val FRESH = mapOf("Cache-Control" to "no-cache", "Pragma" to "no-cache")
        private const val PREFS = "swishvision"
        private const val KEY_PENDING = "pendingSessions"
        private const val RETRY_MS = 1500L
        private const val RETRY_WINDOW_MS = 90_000L
    }

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var offline: View
    private var bridgeJs = ""
    private lateinit var themeScript: String
    private val ui = Handler(Looper.getMainLooper())
    private var delivering = false
    private var deliverUntil = 0L
    private var gaveUpNotice = false

    private val tracker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val json = res.data?.getStringExtra(TrackerActivity.EXTRA_RESULT)
        if (res.resultCode == RESULT_OK && json != null) {
            addPending(json) // on the phone first, so nothing is lost whatever happens next
            startDelivering()
        }
    }

    // Dribble Quest (swish-quest.web.app/dribble.html) uses the camera inside the page.
    // The page asks; we check Android's camera permission (asking once if needed) and then let it in.
    private var pendingWebCamera: PermissionRequest? = null
    private val askWebCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        val req = pendingWebCamera ?: return@registerForActivityResult
        pendingWebCamera = null
        if (ok) req.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else req.deny()
    }

    /** What the Swish Quest page can call: window.SwishVisionNative.startTracking('ft') */
    inner class Bridge {
        @JavascriptInterface
        fun startTracking(shotType: String) {
            runOnUiThread {
                tracker.launch(
                    Intent(this@MainActivity, TrackerActivity::class.java)
                        .putExtra(TrackerActivity.EXTRA_SHOT_TYPE, shotType)
                )
            }
        }

        @JavascriptInterface
        fun startTrackingFor(shotType: String, playerName: String) {
            runOnUiThread {
                tracker.launch(
                    Intent(this@MainActivity, TrackerActivity::class.java)
                        .putExtra(TrackerActivity.EXTRA_SHOT_TYPE, shotType)
                        .putExtra(TrackerActivity.EXTRA_PLAYER, playerName)
                )
            }
        }

        /** With the player's grade (sets a typical height until the app has measured them). */
        @JavascriptInterface
        fun startTrackingWith(shotType: String, playerName: String, grade: String) {
            runOnUiThread {
                tracker.launch(
                    Intent(this@MainActivity, TrackerActivity::class.java)
                        .putExtra(TrackerActivity.EXTRA_SHOT_TYPE, shotType)
                        .putExtra(TrackerActivity.EXTRA_PLAYER, playerName)
                        .putExtra(TrackerActivity.EXTRA_GRADE, grade)
                )
            }
        }

        @JavascriptInterface
        fun version(): String = BuildConfigLite.versionName(this@MainActivity)

        /** Camera sessions saved on this phone that have shot positions (for the Stats shot chart), as a JSON array. */
        @JavascriptInterface
        fun savedChartSessions(): String {
            val out = JSONArray()
            runCatching {
                val dir = java.io.File(getExternalFilesDir(null), "sessions")
                dir.listFiles()?.filter { it.name.endsWith(".json") }?.sortedBy { it.name }?.forEach { f ->
                    runCatching {
                        val txt = f.readText()
                        if (txt.contains("\"x\":")) out.put(JSONObject(txt))
                    }
                }
            }
            return out.toString()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // bridge.js: camera buttons + saving. svstats.js (shared with the website, web/public/js): shot chart
        // and progress cards on Stats; the website loads it too, and whichever runs first installs it.
        bridgeJs = assets.open("bridge.js").bufferedReader().use { it.readText() } + "\n;\n" +
            assets.open("svstats.js").bufferedReader().use { it.readText() }
        val css = assets.open("prolab-darkroom.css").bufferedReader().use { it.readText() }
        themeScript = """
            (function () {
                if (window !== window.top) return;
                function install() {
                    if (!document.head) return false;
                    if (!document.getElementById('prolab-theme')) {
                        const style = document.createElement('style');
                        style.id = 'prolab-theme';
                        style.textContent = ${JSONObject.quote(css)};
                        document.head.appendChild(style);
                    }
                    return true;
                }
                if (!install()) {
                    const observer = new MutationObserver(() => {
                        if (install()) observer.disconnect();
                    });
                    observer.observe(document, {childList:true, subtree:true});
                }
            })();
        """.trimIndent()

        // Same colour as Swish Quest's bottom bar, so the strip above the phone's gesture bar blends in.
        root = FrameLayout(this).apply { setBackgroundColor(getColor(R.color.court)) }
        web = buildWebView()
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        offline = offlineView()
        root.addView(offline, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        // Android 15 draws edge-to-edge: keep the page clear of the status and navigation bars.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            // Consumed here: the page must not add the same space again (that doubled the bottom bar).
            WindowInsetsCompat.CONSUMED
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Swish Quest is one page with screens: Back goes to the dashboard first, then exits.
                web.evaluateJavascript(
                    "(function(){if(typeof window.__dqBack==='function'){window.__dqBack();return 'handled';}" +
                        "var a=document.querySelector('.screen.active');" +
                        "if(a&&a.id!=='dashboard'&&typeof showNav==='function'&&document.getElementById('bottom-nav')){showNav('dashboard');return 'handled';}" +
                        "return 'exit';})()"
                ) { out -> if (out == null || !out.contains("handled")) finish() }
            }
        })

        // Always start from a fresh load: Swish Quest is a single page, and a restored page
        // can come back half-loaded after Android has cleared the app from memory.
        web.loadUrl(HOME, FRESH)
    }

    override fun onResume() {
        super.onResume()
        if (pending().isNotEmpty()) startDelivering() // e.g. a session left over from last time
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    private fun buildWebView(): WebView {
        val w = WebView(this)
        with(w.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            // Render Swish Quest at its designed size, like Chrome does. (By default the in-app browser
            // also applies the phone's font-size setting, which pushed the bottom tabs off screen.)
            textZoom = 100
            userAgentString = "$userAgentString SwishQuestApp"
        }
        w.setBackgroundColor(getColor(R.color.court))
        // Install before the splash paints when supported. The page callback also covers older WebViews.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(w, themeScript, OUR_HOSTS.map { "https://$it" }.toSet())
        }
        w.addJavascriptInterface(Bridge(), "SwishVisionNative")
        // enables the site's alert()/confirm() dialogs, and the camera for Dribble Quest
        w.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread {
                    val ours = request.origin?.host in OUR_HOSTS
                    val camera = request.resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                    if (!ours || !camera) {
                        request.deny()
                    } else if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CAMERA) ==
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        request.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE))
                    } else {
                        pendingWebCamera?.deny()
                        pendingWebCamera = request
                        askWebCamera.launch(Manifest.permission.CAMERA)
                    }
                }
            }
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val host = request.url.host ?: return false
                if (host in OUR_HOSTS) return false
                // Anything else (Google Sheets, Instagram, etc.) opens in the phone's browser.
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (Uri.parse(url).host in OUR_HOSTS) {
                    view.evaluateJavascript(themeScript, null)
                    view.evaluateJavascript(bridgeJs, null)
                    if (pending().isNotEmpty()) startDelivering()
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) offline.visibility = View.VISIBLE
            }

            // Android may shut the page down to save memory (e.g. while the camera is running).
            // Rebuild it instead of letting the whole app crash; pending sessions are kept.
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view !== web) return true
                val index = root.indexOfChild(view)
                root.removeView(view)
                view.destroy()
                web = buildWebView()
                root.addView(web, maxOf(0, index), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                web.loadUrl(HOME, FRESH)
                return true
            }
        }
        return w
    }

    // ---------------- Reliable delivery of camera sessions ----------------

    private fun pending(): List<String> = runCatching {
        val a = JSONArray(getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_PENDING, "[]"))
        List(a.length()) { a.getString(it) }
    }.getOrDefault(emptyList())

    private fun setPending(list: List<String>) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_PENDING, JSONArray(list).toString()).commit()
    }

    private fun addPending(json: String) = setPending(pending() + json)

    private fun removePending(json: String) = setPending(pending().filter { it != json })

    private fun startDelivering() {
        deliverUntil = SystemClock.uptimeMillis() + RETRY_WINDOW_MS
        gaveUpNotice = false
        if (!delivering) {
            delivering = true
            ui.post(deliverTick)
        }
    }

    private val deliverTick = object : Runnable {
        override fun run() {
            val json = pending().firstOrNull()
            if (json == null) {
                delivering = false
                return
            }
            web.evaluateJavascript(
                "(window.__svApply ? window.__svApply(${JSONObject.quote(json)}) : 'noscript')"
            ) { raw ->
                val out = raw ?: "null"
                when {
                    out.contains("saved") -> {
                        removePending(json)
                        toast("Camera session saved to Swish Quest ✓")
                        ui.post(this)
                    }
                    out.contains("duplicate") || out.contains("empty") -> {
                        removePending(json) // already in Swish Quest, or nothing to add
                        ui.post(this)
                    }
                    out.contains("filled") -> {
                        removePending(json) // numbers are on the Log Session screen for the player to save
                        toast("Check the numbers, then tap Save Session")
                        ui.post(this)
                    }
                    SystemClock.uptimeMillis() < deliverUntil -> {
                        // Swish Quest is still starting, signing in, or syncing. Try again shortly.
                        ui.postDelayed(this, RETRY_MS)
                    }
                    else -> {
                        delivering = false
                        if (!gaveUpNotice) {
                            gaveUpNotice = true
                            toast("Your camera session is kept on the phone. It will save as soon as Swish Quest is signed in and loaded.")
                        }
                    }
                }
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun offlineView(): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(getColor(R.color.court))
            visibility = View.GONE
            setPadding(48, 48, 48, 48)
        }
        box.addView(TextView(this).apply {
            text = "Swish Quest needs an internet connection."
            setTextColor(Color.WHITE)
            textSize = 18f
            gravity = Gravity.CENTER
        })
        box.addView(Button(this).apply {
            text = "Try again"
            setOnClickListener {
                box.visibility = View.GONE
                web.reload()
            }
        })
        return box
    }
}

/** Version name without enabling BuildConfig generation. */
object BuildConfigLite {
    fun versionName(ctx: android.content.Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" }.getOrDefault("")
}
