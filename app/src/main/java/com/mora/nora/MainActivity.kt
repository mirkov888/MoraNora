package com.mora.nora

import android.app.Activity
import android.app.DownloadManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream

/**
 * Mora Nora tahap 1: shell WebView SNS tanpa iklan.
 * Logika URL/ad-host di Rust core (RustCore), fallback jujur bila .so absen.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var titleView: TextView
    private var current: Sns = SNS_LIST[1]
    private var anonymous = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK) // AMOLED hitam pekat
        }
        val bar = LinearLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(32, 20, 32, 12)
        }
        titleView = TextView(this).apply {
            text = "Mora Nora"
            textSize = 20f
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        bar.addView(titleView)
        bar.addView(Button(this).apply {
            setBackgroundColor(Color.BLACK); setTextColor(Color.WHITE)
            text = "Anonim"
            setOnClickListener {
                anonymous = !anonymous
                Toast.makeText(this@MainActivity,
                    if (anonymous) "Mode anonim nyala" else "Mode anonim mati",
                    Toast.LENGTH_SHORT).show()
                injectCss()
            }
        })
        bar.addView(Button(this).apply {
            setBackgroundColor(Color.BLACK); setTextColor(Color.WHITE)
            text = "Cari"
            setOnClickListener {
                web.loadUrl("https://duckduckgo.com/?q=" + Uri.encode(current.name + " "))
            }
        })
        root.addView(bar)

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
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView, request: WebResourceRequest
                ): WebResourceResponse? {
                    val host = request.url.host ?: return null
                    return if (RustCore.isAdHost(host)) {
                        WebResourceResponse("text/plain", "utf-8",
                            ByteArrayInputStream(ByteArray(0)))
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
                    titleView.text = "Mora Nora · " + current.name
                    injectCss()
                }
            }
            setDownloadListener { url, _, contentDisposition, mimeType, _ ->
                runCatching {
                    val name = android.webkit.URLUtil.guessFileName(
                        url, contentDisposition, mimeType)
                    val req = DownloadManager.Request(Uri.parse(url))
                        .setTitle(name)
                        .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                        .setDestinationInExternalPublicDir(
                            Environment.DIRECTORY_DOWNLOADS, name)
                    (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                    Toast.makeText(this@MainActivity, "Mengunduh $name",
                        Toast.LENGTH_SHORT).show()
                }
            }
        }
        root.addView(web)

        val navScroll = HorizontalScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            isHorizontalScrollBarEnabled = false
        }
        val nav = LinearLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            orientation = LinearLayout.HORIZONTAL
        }
        SNS_LIST.forEach { sns ->
            nav.addView(Button(this).apply {
                setBackgroundColor(Color.BLACK); setTextColor(Color.WHITE)
                text = sns.name
                setOnClickListener {
                    current = sns
                    web.loadUrl(sns.home)
                }
            })
        }
        navScroll.addView(nav)
        root.addView(navScroll)
        setContentView(root)
        web.loadUrl(current.home)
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
