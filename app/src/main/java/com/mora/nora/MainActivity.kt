package com.mora.nora

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.text.InputType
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
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.ByteArrayInputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Mora Nora: shell WebView SNS tanpa iklan, tema AMOLED hitam-putih.
 * Pilih web lewat drawer kiri (bukan bar geser bawah); web sendiri bisa
 * ditambah/edit/hapus dan tersimpan lokal (SharedPreferences).
 * Logika URL/ad-host di Rust core (RustCore), fallback jujur bila .so absen.
 */
class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var subtitle: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var anonChip: TextView
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerScrim: View
    private lateinit var drawerList: LinearLayout
    private var drawerOpen = false
    private val customWebs = mutableListOf<Sns>()
    private var current: Sns = SNS_LIST[1]
    private var anonymous = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun rounded(bg: Int, radiusDp: Int, stroke: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(bg)
            if (stroke != 0) setStroke(dp(1), stroke)
        }

    private fun pill(bg: Int, stroke: Int = 0): GradientDrawable = rounded(bg, 999, stroke)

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

    // ---------- Web sendiri: simpan lokal ----------
    private fun loadCustomWebs() {
        customWebs.clear()
        val raw = getSharedPreferences("mora_nora", MODE_PRIVATE)
            .getString("custom_webs", "[]") ?: "[]"
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                customWebs.add(
                    Sns(o.getString("id"), o.getString("name"), o.getString("home"))
                )
            }
        }
    }

    private fun saveCustomWebs() {
        val arr = JSONArray()
        customWebs.forEach { w ->
            arr.put(
                JSONObject()
                    .put("id", w.id).put("name", w.name).put("home", w.home)
            )
        }
        getSharedPreferences("mora_nora", MODE_PRIVATE).edit()
            .putString("custom_webs", arr.toString()).apply()
    }

    private fun normalizeUrl(input: String): String? {
        var u = input.trim()
        if (u.isEmpty()) return null
        if (!u.contains("://")) u = "https://$u"
        val uri = runCatching { Uri.parse(u) }.getOrNull() ?: return null
        if (uri.scheme != "http" && uri.scheme != "https") return null
        val host = uri.host ?: return null
        if (host != "localhost" && !host.contains(".")) return null
        return u
    }

    private fun hostOf(url: String): String =
        runCatching { Uri.parse(url).host }.getOrNull() ?: url

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadCustomWebs()
        val lastId = getSharedPreferences("mora_nora", MODE_PRIVATE)
            .getString("last_id", null)
        current = (SNS_LIST + customWebs).firstOrNull { it.id == lastId }
            ?: SNS_LIST[1]

        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }

        // ---------- Header ----------
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(8), dp(10), dp(12), dp(10))
        }
        // Tombol hamburger: 3 garis putih, buka drawer pilih web.
        bar.addView(FrameLayout(this).apply {
            contentDescription = "Menu pilih web"
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            val lines = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER)
            }
            repeat(3) { i ->
                lines.addView(View(this@MainActivity).apply {
                    setBackgroundColor(Color.WHITE)
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(2)).apply {
                        if (i > 0) topMargin = dp(5)
                    }
                })
            }
            addView(lines)
            setOnClickListener { openDrawer() }
        })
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
        content.addView(bar)
        content.addView(divider())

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
        content.addView(progressBar)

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
        content.addView(web)
        frame.addView(content)

        // ---------- Drawer pilih web ----------
        drawerScrim = View(this).apply {
            setBackgroundColor(Color.argb(170, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            visibility = View.GONE
            setOnClickListener { closeDrawer() }
        }
        frame.addView(drawerScrim)

        val drawerWidth = minOf(dp(304), (resources.displayMetrics.widthPixels * 0.86f).toInt())
        drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(8, 8, 8))
            layoutParams = FrameLayout.LayoutParams(drawerWidth, -1, Gravity.START)
            visibility = View.GONE
            elevation = dp(16).toFloat()
        }
        val drawerHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(12))
        }
        drawerHeader.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = pill(Color.rgb(18, 18, 18), Color.rgb(46, 46, 46))
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setOval(0, 0, v.width, v.height)
                }
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        })
        val drawerTitles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        drawerTitles.addView(TextView(this).apply {
            text = "MoraNora"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        })
        drawerTitles.addView(TextView(this).apply {
            text = "Pilih web"
            textSize = 12f
            setTextColor(Color.rgb(150, 150, 150))
        })
        drawerHeader.addView(drawerTitles)
        drawerPanel.addView(drawerHeader)
        drawerPanel.addView(divider())
        drawerList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(16))
        }
        drawerPanel.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            addView(drawerList)
        })
        frame.addView(drawerPanel)
        rebuildDrawer()

        // Edge-to-edge (targetSdk 35): header/drawer jangan ketutup
        // status bar & gesture bar.
        frame.setOnApplyWindowInsetsListener { _, insets ->
            val bars = if (android.os.Build.VERSION.SDK_INT >= 30) {
                val s = insets.getInsets(WindowInsets.Type.systemBars())
                intArrayOf(s.left, s.top, s.right, s.bottom)
            } else {
                @Suppress("DEPRECATION")
                intArrayOf(
                    insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom
                )
            }
            val l = bars[0]; val t = bars[1]; val r = bars[2]; val b = bars[3]
            content.setPadding(l, t, r, b)
            drawerPanel.setPadding(0, t, 0, b)
            insets
        }

        setContentView(frame)
        refreshAnon()
        select(current, load = true)
    }

    // ---------- Drawer ----------
    private fun openDrawer() {
        if (drawerOpen) return
        drawerOpen = true
        rebuildDrawer()
        drawerScrim.visibility = View.VISIBLE
        drawerScrim.alpha = 0f
        drawerScrim.animate().alpha(1f).setDuration(180).start()
        drawerPanel.visibility = View.VISIBLE
        drawerPanel.translationX = -drawerPanel.layoutParams.width.toFloat()
        drawerPanel.animate().translationX(0f).setDuration(220).start()
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        drawerScrim.animate().alpha(0f).setDuration(180)
            .withEndAction { drawerScrim.visibility = View.GONE }.start()
        drawerPanel.animate()
            .translationX(-drawerPanel.layoutParams.width.toFloat())
            .setDuration(200)
            .withEndAction { drawerPanel.visibility = View.GONE }.start()
    }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text.uppercase()
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.rgb(130, 130, 130))
        setPadding(dp(8), dp(14), dp(8), dp(6))
    }

    private fun drawerRow(site: Sns, custom: Boolean): LinearLayout {
        val selected = site.id == current.id
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = if (selected) rounded(Color.WHITE, 14)
            else rounded(Color.TRANSPARENT, 14)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(2)
            }
            setOnClickListener { select(site, load = true) }
            if (custom) {
                setOnLongClickListener { showCustomOptions(site); true }
            }
        }
        row.addView(TextView(this).apply {
            text = site.name.trim().firstOrNull()?.uppercase() ?: "?"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(if (selected) Color.WHITE else Color.BLACK)
            background = pill(
                if (selected) Color.BLACK else Color.WHITE
            )
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(TextView(this).apply {
            text = site.name
            textSize = 15f
            if (selected) typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (selected) Color.BLACK else Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        texts.addView(TextView(this).apply {
            text = hostOf(site.home)
            textSize = 12f
            setTextColor(
                if (selected) Color.rgb(80, 80, 80) else Color.rgb(140, 140, 140)
            )
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(texts)
        if (custom) {
            row.addView(TextView(this).apply {
                text = "⋯"
                textSize = 18f
                gravity = Gravity.CENTER
                setTextColor(
                    if (selected) Color.rgb(80, 80, 80) else Color.rgb(150, 150, 150)
                )
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(44))
                isClickable = true
                setOnClickListener { showCustomOptions(site) }
            })
        }
        return row
    }

    private fun rebuildDrawer() {
        if (!::drawerList.isInitialized) return
        drawerList.removeAllViews()
        drawerList.addView(sectionLabel("Media sosial"))
        SNS_LIST.forEach { drawerList.addView(drawerRow(it, custom = false)) }
        drawerList.addView(sectionLabel("Web saya"))
        if (customWebs.isEmpty()) {
            drawerList.addView(TextView(this).apply {
                text = "Belum ada web sendiri."
                textSize = 13f
                setTextColor(Color.rgb(140, 140, 140))
                setPadding(dp(8), dp(2), dp(8), dp(8))
            })
        } else {
            customWebs.forEach { drawerList.addView(drawerRow(it, custom = true)) }
        }
        drawerList.addView(TextView(this).apply {
            text = "+  Tambah Web"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(Color.BLACK)
            background = pill(Color.WHITE)
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(-1, dp(48)).apply {
                topMargin = dp(12)
            }
            setOnClickListener { showAddEditDialog(null) }
        })
        drawerList.addView(TextView(this).apply {
            text = "Tekan lama web sendiri untuk edit / hapus."
            textSize = 11f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(110, 110, 110))
            setPadding(0, dp(10), 0, 0)
        })
    }

    // ---------- Tambah / edit / hapus web sendiri ----------
    private fun showAddEditDialog(existing: Sns?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val nameInput = EditText(this).apply {
            hint = "Nama web, contoh: Kompas"
            setText(existing?.name ?: "")
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(130, 130, 130))
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setSingleLine(true)
        }
        val urlInput = EditText(this).apply {
            hint = "Alamat, contoh: kompas.com"
            setText(existing?.home ?: "")
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(130, 130, 130))
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
        }
        box.addView(nameInput)
        box.addView(urlInput)
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Tambah Web" else "Edit Web")
            .setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Simpan") { _, _ ->
                val url = normalizeUrl(urlInput.text.toString())
                if (url == null) {
                    Toast.makeText(
                        this, "Alamat web tidak valid", Toast.LENGTH_SHORT
                    ).show()
                    return@setPositiveButton
                }
                val name = nameInput.text.toString().trim()
                    .ifEmpty { hostOf(url) }
                if (existing == null) {
                    val site = Sns(
                        "custom:" + System.currentTimeMillis(), name, url
                    )
                    customWebs.add(site)
                    saveCustomWebs()
                    select(site, load = true)
                } else {
                    val updated = existing.copy(name = name, home = url)
                    val idx = customWebs.indexOfFirst { it.id == existing.id }
                    if (idx >= 0) customWebs[idx] = updated
                    saveCustomWebs()
                    if (current.id == existing.id) select(updated, load = true)
                    else rebuildDrawer()
                }
            }
            .show()
    }

    private fun showCustomOptions(site: Sns) {
        AlertDialog.Builder(this)
            .setTitle(site.name)
            .setItems(arrayOf("Edit", "Hapus")) { _, which ->
                if (which == 0) {
                    showAddEditDialog(site)
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("Hapus ${site.name}?")
                        .setMessage(hostOf(site.home))
                        .setNegativeButton("Batal", null)
                        .setPositiveButton("Hapus") { _, _ ->
                            customWebs.removeAll { it.id == site.id }
                            saveCustomWebs()
                            if (current.id == site.id) {
                                select(SNS_LIST[1], load = true)
                            } else rebuildDrawer()
                        }
                        .show()
                }
            }
            .show()
    }

    private fun select(sns: Sns, load: Boolean) {
        current = sns
        subtitle.text = sns.name
        getSharedPreferences("mora_nora", MODE_PRIVATE).edit()
            .putString("last_id", sns.id).apply()
        rebuildDrawer()
        closeDrawer()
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
            "s.textContent=" + JSONObject.quote(css) + ";" +
            "document.head.appendChild(s);})()"
        web.evaluateJavascript(js, null)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            drawerOpen -> closeDrawer()
            web.canGoBack() -> web.goBack()
            else -> super.onBackPressed()
        }
    }
}
