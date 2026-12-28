package com.mora.nora

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.webkit.WebStorage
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
    private lateinit var headerBar: LinearLayout
    private lateinit var overlayRoot: FrameLayout
    private lateinit var overlayHolder: FrameLayout
    private var defaultUserAgent: String? = null
    private val bookmarks = mutableListOf<Sns>()
    @Volatile private var adDomains: Set<String> = emptySet()
    @Volatile private var trackerDomains: Set<String> = emptySet()
    @Volatile private var blockedCount = 0
    private var toolsTab = "download"
    private var pendingExportText = ""
    private var usageWarned = false
    private val usageHandler = Handler(Looper.getMainLooper())
    private val usageRunnable = object : Runnable {
        override fun run() { tickUsage(); usageHandler.postDelayed(this, 30000) }
    }
    private val knownTrackers = setOf(
        "google-analytics.com", "googletagmanager.com", "doubleclick.net",
        "connect.facebook.net", "analytics.twitter.com", "ads-twitter.com",
        "scorecardresearch.com", "hotjar.com", "mixpanel.com", "segment.io",
        "fullstory.com", "clarity.ms", "amazon-adsystem.com", "criteo.com",
        "taboola.com", "outbrain.com", "googlesyndication.com", "adservice.google.com"
    )
    companion object {
        private const val REQ_EXPORT_COOKIES = 41
        private const val REQ_EXPORT_BACKUP = 42
        private const val REQ_IMPORT_BACKUP = 43
    }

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
        // Profil terpisah: suffix data WebView harus dipasang sebelum WebView dibuat.
        val activeProfile = prefs().getString("active_profile", "Utama") ?: "Utama"
        if (activeProfile != "Utama" && android.os.Build.VERSION.SDK_INT >= 28) {
            runCatching {
                WebView.setDataDirectorySuffix(
                    activeProfile.lowercase().replace(Regex("[^a-z0-9_-]"), "_")
                )
            }
        }
        loadCustomWebs()
        loadDomainLists()
        anonymous = prefBool("pref_anon", false)
        loadBookmarks()
        val lastId = getSharedPreferences("mora_nora", MODE_PRIVATE)
            .getString("last_id", null)
        current = (SNS_LIST + customWebs + bookmarks).firstOrNull { it.id == lastId }
            ?: SNS_LIST[1]

        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }

        // ---------- Header ----------
        val bar = LinearLayout(this).apply {
            headerBar = this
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
                setPrefBool("pref_anon", anonymous)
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
        bar.addView(TextView(this).apply {
            text = "⋮"; textSize = 26f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); contentDescription = "Menu"
            isClickable = true; isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { showOverflowMenu() }
        })
        if (!prefBool("pref_toolbar", true)) bar.visibility = View.GONE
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
                javaScriptEnabled = prefBool("pref_js", true)
                domStorageEnabled = true
                databaseEnabled = true
                setSupportZoom(true)
                builtInZoomControls = prefBool("pref_zoom_controls", true)
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                textZoom = prefInt("zoom", 100)
                if (android.os.Build.VERSION.SDK_INT >= 26) {
                    safeBrowsingEnabled = prefBool("pref_safe", true)
                }
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, !prefBool("privacy_3p_cookies", false))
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
                    val host = request.url.host?.lowercase() ?: return null
                    val pageHost = runCatching { Uri.parse(view.url ?: "").host?.lowercase() }.getOrNull() ?: ""
                    val adHit = adblockOn() && !prefBool("adblock_off_$pageHost", false) &&
                        (RustCore.isAdHost(host) || domainHit(host, adDomains))
                    val trackerHit = privacyOn() &&
                        (domainHit(host, trackerDomains) || domainHit(host, knownTrackers))
                    return if (adHit || trackerHit) {
                        blockedCount++
                        WebResourceResponse(
                            "text/plain", "utf-8",
                            ByteArrayInputStream(ByteArray(0))
                        )
                    } else null
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView, request: WebResourceRequest
                ): Boolean {
                    var target = request.url.toString()
                    if (privacyOn() && prefBool("privacy_https", true) && target.startsWith("http://")) {
                        target = "https://" + target.removePrefix("http://")
                    }
                    if (privacyOn() && prefBool("privacy_tracking", true)) {
                        target = RustCore.cleanUrl(target)
                    }
                    if (target != request.url.toString()) {
                        view.loadUrl(target); return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView, url: String) {
                    injectCss(); injectExtensions(); applyDesktop()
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
        defaultUserAgent = web.settings.userAgentString
        applyDesktop()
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
        overlayHolder = FrameLayout(this).apply { layoutParams = FrameLayout.LayoutParams(-1, -1) }
        overlayRoot = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            visibility = View.GONE
            addView(View(this@MainActivity).apply {
                setBackgroundColor(Color.argb(150, 0, 0, 0))
                layoutParams = FrameLayout.LayoutParams(-1, -1)
                setOnClickListener { hideOverlay() }
            })
            addView(overlayHolder)
        }
        frame.addView(overlayRoot)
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
            overlayRoot.setPadding(l, t, r, b)
            insets
        }

        setContentView(frame)
        refreshAnon()
        val shortcutUrl = intent?.getStringExtra("open_url")
        if (!shortcutUrl.isNullOrBlank()) {
            subtitle.text = intent?.getStringExtra("open_name") ?: current.name
            web.loadUrl(shortcutUrl)
        } else select(current, load = true)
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
        val hidden = hiddenServices()
        SNS_LIST.filter { !hidden.contains(it.id) }
            .forEach { drawerList.addView(drawerRow(it, custom = false)) }
        if (bookmarks.isNotEmpty()) {
            drawerList.addView(sectionLabel("Bookmark"))
            bookmarks.forEach { drawerList.addView(drawerRow(it, custom = false)) }
        }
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


    // ---------- Prefs / extension state ----------
    private fun prefs() = getSharedPreferences("mora_nora", MODE_PRIVATE)
    private fun prefBool(key: String, def: Boolean): Boolean = prefs().getBoolean(key, def)
    private fun setPrefBool(key: String, v: Boolean) { prefs().edit().putBoolean(key, v).apply() }
    private fun prefStr(key: String, def: String): String = prefs().getString(key, def) ?: def
    private fun setPrefStr(key: String, v: String) { prefs().edit().putString(key, v).apply() }
    private fun prefInt(key: String, def: Int): Int = prefs().getInt(key, def)
    private fun setPrefInt(key: String, v: Int) { prefs().edit().putInt(key, v).apply() }
    private fun toast(msg: String) { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
    private fun currentUrl(): String = web.url ?: current.home
    private fun currentHost(): String = hostOf(currentUrl()).lowercase()
    private fun adblockOn(): Boolean = prefBool("ext_adblock", true)
    private fun privacyOn(): Boolean = prefBool("ext_privacy", true)
    private fun adblockSiteOn(): Boolean = adblockOn() && !prefBool("adblock_off_" + currentHost(), false)

    private fun domainHit(host: String, domains: Set<String>): Boolean {
        var h = host.lowercase()
        while (true) {
            if (domains.contains(h)) return true
            val dot = h.indexOf('.')
            if (dot < 0) return false
            h = h.substring(dot + 1)
            if (!h.contains('.')) return domains.contains(h)
        }
    }

    private fun loadDomainLists() {
        Thread {
            fun read(name: String): Set<String> {
                val f = java.io.File(filesDir, name)
                if (!f.exists()) return emptySet()
                return runCatching { f.readLines().map { it.trim().lowercase() }.filter { it.contains('.') }.toSet() }
                    .getOrDefault(emptySet())
            }
            adDomains = read("adblock_domains.txt")
            trackerDomains = read("privacy_domains.txt")
        }.start()
    }

    private fun updateDomainList(kind: String) {
        val isAd = kind == "adblock"
        val url = if (isAd) "https://easylist.to/easylist/easylist.txt"
        else "https://easylist.to/easylist/easyprivacy.txt"
        toast("Mengunduh " + if (isAd) "EasyList..." else "EasyPrivacy...")
        Thread {
            val result = runCatching {
                val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 20000; readTimeout = 30000
                    setRequestProperty("User-Agent", "MoraNora/0.1")
                }
                val domains = LinkedHashSet<String>()
                conn.inputStream.bufferedReader().useLines { lines ->
                    for (raw in lines) {
                        val line = raw.trim()
                        if (!line.startsWith("||")) continue
                        var d = line.substring(2)
                        val cut = d.indexOfFirst { it == '^' || it == '/' || it == '$' || it == ':' }
                        if (cut > 0) d = d.substring(0, cut)
                        d = d.trim().lowercase().trim('.')
                        if (d.contains('.') && !d.contains('*') && !d.contains(' ')) domains.add(d)
                        if (domains.size >= 150000) break
                    }
                }
                if (domains.isEmpty()) error("list kosong")
                java.io.File(filesDir, if (isAd) "adblock_domains.txt" else "privacy_domains.txt")
                    .writeText(domains.joinToString("\n"))
                if (isAd) adDomains = domains else trackerDomains = domains
                setPrefStr(kind + "_updated", java.text.SimpleDateFormat("dd MMM yyyy HH:mm", java.util.Locale("id", "ID")).format(java.util.Date()))
                domains.size
            }
            runOnUiThread {
                result.onSuccess { toast((if (isAd) "EasyList" else "EasyPrivacy") + " aktif: $it domain") }
                    .onFailure { toast("Gagal update list: " + (it.message ?: "jaringan")) }
                if (overlayRoot.visibility == View.VISIBLE) showExtensions()
            }
        }.start()
    }

    private fun injectExtensions() {
        val scripts = mutableListOf<String>()
        if (adblockSiteOn() && prefBool("adblock_cosmetic", true)) {
            scripts.add(
                "var s=document.createElement('style');s.textContent=" + JSONObject.quote(
                    "ins.adsbygoogle,iframe[src*='doubleclick'],iframe[src*='googlesyndication']," +
                    "[id^='google_ads'],[class*='ad-banner'],[class*='adsbygoogle']," +
                    "div[data-ad-slot],div[data-ad-client]{display:none!important}"
                ) + ";document.head&&document.head.appendChild(s);"
            )
        }
        if (privacyOn() && prefBool("privacy_referrer", true)) {
            scripts.add(
                "var m=document.createElement('meta');m.name='referrer';m.content='no-referrer';" +
                "document.head&&document.head.appendChild(m);"
            )
        }
        val host = currentHost()
        val css = prefStr("css_global", "") + "\n" + prefStr("css_host_$host", "")
        if (css.isNotBlank()) {
            scripts.add(
                "var u=document.createElement('style');u.textContent=" + JSONObject.quote(css) +
                ";document.head&&document.head.appendChild(u);"
            )
        }
        val userJs = prefStr("js_global", "") + "\n" + prefStr("js_host_$host", "")
        if (userJs.isNotBlank()) scripts.add(userJs)
        if (scripts.isNotEmpty()) {
            web.evaluateJavascript("(function(){try{" + scripts.joinToString("\n") + "}catch(e){}})()", null)
        }
    }

    // ---------- Overlay panel ----------
    private fun showOverlay(panel: View, rightTop: Boolean = false) {
        overlayHolder.removeAllViews()
        val lp = if (rightTop) {
            FrameLayout.LayoutParams(
                minOf(dp(360), (resources.displayMetrics.widthPixels * 0.92f).toInt()), -2,
                Gravity.TOP or Gravity.END
            ).apply { topMargin = dp(8); marginEnd = dp(8) }
        } else FrameLayout.LayoutParams(-1, -1)
        overlayHolder.addView(panel, lp)
        overlayRoot.visibility = View.VISIBLE
    }

    private fun hideOverlay() {
        overlayRoot.visibility = View.GONE
        overlayHolder.removeAllViews()
    }

    private fun panelShell(titleText: String, back: (() -> Unit)?): Pair<LinearLayout, LinearLayout> {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(12), dp(16), dp(10))
        }
        head.addView(TextView(this).apply {
            text = if (back == null) "✕" else "‹"
            textSize = 24f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = pill(Color.rgb(24, 24, 24))
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
            setOnClickListener { if (back == null) hideOverlay() else back.invoke() }
        })
        head.addView(TextView(this).apply {
            text = titleText; textSize = 21f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE); setPadding(dp(14), 0, 0, 0)
        })
        shell.addView(head)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(24))
        }
        shell.addView(ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            addView(body)
        })
        return Pair(shell, body)
    }

    private fun menuRow(icon: String, label: String, value: String? = null, click: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            setPadding(dp(14), 0, dp(14), 0)
            layoutParams = LinearLayout.LayoutParams(-1, dp(54))
            setOnClickListener { click() }
        }
        row.addView(TextView(this).apply {
            text = icon; textSize = 19f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(34), dp(44))
        })
        row.addView(TextView(this).apply {
            text = label; textSize = 16f; setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        if (value != null) row.addView(TextView(this).apply {
            text = value; textSize = 13f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(190, 190, 190))
            background = pill(Color.TRANSPARENT, Color.rgb(70, 70, 70))
            setPadding(dp(12), dp(5), dp(12), dp(5))
        })
        return row
    }

    private fun settingRow(icon: String, titleText: String, desc: String, value: String? = null, click: () -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; isFocusable = true
            background = rounded(Color.rgb(20, 20, 20), 18)
            setPadding(dp(14), dp(13), dp(12), dp(13))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(2) }
            setOnClickListener { click() }
        }
        row.addView(TextView(this).apply {
            text = icon; textSize = 19f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            background = pill(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        })
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        texts.addView(TextView(this).apply {
            text = titleText; textSize = 16f; setTextColor(Color.WHITE)
        })
        texts.addView(TextView(this).apply {
            text = desc; textSize = 13f; setTextColor(Color.rgb(155, 155, 155))
        })
        row.addView(texts)
        if (value != null) row.addView(TextView(this).apply {
            text = value; textSize = 12f; setTextColor(Color.rgb(160, 160, 160))
            setPadding(0, 0, dp(6), 0)
        })
        row.addView(TextView(this).apply {
            text = "›"; textSize = 24f; setTextColor(Color.rgb(150, 150, 150))
        })
        return row
    }

    private fun toggleRow(titleText: String, desc: String, key: String, def: Boolean,
                          refresh: () -> Unit, onChange: (Boolean) -> Unit = {}): LinearLayout {
        val on = prefBool(key, def)
        return settingRow(if (on) "●" else "○", titleText, desc, if (on) "On" else "Off") {
            val next = !prefBool(key, def)
            setPrefBool(key, next); onChange(next); refresh()
        }
    }

    private fun actionButton(label: String, primary: Boolean = false, click: () -> Unit): TextView =
        TextView(this).apply {
            text = label; textSize = 15f; gravity = Gravity.CENTER
            if (primary) typeface = Typeface.DEFAULT_BOLD
            setTextColor(if (primary) Color.BLACK else Color.WHITE)
            background = if (primary) pill(Color.WHITE) else pill(Color.TRANSPARENT, Color.rgb(80, 80, 80))
            isClickable = true; isFocusable = true
            layoutParams = LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(10) }
            setOnClickListener { click() }
        }

    private fun inputDialog(titleText: String, hint: String, initial: String, multiline: Boolean = false,
                            onSave: (String) -> Unit) {
        val input = EditText(this).apply {
            this.hint = hint; setText(initial); setSelection(text.length)
            setTextColor(Color.WHITE); setHintTextColor(Color.rgb(130, 130, 130))
            if (multiline) {
                minLines = 6; gravity = Gravity.TOP
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            } else {
                setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(6), dp(20), 0)
            addView(input)
        }
        AlertDialog.Builder(this).setTitle(titleText).setView(box)
            .setNegativeButton("Batal", null)
            .setPositiveButton("Simpan") { _, _ -> onSave(input.text.toString()) }
            .show()
    }

    // ---------- Menu ⋮ (seperti screenshot) ----------
    private fun showOverflowMenu() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(22, 22, 22), 20, Color.rgb(48, 48, 48))
            setPadding(0, dp(8), 0, dp(8))
            elevation = dp(14).toFloat()
        }
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(list); panel.addView(scroll)
        fun add(row: View) { list.addView(row) }
        add(menuRow("↻", "Reload") { hideOverlay(); web.reload() })
        add(menuRow("↑", "Scroll to top") {
            hideOverlay(); web.evaluateJavascript("window.scrollTo(0,0)", null)
        })
        add(menuRow("◎", "Open URL") { hideOverlay(); showOpenUrl() })
        val desktop = prefBool("desktop_" + currentHost(), prefBool("desktop_default", false))
        add(menuRow("▭", "Desktop site", if (desktop) "On" else "Off") {
            setPrefBool("desktop_" + currentHost(), !desktop)
            applyDesktop(); hideOverlay(); web.reload()
        })
        add(menuRow("⛨", "Block ads on this site", if (adblockSiteOn()) "On" else "Off") {
            setPrefBool("adblock_off_" + currentHost(), adblockSiteOn())
            toast(if (adblockSiteOn()) "AdBlock nyala di situs ini" else "AdBlock mati di situs ini")
            showOverflowMenu()
        })
        add(menuRow("⌕", "Zoom", prefInt("zoom", 100).toString() + "%") { showZoom() })
        add(menuRow("⚑", "Add bookmark") { hideOverlay(); addBookmark() })
        add(menuRow("↗", "Share") { hideOverlay(); shareCurrent() })
        add(menuRow("⇱", "Add to Home screen") { hideOverlay(); addHomeShortcut() })
        list.addView(divider())
        add(menuRow("▣", "Extensions") { showExtensions() })
        add(menuRow("⚒", "Tools") { showTools("download") })
        add(menuRow("⚙", "Settings") { showSettings() })
        showOverlay(panel, rightTop = true)
    }

    private fun showOpenUrl() {
        inputDialog("Open URL / Search", "Alamat web atau kata cari", currentUrl()) { raw ->
            val url = normalizeUrl(raw)
            if (url != null) web.loadUrl(url) else {
                val provider = prefStr("search_provider", "DuckDuckGo")
                val base = when (provider) {
                    "Google" -> "https://www.google.com/search?q="
                    "Bing" -> "https://www.bing.com/search?q="
                    "Brave" -> "https://search.brave.com/search?q="
                    else -> "https://duckduckgo.com/?q="
                }
                web.loadUrl(base + Uri.encode(raw.trim()))
            }
        }
    }

    private fun showZoom() {
        val values = intArrayOf(50, 75, 100, 125, 150, 200)
        AlertDialog.Builder(this).setTitle("Zoom")
            .setItems(values.map { "$it%" }.toTypedArray()) { _, which ->
                setPrefInt("zoom", values[which]); web.settings.textZoom = values[which]
                showOverflowMenu()
            }.show()
    }

    private fun shareCurrent() {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, web.title ?: current.name)
            putExtra(Intent.EXTRA_TEXT, currentUrl())
        }
        startActivity(Intent.createChooser(send, "Share"))
    }

    private fun addHomeShortcut() {
        if (android.os.Build.VERSION.SDK_INT < 26) { toast("Tidak didukung Android ini"); return }
        val manager = getSystemService(ShortcutManager::class.java)
        if (manager == null || !manager.isRequestPinShortcutSupported) {
            toast("Launcher tidak mendukung shortcut"); return
        }
        val intent = Intent(this, MainActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            putExtra("open_url", currentUrl())
            putExtra("open_name", web.title ?: current.name)
        }
        val info = ShortcutInfo.Builder(this, "mora_" + currentHost().hashCode())
            .setShortLabel((web.title ?: current.name).take(24))
            .setIcon(Icon.createWithResource(this, R.drawable.ic_launcher_foreground))
            .setIntent(intent).build()
        manager.requestPinShortcut(info, null)
    }

    private fun applyDesktop() {
        val desktop = prefBool("desktop_" + currentHost(), prefBool("desktop_default", false))
        web.settings.userAgentString = if (desktop)
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
        else defaultUserAgent
        web.settings.loadWithOverviewMode = true
        web.settings.useWideViewPort = true
    }

    // ---------- Bookmarks ----------
    private fun loadBookmarks() {
        bookmarks.clear()
        runCatching {
            val arr = JSONArray(prefStr("bookmarks", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                bookmarks.add(Sns(o.getString("id"), o.getString("name"), o.getString("home")))
            }
        }
    }

    private fun saveBookmarks() {
        val arr = JSONArray()
        bookmarks.forEach { b -> arr.put(JSONObject().put("id", b.id).put("name", b.name).put("home", b.home)) }
        setPrefStr("bookmarks", arr.toString())
    }

    private fun addBookmark() {
        val url = currentUrl()
        if (bookmarks.any { it.home == url }) { toast("Sudah ada di bookmark"); return }
        bookmarks.add(Sns("bm:" + System.currentTimeMillis(), web.title?.takeIf { it.isNotBlank() } ?: currentHost(), url))
        saveBookmarks(); rebuildDrawer(); toast("Bookmark ditambah")
    }

    // ---------- Extensions AdBlock + Privacy ----------
    private fun showExtensions() {
        val (shell, body) = panelShell("Extensions") { showSettings() }
        body.addView(sectionLabel("AdBlock"))
        body.addView(toggleRow("AdBlock", "Blokir domain iklan EasyList + host bawaan Rust",
            "ext_adblock", true, { showExtensions() }))
        body.addView(toggleRow("Cosmetic filtering", "Sembunyikan slot iklan di halaman",
            "adblock_cosmetic", true, { showExtensions() }) { injectExtensions() })
        body.addView(settingRow("⛨", "Block ads on this site", currentHost(),
            if (adblockSiteOn()) "On" else "Off") {
            setPrefBool("adblock_off_" + currentHost(), adblockSiteOn()); showExtensions()
        })
        body.addView(actionButton("Update EasyList", primary = true) { updateDomainList("adblock") })
        body.addView(TextView(this).apply {
            text = "Domain EasyList: " + adDomains.size + " • Diblokir sesi ini: " + blockedCount +
                "\nUpdate terakhir: " + prefStr("adblock_updated", "belum pernah")
            textSize = 13f; setTextColor(Color.rgb(155, 155, 155)); setPadding(dp(6), dp(12), dp(6), 0)
        })
        body.addView(sectionLabel("Privacy"))
        body.addView(toggleRow("Privacy", "Blokir tracker EasyPrivacy + parameter tracking",
            "ext_privacy", true, { showExtensions() }))
        body.addView(toggleRow("Buang parameter tracking", "utm_*, fbclid, gclid, si, feature",
            "privacy_tracking", true, { showExtensions() }))
        body.addView(toggleRow("Blokir cookie pihak ketiga", "Cookie lintas situs dimatikan",
            "privacy_3p_cookies", false, { showExtensions() }) { on ->
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, !on)
        })
        body.addView(toggleRow("HTTPS upgrade", "http:// otomatis jadi https://",
            "privacy_https", true, { showExtensions() }))
        body.addView(toggleRow("Referrer protection", "Situs tidak menerima referrer",
            "privacy_referrer", true, { showExtensions() }) { injectExtensions() })
        body.addView(toggleRow("Hapus cookie saat keluar", "Logout semua situs saat app ditutup",
            "privacy_clear_exit", false, { showExtensions() }))
        body.addView(actionButton("Update EasyPrivacy", primary = true) { updateDomainList("privacy") })
        body.addView(TextView(this).apply {
            text = "Domain EasyPrivacy: " + trackerDomains.size +
                "\nUpdate terakhir: " + prefStr("privacy_updated", "belum pernah") +
                "\nTracker bawaan tetap aktif walau list belum diunduh."
            textSize = 13f; setTextColor(Color.rgb(155, 155, 155)); setPadding(dp(6), dp(12), dp(6), 0)
        })
        showOverlay(shell)
    }

    // ---------- Tools: Download / Site Data ----------
    private fun showTools(tab: String) {
        toolsTab = tab
        val (shell, body) = panelShell("Tools") { showOverflowMenu() }
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(Color.rgb(24, 24, 24), 14)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(-1, dp(52)).apply { bottomMargin = dp(16) }
        }
        listOf("download" to "Download", "sitedata" to "Site Data").forEach { (id, label) ->
            tabs.addView(TextView(this).apply {
                text = label; textSize = 15f; gravity = Gravity.CENTER
                val active = toolsTab == id
                if (active) typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (active) Color.BLACK else Color.WHITE)
                background = if (active) pill(Color.WHITE) else pill(Color.TRANSPARENT)
                isClickable = true
                layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
                setOnClickListener { showTools(id) }
            })
        }
        body.addView(tabs)
        if (tab == "download") buildDownloadTab(body) else buildSiteDataTab(body)
        showOverlay(shell)
    }

    private fun labeledInput(label: String, hint: String, initial: String): Pair<LinearLayout, EditText> {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = label; textSize = 13f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.rgb(170, 170, 170)); setPadding(0, dp(10), 0, dp(6))
        })
        val input = EditText(this).apply {
            this.hint = hint; setText(initial)
            setTextColor(Color.WHITE); setHintTextColor(Color.rgb(120, 120, 120))
            background = rounded(Color.rgb(16, 16, 16), 12, Color.rgb(60, 60, 60))
            setPadding(dp(14), dp(12), dp(14), dp(12)); setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        box.addView(input)
        return Pair(box, input)
    }

    private fun panelTitle(text: String): TextView = TextView(this).apply {
        this.text = text; textSize = 19f; typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE); setPadding(0, dp(14), 0, dp(4))
    }

    private fun panelDesc(text: String): TextView = TextView(this).apply {
        this.text = text; textSize = 14f; setTextColor(Color.rgb(165, 165, 165))
        setPadding(0, 0, 0, dp(6))
    }

    private fun buildDownloadTab(body: LinearLayout) {
        body.addView(panelTitle("Download video"))
        body.addView(panelDesc("Support Facebook, Instagram, TikTok and X"))
        val (box1, urlInput) = labeledInput("URL", "https://www.instagram.com/:user/reel/:id", currentUrl())
        body.addView(box1)
        body.addView(actionButton("Download", primary = true) {
            val u = normalizeUrl(urlInput.text.toString())
            if (u == null) toast("URL tidak valid") else downloadVideo(u)
        })
        body.addView(divider().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(22)
        })
        body.addView(panelTitle("Download video on cobalt.tools"))
        val (box2, cobaltInput) = labeledInput("URL", "post or reel url", currentUrl())
        body.addView(box2)
        body.addView(actionButton("Open") {
            val clip = getSystemService(ClipboardManager::class.java)
            clip?.setPrimaryClip(ClipData.newPlainText("url", cobaltInput.text.toString()))
            hideOverlay(); web.loadUrl("https://cobalt.tools/")
            toast("URL disalin, tempel di cobalt.tools")
        })
        body.addView(panelDesc("Download langsung dicoba dari halaman publik; video privat/login bisa gagal, pakai cobalt sebagai cadangan."))
    }

    private fun enqueueDownload(url: String, name: String) {
        runCatching {
            val req = DownloadManager.Request(Uri.parse(url))
                .setTitle(name)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            val cookie = CookieManager.getInstance().getCookie(url)
            if (!cookie.isNullOrBlank()) req.addRequestHeader("Cookie", cookie)
            (getSystemService(DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
            toast("Mengunduh $name")
        }.onFailure { toast("Download gagal: " + (it.message ?: "")) }
    }

    private fun downloadVideo(pageUrl: String) {
        val lower = pageUrl.lowercase()
        if (lower.contains(".mp4") || lower.contains(".webm") || lower.contains(".mov")) {
            enqueueDownload(pageUrl, hostOf(pageUrl) + "-" + System.currentTimeMillis() + ".mp4"); return
        }
        toast("Mencari video...")
        Thread {
            val found = runCatching {
                val conn = (java.net.URL(pageUrl).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = 20000; readTimeout = 30000; instanceFollowRedirects = true
                    setRequestProperty("User-Agent",
                        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
                    CookieManager.getInstance().getCookie(pageUrl)?.let { setRequestProperty("Cookie", it) }
                }
                val html = conn.inputStream.bufferedReader().readText().take(3000000)
                val patterns = listOf(
                    Regex("""property="og:video(?::secure_url)?"\s+content="([^"]+)""""),
                    Regex("""name="twitter:player:stream"\s+content="([^"]+)""""),
                    Regex(""""playable_url(?:_quality_hd)?"\s*:\s*"([^"]+)""""),
                    Regex(""""video_versions"\s*:\s*\[\{"type":\d+,"url":"([^"]+)""""),
                    Regex(""""(?:contentUrl|downloadAddr|playAddr)"\s*:\s*"([^"]+)""""),
                    Regex("""https:[^"'\\ ]+\.mp4[^"'\\ ]*""")
                )
                var hit: String? = null
                for (p in patterns) {
                    val m = p.find(html) ?: continue
                    hit = if (m.groupValues.size > 1) m.groupValues[1] else m.value
                    break
                }
                hit?.replace("\\/", "/")?.replace("\\u0026", "&")?.replace("&amp;", "&")
            }.getOrNull()
            runOnUiThread {
                if (found.isNullOrBlank() || !found.startsWith("http")) {
                    toast("Video tidak ketemu, coba cobalt.tools")
                } else {
                    enqueueDownload(found, hostOf(pageUrl) + "-" + System.currentTimeMillis() + ".mp4")
                }
            }
        }.start()
    }

    private fun buildSiteDataTab(body: LinearLayout) {
        body.addView(panelTitle("Export current site cookies"))
        body.addView(panelDesc("Save cookies for the current site as a cookies.txt file."))
        body.addView(actionButton("Export cookies.txt", primary = true) { exportCookies() })
        body.addView(divider().apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(22) })
        body.addView(panelTitle("Inject Cookie"))
        body.addView(panelDesc("Paste a Cookie header from another browser to restore a session manually."))
        body.addView(actionButton("Inject cookie") {
            inputDialog("Inject Cookie", "name=value; name2=value2", "") { header ->
                if (header.isBlank()) { toast("Cookie kosong"); return@inputDialog }
                val cm = CookieManager.getInstance()
                header.split(';').map { it.trim() }.filter { it.contains('=') }.forEach { pair ->
                    cm.setCookie(currentUrl(), pair + "; Path=/")
                }
                cm.flush(); toast("Cookie dipasang"); web.reload()
            }
        })
        body.addView(divider().apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(22) })
        body.addView(panelTitle("Clear site data"))
        body.addView(panelDesc("Clear cookies and browsing data for the current site and profile."))
        body.addView(actionButton("Clear site data") {
            AlertDialog.Builder(this).setTitle("Clear site data?")
                .setMessage(currentHost() + " akan logout dan cache situs ini dibersihkan.")
                .setNegativeButton("Batal", null)
                .setPositiveButton("Clear") { _, _ -> clearSiteData() }
                .show()
        })
    }

    private fun exportCookies() {
        val host = currentHost()
        val raw = CookieManager.getInstance().getCookie(currentUrl()).orEmpty()
        if (raw.isBlank()) { toast("Tidak ada cookie di situs ini"); return }
        val sb = StringBuilder("# Netscape HTTP Cookie File\n# MoraNora export $host\n")
        raw.split(';').map { it.trim() }.filter { it.contains('=') }.forEach { pair ->
            val name = pair.substringBefore('='); val value = pair.substringAfter('=')
            sb.append(".").append(host).append("\tTRUE\t/\t")
                .append(if (currentUrl().startsWith("https")) "TRUE" else "FALSE")
                .append("\t0\t").append(name).append("\t").append(value).append("\n")
        }
        pendingExportText = sb.toString()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "text/plain"
            putExtra(Intent.EXTRA_TITLE, "cookies.txt")
        }
        startActivityForResult(intent, REQ_EXPORT_COOKIES)
    }

    private fun clearSiteData() {
        val host = currentHost(); val cm = CookieManager.getInstance()
        val raw = cm.getCookie(currentUrl()).orEmpty()
        raw.split(';').map { it.trim().substringBefore('=') }.filter { it.isNotEmpty() }.forEach { name ->
            listOf(host, ".$host").forEach { domain ->
                cm.setCookie(currentUrl(), "$name=; Domain=$domain; Path=/; Max-Age=0")
            }
        }
        cm.flush()
        runCatching { WebStorage.getInstance().deleteOrigin(Uri.parse(currentUrl()).scheme + "://" + host) }
        web.clearCache(true); web.clearHistory()
        toast("Data $host dibersihkan"); hideOverlay(); web.reload()
    }

    // ---------- Settings (seperti screenshot) ----------
    private fun showSettings() {
        val (shell, body) = panelShell("Settings", null)
        body.addView(sectionLabel("General"))
        body.addView(settingRow("☰", "Preferences", "Feature toggles.") { showPreferences() })
        body.addView(settingRow("◐", "Appearance", "Theme and toolbar settings.", "AMOLED") { showAppearance() })
        body.addView(settingRow("▦", "Services", "Manage built-in services.") { showServices() })
        body.addView(settingRow("✎", "User Styles & Scripts", "Customize any website with CSS or JavaScript.") { showStyles() })
        body.addView(settingRow("⧗", "Usage limits", "Set daily time limits for selected services or the whole app.") { showUsage() })
        body.addView(sectionLabel("Extensions"))
        body.addView(settingRow("⛨", "AdBlock", "EasyList, cosmetic filtering, per-site toggle.",
            if (adblockOn()) "On" else "Off") { showExtensions() })
        body.addView(settingRow("◉", "Privacy", "EasyPrivacy, tracking, cookie, HTTPS upgrade.",
            if (privacyOn()) "On" else "Off") { showExtensions() })
        body.addView(sectionLabel("Accounts & Data"))
        body.addView(settingRow("◎", "Profiles & Sessions", "Multiple accounts with separate cookies and browsing state.") { showProfiles() })
        body.addView(settingRow("⚑", "Bookmarks", "Manage pinned websites.") { showBookmarks() })
        body.addView(settingRow("⌕", "Search", "Manage search providers.", prefStr("search_provider", "DuckDuckGo")) { showSearch() })
        body.addView(settingRow("↻", "Sync", "Bookmarks and settings sync across devices.", "LOCAL") { showSync() })
        body.addView(settingRow("⤓", "Backup", "Export or restore settings, bookmarks and user styles.") { showSync() })
        body.addView(sectionLabel("About"))
        body.addView(settingRow("ⓘ", "About", "Version info, source code, and support links.", "v0.1.0-mora.4") { showAbout() })
        body.addView(settingRow("☷", "Changelog", "Recent releases and fixes from GitHub.") { showChangelog() })
        showOverlay(shell)
    }

    private fun showPreferences() {
        val (shell, body) = panelShell("Preferences") { showSettings() }
        body.addView(toggleRow("Mode anonim", "Sembunyikan prompt login / buka aplikasi", "pref_anon", false,
            { showPreferences() }) { on -> anonymous = on; refreshAnon(); injectCss() })
        body.addView(toggleRow("JavaScript", "Matikan hanya bila situs bermasalah", "pref_js", true,
            { showPreferences() }) { on -> web.settings.javaScriptEnabled = on; web.reload() })
        body.addView(toggleRow("Desktop site default", "Semua situs dibuka versi desktop", "desktop_default", false,
            { showPreferences() }) { applyDesktop(); web.reload() })
        body.addView(toggleRow("Zoom controls", "Cubit untuk zoom halaman", "pref_zoom_controls", true,
            { showPreferences() }) { on -> web.settings.builtInZoomControls = on })
        body.addView(toggleRow("Safe Browsing", "Peringatan situs berbahaya dari WebView", "pref_safe", true,
            { showPreferences() }) { on ->
            if (android.os.Build.VERSION.SDK_INT >= 26) web.settings.safeBrowsingEnabled = on
        })
        body.addView(settingRow("⌕", "Zoom", "Ukuran teks halaman", prefInt("zoom", 100).toString() + "%") { showZoom() })
        showOverlay(shell)
    }

    private fun showAppearance() {
        val (shell, body) = panelShell("Appearance") { showSettings() }
        body.addView(settingRow("◐", "Theme", "Hitam pekat hemat baterai OLED", "AMOLED") {
            toast("Tema AMOLED hitam-putih aktif")
        })
        body.addView(toggleRow("Toolbar atas", "Sembunyikan header, drawer tetap dari tepi kiri", "pref_toolbar", true,
            { showAppearance() }) { on -> headerBar.visibility = if (on) View.VISIBLE else View.GONE })
        body.addView(settingRow("⌕", "Zoom default", "Ukuran teks halaman", prefInt("zoom", 100).toString() + "%") { showZoom() })
        showOverlay(shell)
    }

    private fun hiddenServices(): MutableSet<String> =
        prefStr("hidden_services", "").split(',').filter { it.isNotBlank() }.toMutableSet()

    private fun showServices() {
        val (shell, body) = panelShell("Services") { showSettings() }
        body.addView(panelDesc("Matikan layanan untuk menyembunyikannya dari drawer."))
        val hidden = hiddenServices()
        SNS_LIST.forEach { site ->
            val visible = !hidden.contains(site.id)
            body.addView(settingRow(site.name.first().uppercase(), site.name, hostOf(site.home),
                if (visible) "On" else "Off") {
                val set = hiddenServices()
                if (set.contains(site.id)) set.remove(site.id) else set.add(site.id)
                setPrefStr("hidden_services", set.joinToString(","))
                rebuildDrawer(); showServices()
            })
        }
        showOverlay(shell)
    }

    private fun showStyles() {
        val (shell, body) = panelShell("User Styles & Scripts") { showSettings() }
        val host = currentHost()
        body.addView(panelDesc("CSS/JS diterapkan sesudah halaman selesai dimuat."))
        body.addView(actionButton("CSS global") {
            inputDialog("CSS global", "body{background:#000!important}", prefStr("css_global", ""), multiline = true) {
                setPrefStr("css_global", it); injectExtensions(); toast("CSS global disimpan")
            }
        })
        body.addView(actionButton("CSS untuk $host") {
            inputDialog("CSS $host", "/* css situs ini */", prefStr("css_host_$host", ""), multiline = true) {
                setPrefStr("css_host_$host", it); injectExtensions(); toast("CSS situs disimpan")
            }
        })
        body.addView(actionButton("JavaScript global") {
            inputDialog("JavaScript global", "console.log('MoraNora')", prefStr("js_global", ""), multiline = true) {
                setPrefStr("js_global", it); toast("JS global disimpan")
            }
        })
        body.addView(actionButton("JavaScript untuk $host") {
            inputDialog("JavaScript $host", "// script situs ini", prefStr("js_host_$host", ""), multiline = true) {
                setPrefStr("js_host_$host", it); toast("JS situs disimpan")
            }
        })
        showOverlay(shell)
    }

    private fun usageKey(host: String): String {
        val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
        return "usage_${day}_$host"
    }

    private fun showUsage() {
        val (shell, body) = panelShell("Usage limits") { showSettings() }
        val host = currentHost()
        val usedMin = prefInt(usageKey(host), 0) / 60
        val usedAll = prefInt(usageKey("all"), 0) / 60
        body.addView(panelDesc("Hari ini: $host $usedMin menit • semua situs $usedAll menit. 0 = tanpa batas."))
        body.addView(actionButton("Batas $host: " + prefInt("limit_$host", 0) + " menit/hari") {
            inputDialog("Batas $host", "Menit per hari, 0 = bebas", prefInt("limit_$host", 0).toString()) {
                setPrefInt("limit_$host", it.trim().toIntOrNull()?.coerceIn(0, 1440) ?: 0); showUsage()
            }
        })
        body.addView(actionButton("Batas semua situs: " + prefInt("limit_all", 0) + " menit/hari") {
            inputDialog("Batas semua situs", "Menit per hari, 0 = bebas", prefInt("limit_all", 0).toString()) {
                setPrefInt("limit_all", it.trim().toIntOrNull()?.coerceIn(0, 1440) ?: 0); showUsage()
            }
        })
        showOverlay(shell)
    }

    private fun tickUsage() {
        val host = currentHost()
        setPrefInt(usageKey(host), prefInt(usageKey(host), 0) + 30)
        setPrefInt(usageKey("all"), prefInt(usageKey("all"), 0) + 30)
        val limitHost = prefInt("limit_$host", 0)
        val limitAll = prefInt("limit_all", 0)
        val overHost = limitHost > 0 && prefInt(usageKey(host), 0) >= limitHost * 60
        val overAll = limitAll > 0 && prefInt(usageKey("all"), 0) >= limitAll * 60
        if ((overHost || overAll) && !usageWarned) {
            usageWarned = true
            AlertDialog.Builder(this).setTitle("Batas waktu tercapai")
                .setMessage(if (overHost) "$host sudah $limitHost menit hari ini." else "Semua situs sudah $limitAll menit hari ini.")
                .setPositiveButton("Tutup app") { _, _ -> finish() }
                .setNegativeButton("Tetap lanjut", null).show()
        }
    }

    private fun profileNames(): MutableList<String> {
        val list = mutableListOf("Utama")
        runCatching {
            val arr = JSONArray(prefStr("profiles", "[]"))
            for (i in 0 until arr.length()) {
                val n = arr.getString(i)
                if (n != "Utama" && !list.contains(n)) list.add(n)
            }
        }
        return list
    }

    private fun showProfiles() {
        val (shell, body) = panelShell("Profiles & Sessions") { showSettings() }
        val active = prefStr("active_profile", "Utama")
        body.addView(panelDesc("Tiap profil cookie dan storage terpisah. Ganti profil me-restart app."))
        profileNames().forEach { name ->
            body.addView(settingRow("○", name, if (name == active) "Profil aktif" else "Ketuk untuk pakai",
                if (name == active) "●" else "") {
                if (name != active) {
                    setPrefStr("active_profile", name)
                    toast("Profil $name, app restart")
                    recreate()
                }
            })
        }
        body.addView(actionButton("+ Tambah Profil", primary = true) {
            inputDialog("Tambah Profil", "Nama profil, contoh: Kerja", "") { raw ->
                val name = raw.trim().replace(Regex("[^A-Za-z0-9 _-]"), "")
                if (name.isBlank()) { toast("Nama tidak valid"); return@inputDialog }
                val names = profileNames()
                if (!names.contains(name)) names.add(name)
                setPrefStr("profiles", JSONArray(names).toString())
                showProfiles()
            }
        })
        showOverlay(shell)
    }

    private fun showBookmarks() {
        val (shell, body) = panelShell("Bookmarks") { showSettings() }
        if (bookmarks.isEmpty()) body.addView(panelDesc("Belum ada bookmark."))
        bookmarks.toList().forEach { b ->
            body.addView(settingRow("⚑", b.name, hostOf(b.home)) {
                hideOverlay(); select(b, load = true)
            })
            body.addView(actionButton("Hapus: " + b.name) {
                bookmarks.removeAll { it.id == b.id }; saveBookmarks(); rebuildDrawer(); showBookmarks()
            })
        }
        body.addView(actionButton("+ Bookmark halaman ini", primary = true) {
            addBookmark(); showBookmarks()
        })
        showOverlay(shell)
    }

    private fun showSearch() {
        val (shell, body) = panelShell("Search") { showSettings() }
        val active = prefStr("search_provider", "DuckDuckGo")
        listOf("DuckDuckGo", "Google", "Bing", "Brave").forEach { name ->
            body.addView(settingRow("⌕", name, "Mesin pencari Open URL", if (name == active) "●" else "") {
                setPrefStr("search_provider", name); showSearch()
            })
        }
        body.addView(actionButton("Cari sekarang", primary = true) { hideOverlay(); showOpenUrl() })
        showOverlay(shell)
    }

    private fun showSync() {
        val (shell, body) = panelShell("Sync & Backup") { showSettings() }
        body.addView(panelDesc("Sync lokal lewat file: ekspor di HP ini, impor di perangkat lain. Tidak ada server/cloud Mora."))
        body.addView(actionButton("Export backup", primary = true) { exportBackup() })
        body.addView(actionButton("Import backup") {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            }
            startActivityForResult(intent, REQ_IMPORT_BACKUP)
        })
        showOverlay(shell)
    }

    private fun exportBackup() {
        val root = JSONObject()
        val p = JSONObject()
        prefs().all.forEach { (k, v) ->
            p.put(k, JSONObject().put("t", v?.javaClass?.simpleName ?: "String").put("v", v?.toString() ?: ""))
        }
        root.put("app", "MoraNora").put("version", "0.1.0-mora.4").put("prefs", p)
        pendingExportText = root.toString(2)
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "moranora-backup.json")
        }
        startActivityForResult(intent, REQ_EXPORT_BACKUP)
    }

    private fun importBackup(text: String) {
        runCatching {
            val p = JSONObject(text).getJSONObject("prefs")
            val editor = prefs().edit()
            val keys = p.keys()
            while (keys.hasNext()) {
                val k = keys.next(); val o = p.getJSONObject(k)
                when (o.optString("t")) {
                    "Boolean" -> editor.putBoolean(k, o.optString("v").toBoolean())
                    "Integer" -> editor.putInt(k, o.optString("v").toIntOrNull() ?: 0)
                    "Long" -> editor.putLong(k, o.optString("v").toLongOrNull() ?: 0L)
                    "Float" -> editor.putFloat(k, o.optString("v").toFloatOrNull() ?: 0f)
                    else -> editor.putString(k, o.optString("v"))
                }
            }
            editor.apply()
            loadCustomWebs(); loadBookmarks(); rebuildDrawer()
            toast("Backup diimpor, restart app untuk profil")
        }.onFailure { toast("File backup tidak valid") }
    }

    private fun showAbout() {
        val (shell, body) = panelShell("About") { showSettings() }
        body.addView(panelTitle("MoraNora v0.1.0-mora.4"))
        body.addView(panelDesc(
            "SNS browser AMOLED hitam-putih, Rust core + WebView.\n" +
            "Clone fitur Nora (nonbili/Nora v0.9.10, AGPL-3.0), kode ditulis ulang.\n" +
            "Extension AdBlock EasyList + Privacy EasyPrivacy.\n" +
            "Profil aktif: " + prefStr("active_profile", "Utama") +
            " • Diblokir sesi ini: " + blockedCount
        ))
        body.addView(actionButton("GitHub MoraNora", primary = true) {
            hideOverlay(); web.loadUrl("https://github.com/mirkov888/MoraNora")
        })
        body.addView(actionButton("GitHub Nora upstream") {
            hideOverlay(); web.loadUrl("https://github.com/nonbili/Nora")
        })
        showOverlay(shell)
    }

    private fun showChangelog() {
        val (shell, body) = panelShell("Changelog") { showSettings() }
        body.addView(panelDesc(
            "mora.4 — Menu ⋮ seperti Nora, Tools Download/Site Data, Settings lengkap, " +
            "extension AdBlock + Privacy, bookmark, profil terpisah, user CSS/JS, usage limits, backup.\n\n" +
            "mora.3 — Drawer pilih web + tambah web sendiri.\n" +
            "mora.2 — Fix UI insets, header rapi, chip SNS.\n" +
            "mora.1 — Shell awal 12 SNS, Rust core, AMOLED, icon pesut tengkorak koboy."
        ))
        showOverlay(shell)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_EXPORT_COOKIES, REQ_EXPORT_BACKUP -> runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(pendingExportText.toByteArray()) }
                toast("File disimpan")
            }.onFailure { toast("Gagal simpan file") }
            REQ_IMPORT_BACKUP -> runCatching {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                importBackup(text)
            }.onFailure { toast("Gagal baca file") }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        val url = intent?.getStringExtra("open_url")
        if (!url.isNullOrBlank() && ::web.isInitialized) web.loadUrl(url)
    }

    override fun onResume() {
        super.onResume()
        usageHandler.removeCallbacks(usageRunnable)
        usageHandler.postDelayed(usageRunnable, 30000)
    }

    override fun onPause() {
        usageHandler.removeCallbacks(usageRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        if (prefBool("privacy_clear_exit", false)) {
            runCatching {
                CookieManager.getInstance().removeAllCookies(null)
                CookieManager.getInstance().flush()
            }
        }
        super.onDestroy()
    }


    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            overlayRoot.visibility == View.VISIBLE -> hideOverlay()
            drawerOpen -> closeDrawer()
            web.canGoBack() -> web.goBack()
            else -> super.onBackPressed()
        }
    }
}
