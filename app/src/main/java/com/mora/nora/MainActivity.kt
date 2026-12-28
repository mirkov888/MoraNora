package com.mora.nora

import android.app.Activity
import android.app.DownloadManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream

/**
 * Mora Nora: shell WebView SNS tanpa iklan, tema AMOLED hitam-putih.
 * Logika URL/ad-host di Rust core (RustCore), fallback jujur bila .so absen.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var subtitle: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var anonChip: TextView
    private lateinit var navScroll: HorizontalScrollView
    private val navChips = mutableMapOf<String, TextView>()
    private var current: Sns = SNS_LIST[1]
    private var anonymous = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun pill(bg: Int, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(bg)
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    private fun chip(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        setPadding(dp(14), 0, dp(14), 0)
        minHeight = dp(40)
        isClickable = true
        isFocusable = true
        background = pill(Color.rgb(20, 20, 20), Color.rgb(46, 46, 46))
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(Color.rgb(34, 34, 34))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }

        // ---------- Header ----------
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(14), dp(10), dp(12), dp(10))
        }
        bar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = pill(Color.rgb(18, 18, 18), Color.rgb(46, 46, 46))
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setOval(0, 0, v.width, v.height)
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        })
        val titles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), 0, dp(8), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        titles.addView(TextView(this).apply {
            text = "MoraNora"
            textSize = 17f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        subtitle = TextView(this).apply {
            text = current.name
            textSize = 12f
            setTextColor(Color.rgb(160, 160, 160))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titles.addView(subtitle)
        bar.addView(titles)

        anonChip = chip("Anonim").apply {
            layoutParams = LinearLayout.LayoutParams(-2, dp(40)).apply {
                marginEnd = dp(8)
            }
            setOnClickListener {
                anonymous = !anonymous
                refreshAnon()
                Toast.makeText(
                    this@MainActivity,
                    if (anonymous) "Mode anonim nyala" else "Mode anonim mati",
                    Toast.LENGTH_SHORT
                ).show()
                injectCss()
            }
        }
        bar.addView(anonChip)
        bar.addView(chip("Cari").apply {
            layoutParams = LinearLayout.LayoutParams(-2, dp(40))
            setOnClickListener {
                web.loadUrl(
                    "https://duckduckgo.com/?q=" + Uri.encode(current.name + " ")
                )
            }
        })
        root.addView(bar)
        root.addView(divider())

        // ---------- Progress ----------
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            // ProgressBar tidak punya progressBackgroundDrawable; latar +
            // isian harus satu LayerDrawable ber-id background/progress.
            progressDrawable = LayerDrawable(
                arrayOf(
                    pill(Color.BLACK),
                    ClipDrawable(
                        GradientDrawable(
                            GradientDrawable.Orientation.LEFT_RIGHT,
                            intArrayOf(Color.WHITE, Color.rgb(170, 170, 170))
                        ).apply { cornerRadius = dp(999).toFloat() },
                        Gravity.LEFT,
                        ClipDrawable.HORIZONTAL
                    )
                )
            ).apply {
                setId(0, android.R.id.background)
                setId(1, android.R.id.progress)
            }
            layoutParams = LinearLayout.LayoutParams(-1, dp(2))
            visibility = View.GONE
        }
        root.addView(progressBar)

        // ---------- WebView ----------
        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility =
                        if (newProgress in 1..99) View.VISIBLE else View.GONE
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView, request: WebResourceRequest
                ): WebResourceResponse? {
                    val host = request.url.host ?: return null
                    return if (RustCore.isAdHost(host)) {
                        WebResourceResponse(
                            "text/plain", "utf-8",
                            ByteArrayInputStream(ByteArray(0))
                        )
                    } else null
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView, request: WebResourceRequest
                ): Boolean {
                    val cleaned = RustCore.cleanUrl(request.url.toString())
                    if (cleaned != request.url.toString()) {
                        view.loadUrl(cleaned); return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView, url: String) {
                    injectCss()
                }
            }
            setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                runCatching {
                    val name = android.webkit.URLUtil.guessFileName(
                        url, contentDisposition, mimeType
                    )
                    val req = DownloadManager.Request(Uri.parse(url))
                        .setTitle(name)
                        .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                        .setDestinationInExternalPublicDir(
                            Environment.DIRECTORY_DOWNLOADS, name
                        )
                    (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                    Toast.makeText(
                        this@MainActivity, "Mengunduh $name", Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        root.addView(web)
        root.addView(divider())

        // ---------- Bottom nav SNS ----------
        navScroll = HorizontalScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isHorizontalScrollBarEnabled = false
            isFillViewport = false
        }
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        SNS_LIST.forEach { sns ->
            val c = chip(sns.name).apply {
                layoutParams = LinearLayout.LayoutParams(-2, dp(42)).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener { select(sns, load = true) }
            }
            navChips[sns.id] = c
            nav.addView(c)
        }
        navScroll.addView(nav)
        root.addView(navScroll)

        // Edge-to-edge (targetSdk 35): jangan sampai header/nav ketutup
        // status bar & gesture bar.
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                )
            }
            insets
        }

        setContentView(root)
        refreshAnon()
        select(current, load = true)
    }

    private fun select(sns: Sns, load: Boolean) {
        current = sns
        subtitle.text = sns.name
        navChips.forEach { (id, c) ->
            if (id == sns.id) {
                c.background = pill(Color.WHITE)
                c.setTextColor(Color.BLACK)
                c.typeface = Typeface.DEFAULT_BOLD
            } else {
                c.background = pill(Color.rgb(20, 20, 20), Color.rgb(46, 46, 46))
                c.setTextColor(Color.rgb(210, 210, 210))
                c.typeface = Typeface.DEFAULT
            }
        }
        navChips[sns.id]?.let { c ->
            navScroll.post {
                navScroll.smoothScrollTo(
                    (c.left - navScroll.width / 2 + c.width / 2).coerceAtLeast(0), 0
                )
            }
        }
        if (load) web.loadUrl(sns.home)
    }

    private fun refreshAnon() {
        if (anonymous) {
            anonChip.background = pill(Color.WHITE)
            anonChip.setTextColor(Color.BLACK)
            anonChip.typeface = Typeface.DEFAULT_BOLD
        } else {
            anonChip.background = pill(Color.rgb(20, 20, 20), Color.rgb(46, 46, 46))
            anonChip.setTextColor(Color.rgb(210, 210, 210))
            anonChip.typeface = Typeface.DEFAULT
        }
    }

    private fun injectCss() {
        if (!anonymous) return
        val css = when (current.id) {
            "instagram", "threads" ->
                "div[role='dialog'],a[href*='/accounts/login']{display:none!important}"
            "facebook" -> "#login_form,.login_form{display:none!important}"
            "x" -> "a[href='/login'],a[href='/i/flow/login']{display:none!important}"
            "tumblr" -> ".signup-bar,.login-bar{display:none!important}"
            else -> ""
        }
        if (css.isEmpty()) return
        val js = "(function(){var s=document.createElement('style');" +
            "s.textContent=" + org.json.JSONObject.quote(css) + ";" +
            "document.head.appendChild(s);})()"
        web.evaluateJavascript(js, null)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
