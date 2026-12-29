package com.mora.nora

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Handler
import android.os.Looper
import android.net.http.SslError
import android.util.Base64
import android.view.ViewGroup
import android.webkit.GeolocationPermissions
import android.webkit.HttpAuthHandler
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebResourceError
import android.webkit.WebStorage
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.net.Uri
import android.net.VpnService
import android.view.Choreographer
import android.view.Display
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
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
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import androidx.webkit.ProxyConfig
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.ProxyController
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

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
    private lateinit var frameMeter: TextView
    private var frameCallback: Choreographer.FrameCallback? = null
    private var vpnBackend: GoBackend? = null
    @Volatile private var proxyBusy = false
    @Volatile private var vpnState = "Off"
    private val vpnTunnel = object : Tunnel {
        override fun getName(): String = "MoraNora"
        override fun onStateChange(newState: Tunnel.State) {
            vpnState = if (newState == Tunnel.State.UP) "On" else "Off"
            runOnUiThread { if (overlayRoot.visibility == View.VISIBLE) showVpn() }
        }
    }
    private lateinit var rootFrame: FrameLayout
    private lateinit var webHolder: FrameLayout
    // Multi-akun per SNS: tiap akun SNS punya profil WebView sendiri
    // (cookie + DOM storage + cache terpisah). Akun 1 memakai profil
    // Default supaya login lama tidak hilang; akun 2+ profil bernama.
    private data class SnsAccount(val id: String, val label: String)
    private val webCache = LinkedHashMap<String, WebView>()
    private var currentProfileName: String = Profile.DEFAULT_PROFILE_NAME
    @Volatile private var pageHostCached = ""
    private var lastCookieFlushMs = 0L
    private var lastAppliedUa: String? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var popupWeb: WebView? = null
    private var popupHolder: FrameLayout? = null
    private var pendingPermission: PermissionRequest? = null
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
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
        private const val REQ_FILE_CHOOSER = 44
        private const val REQ_WEB_PERMISSION = 45
        private const val REQ_GEO_PERMISSION = 46
        private const val REQ_VPN_IMPORT = 47
        private const val REQ_VPN_PREPARE = 48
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

    private fun normalizeUrl(input: String, allowIntranet: Boolean = false): String? {
        var u = input.trim().replace(" ", "%20")
        if (u.isEmpty()) return null
        if (u == "about:blank") return u
        if (!u.contains("://")) u = "https://$u"
        val uri = runCatching { Uri.parse(u) }.getOrNull() ?: return null
        if (uri.scheme != "http" && uri.scheme != "https") return null
        val host = uri.host ?: return null
        val isIp = host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}""")) || host.contains(":")
        if (!allowIntranet && host != "localhost" && !isIp && !host.contains(".")) return null
        // Domain internasional (IDN) -> punycode supaya WebView bisa resolve.
        val asciiHost = runCatching { java.net.IDN.toASCII(host) }.getOrDefault(host)
        return if (asciiHost != host) u.replace(host, asciiHost) else u
    }

    private fun isLocalHost(host: String): Boolean =
        host == "localhost" || host.endsWith(".local") ||
            host.matches(Regex("""(127|10|192\.168|172\.(1[6-9]|2\d|3[01]))\..*"""))

    private fun hostOf(url: String): String =
        runCatching { Uri.parse(url).host }.getOrNull() ?: url

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        migrateSessionGuard()
        // Profil terpisah: suffix data WebView harus dipasang sebelum WebView dibuat.
        val activeProfile = prefs().getString("active_profile", "Utama") ?: "Utama"
        if (activeProfile != "Utama" && android.os.Build.VERSION.SDK_INT >= 28) {
            runCatching {
                WebView.setDataDirectorySuffix(
                    activeProfile.lowercase().replace(Regex("[^a-z0-9_-]"), "_")
                )
            }
        }
        processPendingProfileDeletes()
        applyRefreshRate()
        applyProxyExtension(reload = false)
        loadCustomWebs()
        loadDomainLists()
        anonymous = prefBool("pref_anon", false)
        loadBookmarks()
        val lastId = getSharedPreferences("mora_nora", MODE_PRIVATE)
            .getString("last_id", null)
        current = (SNS_LIST + customWebs + bookmarks).firstOrNull { it.id == lastId }
            ?: SNS_LIST[1]

        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        rootFrame = frame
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
            text = subtitleFor(current)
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
        // Satu WebView per profil akun, di-cache (maks 4) supaya ganti
        // akun/SNS tidak me-restart app dan halaman akun lain tetap ada.
        webHolder = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        }
        content.addView(webHolder)
        showWebView(profileNameForSite(current))
        applyDesktop()
        frame.addView(content)
        frameMeter = TextView(this).apply {
            text = "120Hz …"
            textSize = 11f; setTextColor(Color.WHITE)
            background = pill(Color.argb(190, 18, 18, 18), Color.rgb(70, 70, 70))
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                topMargin = dp(64); marginEnd = dp(10)
            }
        }
        frame.addView(frameMeter)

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
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
            addView(drawerList)
        })
        frame.addView(drawerPanel)
        overlayHolder = FrameLayout(this).apply { layoutParams = FrameLayout.LayoutParams(-1, -1) }
        overlayRoot = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            visibility = View.GONE
            // Di atas drawer (elevation 16dp): tanpa ini drawer selalu
            // menutupi panel akun/menu dan menelan semua sentuhan.
            elevation = dp(24).toFloat()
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
        updateFrameMeter()
        val shortcutUrl = intent?.getStringExtra("open_url")
        val viewUrl = intent?.takeIf { it.action == Intent.ACTION_VIEW }
            ?.dataString?.takeIf { it.startsWith("http") }
        val sharedText = intent?.takeIf { it.action == Intent.ACTION_SEND }
            ?.getStringExtra(Intent.EXTRA_TEXT)
            ?.let { Regex("""https?://\S+""").find(it)?.value }
        val restored = savedInstanceState?.let { web.restoreState(it) } != null
        if (!shortcutUrl.isNullOrBlank()) {
            subtitle.text = intent?.getStringExtra("open_name") ?: current.name
            web.loadUrl(shortcutUrl)
        } else if (viewUrl != null) {
            subtitle.text = hostOf(viewUrl); web.loadUrl(viewUrl)
        } else if (sharedText != null) {
            subtitle.text = hostOf(sharedText); web.loadUrl(sharedText)
        } else if (!restored) select(current, load = true)
    }

    // ---------- Drawer ----------
    private fun openDrawer() {
        if (drawerOpen) return
        drawerOpen = true
        // Isi drawer tidak dibangun ulang tiap buka (semua perubahan
        // akun/web/bookmark sudah memanggil rebuildDrawer sendiri):
        // buka drawer jadi murni animasi, tanpa alokasi baris baru.
        drawerScrim.animate().cancel()
        drawerPanel.animate().cancel()
        drawerScrim.visibility = View.VISIBLE
        drawerScrim.alpha = 0f
        drawerScrim.animate().alpha(1f).setDuration(180).start()
        drawerPanel.visibility = View.VISIBLE
        drawerPanel.translationX = -drawerPanel.layoutParams.width.toFloat()
        drawerPanel.animate().translationX(0f).setDuration(220).setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    private fun closeDrawer() {
        if (!drawerOpen) return
        drawerOpen = false
        drawerScrim.animate().cancel()
        drawerPanel.animate().cancel()
        drawerScrim.animate().alpha(0f).setDuration(180)
            .withEndAction { drawerScrim.visibility = View.GONE }.start()
        drawerPanel.animate()
            .translationX(-drawerPanel.layoutParams.width.toFloat())
            .setDuration(200)
            .withEndAction { drawerPanel.visibility = View.GONE }.start()
    }

    // Tutup drawer seketika tanpa animasi: dipakai sebelum membuka
    // panel akun supaya panel langsung bisa disentuh/digeser.
    private fun hideDrawerNow() {
        drawerOpen = false
        drawerScrim.animate().cancel()
        drawerPanel.animate().cancel()
        drawerScrim.visibility = View.GONE
        drawerPanel.visibility = View.GONE
        drawerPanel.translationX = 0f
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
            } else if (isSns(site)) {
                // Tekan lama SNS = ganti akun SNS itu tanpa logout.
                setOnLongClickListener { showAccounts(site); true }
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
            text = hostOf(site.home) + if (isSns(site) && accountsFor(site).size > 1)
                " • " + accountsFor(site).size + " akun" else ""
            textSize = 12f
            setTextColor(
                if (selected) Color.rgb(80, 80, 80) else Color.rgb(140, 140, 140)
            )
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(texts)
        if (!custom && isSns(site)) {
            // Chip akun selalu terlihat: ketuk untuk ganti/tambah akun.
            row.addView(TextView(this).apply {
                text = activeAccount(site).label + " ▾"
                textSize = 12f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(if (selected) Color.WHITE else Color.rgb(220, 220, 220))
                background = pill(
                    if (selected) Color.BLACK else Color.rgb(28, 28, 28),
                    if (selected) 0 else Color.rgb(60, 60, 60)
                )
                setPadding(dp(10), dp(6), dp(10), dp(6))
                maxWidth = dp(112)
                layoutParams = LinearLayout.LayoutParams(-2, -2)
                isClickable = true
                isFocusable = true
                contentDescription = "Akun " + site.name
                setOnClickListener { showAccounts(site) }
            })
        }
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
            text = "Chip akun / tekan lama SNS: ganti akun. Web sendiri: edit / hapus."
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
                val url = normalizeUrl(urlInput.text.toString(), allowIntranet = true)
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
        subtitle.text = subtitleFor(sns)
        getSharedPreferences("mora_nora", MODE_PRIVATE).edit()
            .putString("last_id", sns.id).apply()
        showWebView(profileNameForSite(sns))
        rebuildDrawer()
        closeDrawer()
        if (load) { applyDesktopFor(sns.home); web.loadUrl(sns.home) }
    }

    // ---------- Multi-akun per SNS ----------
    private fun isSns(site: Sns): Boolean = SNS_LIST.any { it.id == site.id }

    private fun multiProfileSupported(): Boolean =
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }
            .getOrDefault(false)

    private fun accountsFor(site: Sns): List<SnsAccount> {
        val list = mutableListOf<SnsAccount>()
        runCatching {
            val arr = JSONObject(prefStr("sns_accounts", "{}"))
                .optJSONArray(site.id) ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val acc = SnsAccount(o.getString("id"), o.getString("label"))
                if (list.none { it.id == acc.id }) list.add(acc)
            }
        }
        if (list.none { it.id == "utama" }) list.add(0, SnsAccount("utama", "Akun 1"))
        list.sortBy { if (it.id == "utama") 0 else 1 }
        return list.take(5)
    }

    private fun saveAccounts(site: Sns, accounts: List<SnsAccount>) {
        val root = runCatching { JSONObject(prefStr("sns_accounts", "{}")) }
            .getOrDefault(JSONObject())
        val arr = JSONArray()
        accounts.forEach { arr.put(JSONObject().put("id", it.id).put("label", it.label)) }
        root.put(site.id, arr)
        setPrefStr("sns_accounts", root.toString())
    }

    private fun activeAccount(site: Sns): SnsAccount {
        val id = runCatching {
            JSONObject(prefStr("sns_active_account", "{}")).optString(site.id, "utama")
        }.getOrDefault("utama")
        return accountsFor(site).firstOrNull { it.id == id } ?: accountsFor(site).first()
    }

    private fun setActiveAccount(site: Sns, account: SnsAccount) {
        val root = runCatching { JSONObject(prefStr("sns_active_account", "{}")) }
            .getOrDefault(JSONObject())
        root.put(site.id, account.id)
        setPrefStr("sns_active_account", root.toString())
    }

    private fun profileNameFor(site: Sns, account: SnsAccount): String =
        if (account.id == "utama") Profile.DEFAULT_PROFILE_NAME
        else ("mora_" + site.id + "_" + account.id)
            .lowercase().replace(Regex("[^a-z0-9_-]"), "_")

    private fun profileNameForSite(site: Sns): String =
        if (isSns(site) && multiProfileSupported())
            profileNameFor(site, activeAccount(site))
        else Profile.DEFAULT_PROFILE_NAME

    private fun subtitleFor(site: Sns): String =
        if (isSns(site) && accountsFor(site).size > 1)
            site.name + " • " + activeAccount(site).label
        else site.name

    private fun createWebView(profileName: String): WebView {
        val view = WebView(this)
        if (profileName != Profile.DEFAULT_PROFILE_NAME && multiProfileSupported()) {
            // Profil harus dipasang sebelum WebView memuat apa pun.
            ProfileStore.getInstance().getOrCreateProfile(profileName)
            WebViewCompat.setProfile(view, profileName)
        }
        view.apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(-1, -1)
            configureWebSettings(this)
            applyCookiePolicy(this)
            webChromeClient = makeChromeClient(popup = false)
            webViewClient = makeWebClient(popup = false)
            addJavascriptInterface(BlobBridge(), "MoraBlob")
            setDownloadListener { url, ua, disposition, mime, _ ->
                handleDownload(url, ua, disposition, mime)
            }
        }
        if (defaultUserAgent == null) {
            defaultUserAgent = stableUserAgent(view.settings.userAgentString)
        }
        return view
    }

    private fun showWebView(profileName: String) {
        val target = webCache.remove(profileName) ?: createWebView(profileName)
        webCache[profileName] = target
        if (::web.isInitialized && web === target) {
            currentProfileName = profileName
            return
        }
        if (::web.isInitialized) {
            flushCookies(force = true)
            web.onPause()
            (web.parent as? ViewGroup)?.removeView(web)
        }
        web = target
        currentProfileName = profileName
        lastAppliedUa = null
        pageHostCached = hostOf(web.url ?: current.home).lowercase()
        webHolder.removeAllViews()
        webHolder.addView(web)
        // Samakan setting (JS/zoom/cookie) dengan preferensi terbaru.
        configureWebSettings(web)
        applyCookiePolicy(web)
        applyDesktop()
        web.onResume()
        trimWebCache()
    }

    private fun trimWebCache() {
        while (webCache.size > 4) {
            val eldest = webCache.keys.firstOrNull { it != currentProfileName } ?: return
            webCache.remove(eldest)?.apply {
                stopLoading()
                (parent as? ViewGroup)?.removeView(this)
                destroy()
            }
        }
    }

    private fun destroyCachedWebView(profileName: String) {
        webCache.remove(profileName)?.apply {
            stopLoading()
            (parent as? ViewGroup)?.removeView(this)
            destroy()
        }
    }

    private fun processPendingProfileDeletes() {
        if (!multiProfileSupported()) return
        val pending = runCatching {
            val arr = JSONArray(prefStr("pending_profile_deletes", "[]"))
            (0 until arr.length()).map { arr.getString(it) }
        }.getOrDefault(emptyList())
        if (pending.isEmpty()) return
        val still = mutableListOf<String>()
        pending.forEach { name ->
            val ok = runCatching {
                val store = ProfileStore.getInstance()
                store.getProfile(name) == null || store.deleteProfile(name)
            }.getOrDefault(false)
            if (!ok) still.add(name)
        }
        setPrefStr("pending_profile_deletes", JSONArray(still).toString())
    }

    private fun showAccounts(site: Sns, back: (() -> Unit)? = null) {
        // Drawer ditutup dulu: dulu panel akun terbuka di belakang
        // drawer dan tidak bisa disentuh sama sekali (stuck).
        hideDrawerNow()
        flushCookies(force = true)
        val (shell, body) = panelShell(site.name + " — Akun") {
            if (back != null) back.invoke() else { hideOverlay(); openDrawer() }
        }
        val accounts = accountsFor(site)
        val active = activeAccount(site)
        body.addView(panelDesc(
            "Tiap akun cookie dan storage-nya terpisah. Ganti akun tanpa " +
                "logout, akun lain tetap login. Akun 1 adalah login yang " +
                "sudah ada sekarang." +
                if (!multiProfileSupported())
                    "\nWebView HP ini belum mendukung multi-profile, jadi " +
                        "akun tambahan belum bisa dibuat. Update Android " +
                        "System WebView / Chrome dulu."
                else if (proxyEnabled())
                    "\nProxy Extension aktif: proxy hanya berlaku di profil " +
                        "utama. Akun tambahan memakai koneksi langsung/VPN, " +
                        "dan proxy publik memang tidak aman untuk login."
                else ""
        ))
        accounts.forEach { account ->
            body.addView(settingRow(
                if (account.id == active.id) "●" else "○",
                account.label,
                if (account.id == "utama") "Login yang sudah ada (profil utama)"
                else "Cookie & storage terpisah",
                if (account.id == active.id) "Aktif" else null
            ) {
                if (account.id == active.id && current.id == site.id) {
                    hideOverlay(); closeDrawer()
                } else {
                    setActiveAccount(site, account)
                    hideOverlay()
                    select(site, load = true)
                    toast(site.name + ": " + account.label)
                }
            })
            body.addView(actionButton("Ubah nama: " + account.label) {
                inputDialog("Nama akun", "Contoh: Akun kerja", account.label) { raw ->
                    val label = raw.trim().take(24)
                    if (label.isBlank()) { toast("Nama kosong"); return@inputDialog }
                    saveAccounts(site, accountsFor(site).map {
                        if (it.id == account.id) it.copy(label = label) else it
                    })
                    if (current.id == site.id) subtitle.text = subtitleFor(site)
                    rebuildDrawer()
                    showAccounts(site, back)
                }
            })
            if (account.id != "utama") {
                body.addView(actionButton("Hapus akun: " + account.label) {
                    AlertDialog.Builder(this)
                        .setTitle("Hapus " + account.label + "?")
                        .setMessage(
                            "Login " + site.name + " di akun ini dihapus dari " +
                                "HP. Akun lain tidak berubah."
                        )
                        .setNegativeButton("Batal", null)
                        .setPositiveButton("Hapus") { _, _ ->
                            deleteAccount(site, account, back)
                        }
                        .show()
                })
            }
        }
        if (accounts.size < 5) {
            body.addView(actionButton("+ Tambah akun " + site.name, primary = true) {
                if (!multiProfileSupported()) {
                    toast("WebView belum mendukung multi-profile")
                    return@actionButton
                }
                inputDialog(
                    "Tambah akun " + site.name, "Nama akun",
                    "Akun " + (accounts.size + 1)
                ) { raw ->
                    val label = raw.trim().take(24)
                        .ifEmpty { "Akun " + (accounts.size + 1) }
                    val account = SnsAccount(
                        "a" + System.currentTimeMillis().toString(36), label
                    )
                    saveAccounts(site, accountsFor(site) + account)
                    setActiveAccount(site, account)
                    hideOverlay()
                    select(site, load = true)
                    toast("Login " + site.name + " sebagai " + label)
                }
            })
        } else {
            body.addView(panelDesc("Maksimal 5 akun per SNS."))
        }
        showOverlay(shell)
    }

    private fun deleteAccount(site: Sns, account: SnsAccount, back: (() -> Unit)?) {
        val profileName = profileNameFor(site, account)
        val wasActive = activeAccount(site).id == account.id
        saveAccounts(site, accountsFor(site).filter { it.id != account.id })
        if (wasActive) {
            setActiveAccount(site, SnsAccount("utama", "Akun 1"))
            if (current.id == site.id) select(site, load = true)
        }
        destroyCachedWebView(profileName)
        val deleted = multiProfileSupported() && runCatching {
            val store = ProfileStore.getInstance()
            store.getProfile(profileName) == null || store.deleteProfile(profileName)
        }.getOrDefault(false)
        if (!deleted && multiProfileSupported()) {
            // Profil yang sudah terlanjur dimuat proses ini baru bisa
            // dihapus bersih sesudah app restart.
            val pending = runCatching {
                val arr = JSONArray(prefStr("pending_profile_deletes", "[]"))
                (0 until arr.length()).map { arr.getString(it) }.toMutableList()
            }.getOrDefault(mutableListOf())
            if (!pending.contains(profileName)) pending.add(profileName)
            setPrefStr("pending_profile_deletes", JSONArray(pending).toString())
        }
        rebuildDrawer()
        toast(
            if (deleted) "Akun dihapus"
            else "Akun dihapus, data profil dibersihkan saat app restart"
        )
        showAccounts(site, back)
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

    private fun injectCss(target: WebView = web) {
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
        val js = "(function(){if(document.getElementById('mora-anon'))return;" +
            "var s=document.createElement('style');s.id='mora-anon';" +
            "s.textContent=" + JSONObject.quote(css) + ";" +
            "document.head&&document.head.appendChild(s);})()"
        target.evaluateJavascript(js, null)
    }



    // ---------- Kompatibilitas website seluas mungkin ----------
    // WebView Android adalah mesinnya: hampir semua website jalan, kecuali
    // yang butuh API di luar WebView (ekstensi Chrome, WebUSB/WebSerial,
    // DRM Widevine L1, plugin). Sisanya ditutup di sini: popup OAuth,
    // upload file, fullscreen video, kamera/mikrofon/lokasi, dialog JS,
    // skema aplikasi lain, mixed content, unduhan blob/data, error page.
    // Sesi login: cookie harus diterima (termasuk pihak ketiga untuk
    // OAuth/SSO, kecuali user sengaja memblokirnya) dan di-flush ke disk
    // berkala. Dulu flush hanya di onPause, jadi login lalu app di-update/
    // dibunuh sebelum pause = cookie belum tersimpan = logout sendiri.
    // Sekali jalan mora.13: dua toggle lama ini penyebab logout massal
    // (hapus cookie saat keluar + blokir cookie pihak ketiga/SSO).
    // Dimatikan sekali; user tetap bisa menyalakan lagi sadar risiko.
    private fun migrateSessionGuard() {
        if (prefBool("session_guard_mora13", false)) return
        prefs().edit()
            .putBoolean("privacy_clear_exit", false)
            .putBoolean("privacy_3p_cookies", false)
            .putBoolean("session_guard_mora13", true)
            .commit()
    }

    // UA mobile dibekukan dari pemakaian pertama. Update System WebView
    // mengganti versi Chrome di UA; X/SNS lain bisa menganggap sesi lama
    // tidak cocok lalu logout. Desktop tetap pilihan eksplisit per situs.
    private fun stableUserAgent(current: String?): String? {
        val saved = prefStr("stable_user_agent", "")
        if (saved.isNotBlank()) return saved
        val ua = current?.replace("; wv", "")?.takeIf { it.isNotBlank() } ?: return null
        prefs().edit().putString("stable_user_agent", ua).commit()
        return ua
    }

    private fun profileNameForView(view: WebView): String =
        if (multiProfileSupported()) {
            runCatching { WebViewCompat.getProfile(view).name }
                .getOrDefault(Profile.DEFAULT_PROFILE_NAME)
        } else Profile.DEFAULT_PROFILE_NAME

    private fun cookieManagerFor(view: WebView): CookieManager =
        if (multiProfileSupported()) {
            runCatching { WebViewCompat.getProfile(view).cookieManager }
                .getOrDefault(CookieManager.getInstance())
        } else CookieManager.getInstance()

    private fun activeCookieManager(): CookieManager = cookieManagerFor(web)

    private fun activeWebStorage(): WebStorage =
        if (multiProfileSupported()) {
            runCatching { WebViewCompat.getProfile(web).webStorage }
                .getOrDefault(WebStorage.getInstance())
        } else WebStorage.getInstance()

    private fun applyCookiePolicy(view: WebView) {
        val cm = cookieManagerFor(view)
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(view, !prefBool("privacy_3p_cookies", false))
    }

    private fun flushCookies(force: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastCookieFlushMs < 3000) return
        lastCookieFlushMs = now
        runCatching {
            val managers = mutableSetOf(CookieManager.getInstance())
            webCache.values.forEach { managers.add(cookieManagerFor(it)) }
            popupWeb?.let { managers.add(cookieManagerFor(it)) }
            if (multiProfileSupported()) {
                ProfileStore.getInstance().allProfileNames.forEach { name ->
                    ProfileStore.getInstance().getProfile(name)
                        ?.let { managers.add(it.cookieManager) }
                }
            }
            managers.forEach { it.flush() }
        }
    }

    private fun configureWebSettings(view: WebView) {
        view.setBackgroundColor(Color.BLACK)
        view.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        view.overScrollMode = View.OVER_SCROLL_NEVER
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        view.scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        view.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
        view.settings.apply {
            // setOffscreenPreRaster milik WebSettings, bukan WebView.
            setOffscreenPreRaster(true)
            javaScriptEnabled = prefBool("pref_js", true)
            domStorageEnabled = true
            databaseEnabled = true
            setSupportZoom(true)
            builtInZoomControls = prefBool("pref_zoom_controls", true)
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
            defaultTextEncodingName = "utf-8"
            minimumFontSize = 1
            loadsImagesAutomatically = true
            blockNetworkImage = false
            blockNetworkLoads = false
            mediaPlaybackRequiresUserGesture = false
            // Banyak situs lama memuat aset http dari halaman https.
            mixedContentMode = if (prefBool("compat_mixed", true))
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            else WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            textZoom = prefInt("zoom", 100)
            // Popup (login OAuth, target=_blank, pembayaran).
            setSupportMultipleWindows(prefBool("compat_popups", true))
            javaScriptCanOpenWindowsAutomatically = prefBool("compat_popups", true)
            setGeolocationEnabled(prefBool("compat_location", true))
            allowContentAccess = true
            @Suppress("DEPRECATION")
            allowFileAccess = true
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                safeBrowsingEnabled = prefBool("pref_safe", true)
            }
            // Buang penanda "; wv" + bekukan UA (lihat stableUserAgent).
            val baseUa = defaultUserAgent ?: stableUserAgent(userAgentString)
            if (baseUa != null) {
                defaultUserAgent = baseUa
                if (userAgentString != baseUa) userAgentString = baseUa
            }
        }
    }

    private fun registrableDomain(host: String): String {
        val parts = host.lowercase().trim('.').split('.').filter { it.isNotEmpty() }
        if (parts.size <= 2) return parts.joinToString(".")
        // co.id / com.br / co.uk dsb: domain registrable 3 label.
        val secondLevel = setOf("co", "com", "net", "org", "ac", "gov", "sch", "or", "go")
        return if (parts[parts.size - 2] in secondLevel && parts.last().length == 2)
            parts.takeLast(3).joinToString(".")
        else parts.takeLast(2).joinToString(".")
    }

    private fun sameSite(a: String, b: String): Boolean =
        a == b || registrableDomain(a) == registrableDomain(b)

    // Request media (file video/audio + playlist HLS/DASH) tidak pernah
    // diblokir: CDN video pihak ketiga situs streaming/dewasa sering masuk
    // EasyList/EasyPrivacy, dan sekali segmen/playlist kena blokir player
    // mati total (layar hitam / error) walau halamannya sendiri lolos.
    private fun isMediaRequest(request: WebResourceRequest): Boolean {
        val path = request.url.path?.lowercase().orEmpty()
        val exts = listOf(
            ".mp4", ".m4v", ".webm", ".mov", ".m3u8", ".mpd", ".ts", ".m4s",
            ".mp3", ".m4a", ".aac", ".ogg", ".opus", ".flac", ".wav"
        )
        if (exts.any { path.endsWith(it) }) return true
        for ((k, v) in request.requestHeaders) {
            val value = v.lowercase()
            if (k.equals("Accept", true) &&
                (value.startsWith("video/") || value.startsWith("audio/") ||
                    "mpegurl" in value || "dash+xml" in value)
            ) return true
            if (k.equals("Sec-Fetch-Dest", true) &&
                (value == "video" || value == "audio")
            ) return true
        }
        return false
    }

    private fun isAuthOrApiHost(host: String, path: String): Boolean {
        val labels = host.split('.')
        val authLabels = setOf(
            "accounts", "login", "auth", "oauth", "sso", "api", "graph",
            "connect", "session", "token"
        )
        if (labels.any { it in authLabels }) return true
        val p = path.lowercase()
        return listOf(
            "/login", "/oauth", "/auth", "/i/flow", "/account", "/session",
            "/graphql", "/1.1/", "/2/", "/api/"
        ).any { p.contains(it) }
    }

    private fun sameSessionSite(a: String, b: String): Boolean {
        if (sameSite(a, b)) return true
        // X pindah twitter.com -> x.com; cookie auth_token/ct0 dan API
        // hidup di kedua domain + twimg. Anggap satu situs sesi.
        val xDomains = setOf("x.com", "twitter.com", "twimg.com")
        return registrableDomain(a) in xDomains && registrableDomain(b) in xDomains
    }

    private fun interceptRequest(
        view: WebView, request: WebResourceRequest
    ): WebResourceResponse? {
        if (request.isForMainFrame) return null
        if (isMediaRequest(request)) return null
        val host = request.url.host?.lowercase() ?: return null
        if (isAuthOrApiHost(host, request.url.path.orEmpty())) return null
        // Host halaman dari request ini sendiri, bukan variabel global:
        // WebView cache/popup bisa jalan bersamaan dan host global basi
        // membuat API same-site (api.x.com) ikut terblokir.
        val referer = request.requestHeaders.entries
            .firstOrNull { it.key.equals("Referer", true) || it.key.equals("Origin", true) }
            ?.value
        val pageHost = referer?.let { hostOf(it).lowercase() }
            ?.takeIf { it.contains('.') }
            ?: view.url?.let { hostOf(it).lowercase() }
            ?: pageHostCached
        // Jangan blokir satu domain yang sama (same-site): API SNS hidup di
        // subdomain lain (graph.facebook.com dari m.facebook.com,
        // api.instagram.com, dst). Dulu itu ikut terblokir AdBlock/Privacy
        // sehingga refresh sesi gagal dan akun ter-logout sendiri.
        if (pageHost.isNotEmpty() && sameSessionSite(host, pageHost)) return null
        val adHit = adblockOn() && !prefBool("adblock_off_$pageHost", false) &&
            (RustCore.isAdHost(host) || domainHit(host, adDomains))
        val trackerHit = privacyOn() &&
            (domainHit(host, trackerDomains) || domainHit(host, knownTrackers))
        return if (adHit || trackerHit) {
            blockedCount++
            WebResourceResponse(
                "text/plain", "utf-8", ByteArrayInputStream(ByteArray(0))
            )
        } else null
    }

    private fun stayInWeb(): Boolean = prefBool("stay_in_web", true)

    // Website tidak boleh memaksa download APK / buka aplikasi lain:
    // scheme intent/market/app dan link store diblokir, tetap di WebView.
    // Link intent yang punya browser_fallback_url dibuka fallback web-nya.
    private fun blockAppRedirect(view: WebView, url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return true
        if (uri.scheme == "intent") {
            val intent = runCatching {
                Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
            }.getOrNull()
            val fallback = intent?.getStringExtra("browser_fallback_url")
            if (!fallback.isNullOrBlank() &&
                (fallback.startsWith("https://") || fallback.startsWith("http://"))
            ) view.loadUrl(fallback)
        }
        return true
    }

    private fun isAppStoreUrl(uri: Uri): Boolean {
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path?.lowercase().orEmpty()
        return (host == "play.google.com" && path.startsWith("/store")) ||
            host == "market.android.com" ||
            host == "apps.apple.com" || host == "itunes.apple.com"
    }

    private fun openExternalScheme(url: String): Boolean {
        if (!prefBool("compat_external", true)) return false
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        val intent = if (uri.scheme == "intent") {
            runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) }.getOrNull()
                ?: return false
        } else Intent(Intent.ACTION_VIEW, uri)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val fallback = intent.getStringExtra("browser_fallback_url")
        return runCatching { startActivity(intent); true }.getOrElse {
            if (!fallback.isNullOrBlank()) {
                web.loadUrl(fallback); true
            } else {
                toast("Tidak ada aplikasi untuk membuka link ini"); true
            }
        }
    }

    private fun makeWebClient(popup: Boolean): WebViewClient = object : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView, request: WebResourceRequest
        ): WebResourceResponse? = interceptRequest(view, request)

        override fun shouldOverrideUrlLoading(
            view: WebView, request: WebResourceRequest
        ): Boolean {
            val raw = request.url.toString()
            val scheme = request.url.scheme?.lowercase().orEmpty()
            if (scheme !in setOf("http", "https", "about", "data", "blob", "javascript", "file", "content")) {
                if (!request.isForMainFrame) return true
                // Tetap di web: intent/market/deep-link aplikasi diblokir.
                // tel/mailto/sms/geo dari ketukan user tetap boleh.
                if (stayInWeb() && scheme !in setOf("tel", "mailto", "sms", "smsto", "geo")) {
                    return blockAppRedirect(view, raw)
                }
                return openExternalScheme(raw)
            }
            if (!request.isForMainFrame) return false
            if (stayInWeb() && (isAppStoreUrl(request.url) ||
                    request.url.path?.lowercase()?.endsWith(".apk") == true)) {
                toast("Tetap di web: link aplikasi/APK diblokir")
                return true
            }
            var target = raw
            val host = request.url.host?.lowercase().orEmpty()
            if (privacyOn() && prefBool("privacy_https", true) &&
                target.startsWith("http://") && !isLocalHost(host)
            ) {
                target = "https://" + target.removePrefix("http://")
            }
            if (privacyOn() && prefBool("privacy_tracking", true) &&
                !isAuthOrApiHost(host, request.url.path.orEmpty())
            ) {
                target = RustCore.cleanUrl(target)
            }
            if (target != raw) {
                view.loadUrl(target); return true
            }
            return false
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (!popup) {
                pageHostCached = hostOf(url).lowercase()
                progressBar.visibility = View.VISIBLE
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (!popup) {
                pageHostCached = hostOf(url).lowercase()
                progressBar.visibility = View.GONE
            }
            // Cookie login yang baru diset halaman ini langsung disimpan.
            // UA TIDAK diubah di sini: ganti UA di tengah sesi membuat
            // sebagian SNS menganggap sesi tidak valid lalu logout.
            flushCookies()
            injectCss(view); injectExtensions(view)
        }

        override fun onReceivedError(
            view: WebView, request: WebResourceRequest, error: WebResourceError
        ) {
            if (!request.isForMainFrame) return
            val failing = request.url.toString()
            if (failing.startsWith("about:") || failing.startsWith("data:")) return
            progressBar.visibility = View.GONE
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Halaman gagal dimuat")
                .setMessage(
                    hostOf(failing) + "\n" +
                        (error.description?.toString() ?: "Kesalahan jaringan") +
                        "\nCek koneksi, atau matikan AdBlock/Privacy untuk situs ini bila perlu." +
                        "\nBila situs diblokir ISP, coba lewat Proxy Extension atau VPN."
                )
                .setNegativeButton("Tutup", null)
                .setNeutralButton("Lewat Proxy") { _, _ -> showProxyExtension() }
                .setPositiveButton("Coba lagi") { _, _ -> view.loadUrl(failing) }
                .show()
        }

        override fun onReceivedSslError(
            view: WebView, handler: SslErrorHandler, error: SslError
        ) {
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Sertifikat bermasalah")
                .setMessage(
                    "Sertifikat " + hostOf(error.url) +
                        " tidak valid. Lanjut hanya bila kamu percaya situs ini."
                )
                .setNegativeButton("Batal") { _, _ -> handler.cancel() }
                .setPositiveButton("Tetap lanjut") { _, _ -> handler.proceed() }
                .setOnCancelListener { handler.cancel() }
                .show()
        }

        override fun onReceivedHttpAuthRequest(
            view: WebView, handler: HttpAuthHandler, host: String, realm: String
        ) {
            val box = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), 0)
            }
            val userInput = EditText(this@MainActivity).apply {
                hint = "Username"; setTextColor(Color.WHITE)
                setHintTextColor(Color.rgb(130, 130, 130)); setSingleLine(true)
            }
            val passInput = EditText(this@MainActivity).apply {
                hint = "Password"; setTextColor(Color.WHITE)
                setHintTextColor(Color.rgb(130, 130, 130)); setSingleLine(true)
                inputType = InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            box.addView(userInput); box.addView(passInput)
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Login $host")
                .setView(box)
                .setNegativeButton("Batal") { _, _ -> handler.cancel() }
                .setPositiveButton("Login") { _, _ ->
                    handler.proceed(
                        userInput.text.toString(), passInput.text.toString()
                    )
                }
                .setOnCancelListener { handler.cancel() }
                .show()
        }

        override fun onRenderProcessGone(
            view: WebView, detail: RenderProcessGoneDetail
        ): Boolean {
            toast("Mesin web restart, halaman dimuat ulang")
            if (popup) closePopup() else recreate()
            return true
        }
    }

    private fun makeChromeClient(popup: Boolean): WebChromeClient =
        object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (popup) return
                progressBar.progress = newProgress
                progressBar.visibility =
                    if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!popup && !title.isNullOrBlank()) subtitle.text = title +
                    if (isSns(current) && accountsFor(current).size > 1)
                        " • " + activeAccount(current).label else ""
            }

            override fun onCreateWindow(
                view: WebView, isDialog: Boolean, isUserGesture: Boolean,
                resultMsg: android.os.Message
            ): Boolean {
                if (!prefBool("compat_popups", true)) return false
                // Popunder iklan situs video/dewasa membuka jendela tanpa
                // ketukan dan menutupi player. Popup sah (OAuth, bayar,
                // target=_blank) lahir dari ketukan user.
                if (!isUserGesture && !isDialog &&
                    prefBool("compat_popunder", true)
                ) return false
                val parentProfile = profileNameForView(view)
                val parentUa = view.settings.userAgentString
                val child = WebView(this@MainActivity).apply {
                    // Popup login/OAuth wajib profil akun yang sama.
                    // Dulu popup selalu profil Default: cookie auth_token
                    // X tersimpan di profil lain, jendela utama tetap logout.
                    if (parentProfile != Profile.DEFAULT_PROFILE_NAME &&
                        multiProfileSupported()
                    ) {
                        ProfileStore.getInstance().getOrCreateProfile(parentProfile)
                        WebViewCompat.setProfile(this, parentProfile)
                    }
                    configureWebSettings(this)
                    if (!parentUa.isNullOrBlank()) settings.userAgentString = parentUa
                    applyCookiePolicy(this)
                    webChromeClient = makeChromeClient(popup = true)
                    webViewClient = makeWebClient(popup = true)
                    setDownloadListener { url, ua, disposition, mime, _ ->
                        handleDownload(url, ua, disposition, mime)
                    }
                }
                showPopup(child)
                val transport = resultMsg.obj as WebView.WebViewTransport
                transport.webView = child
                resultMsg.sendToTarget()
                return true
            }

            override fun getDefaultVideoPoster(): Bitmap =
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(Color.BLACK)
                }

            override fun onCloseWindow(window: WebView) {
                if (popup) closePopup()
            }

            override fun onShowCustomView(
                view: View, callback: CustomViewCallback
            ) {
                if (customView != null) {
                    callback.onCustomViewHidden(); return
                }
                customView = view
                customViewCallback = callback
                view.setBackgroundColor(Color.BLACK)
                rootFrame.addView(
                    view, FrameLayout.LayoutParams(-1, -1)
                )
                window.addFlags(
                    android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
            }

            override fun onHideCustomView() {
                val view = customView ?: return
                (view.parent as? ViewGroup)?.removeView(view)
                customView = null
                customViewCallback?.onCustomViewHidden()
                customViewCallback = null
                window.clearFlags(
                    android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                )
            }

            override fun onShowFileChooser(
                webView: WebView?,
                callback: ValueCallback<Array<Uri>>?,
                params: FileChooserParams?
            ): Boolean {
                this@MainActivity.filePathCallback?.onReceiveValue(null)
                this@MainActivity.filePathCallback = callback
                val intent = runCatching { params?.createIntent() }.getOrNull()
                    ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                    }
                return runCatching {
                    startActivityForResult(intent, REQ_FILE_CHOOSER); true
                }.getOrElse {
                    this@MainActivity.filePathCallback = null
                    callback?.onReceiveValue(null)
                    toast("Tidak ada aplikasi pemilih file")
                    false
                }
            }

            override fun onJsAlert(
                view: WebView, url: String, message: String, result: JsResult
            ): Boolean {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(hostOf(url)).setMessage(message)
                    .setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onJsConfirm(
                view: WebView, url: String, message: String, result: JsResult
            ): Boolean {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(hostOf(url)).setMessage(message)
                    .setNegativeButton("Batal") { _, _ -> result.cancel() }
                    .setPositiveButton("OK") { _, _ -> result.confirm() }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onJsPrompt(
                view: WebView, url: String, message: String,
                defaultValue: String?, result: JsPromptResult
            ): Boolean {
                val input = EditText(this@MainActivity).apply {
                    setText(defaultValue ?: ""); setTextColor(Color.WHITE)
                    setSingleLine(true)
                }
                val box = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(8), dp(20), 0); addView(input)
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(hostOf(url)).setMessage(message).setView(box)
                    .setNegativeButton("Batal") { _, _ -> result.cancel() }
                    .setPositiveButton("OK") { _, _ ->
                        result.confirm(input.text.toString())
                    }
                    .setOnCancelListener { result.cancel() }
                    .show()
                return true
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                if (!prefBool("compat_media", true)) {
                    request.deny(); return
                }
                val needed = mutableListOf<String>()
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE in request.resources &&
                    checkSelfPermission(Manifest.permission.CAMERA) !=
                    PackageManager.PERMISSION_GRANTED
                ) needed.add(Manifest.permission.CAMERA)
                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in request.resources &&
                    checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) needed.add(Manifest.permission.RECORD_AUDIO)
                if (needed.isEmpty()) {
                    request.grant(request.resources)
                } else {
                    pendingPermission?.deny()
                    pendingPermission = request
                    requestPermissions(needed.toTypedArray(), REQ_WEB_PERMISSION)
                }
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest) {
                if (pendingPermission == request) pendingPermission = null
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String, callback: GeolocationPermissions.Callback
            ) {
                if (!prefBool("compat_location", true)) {
                    callback.invoke(origin, false, false); return
                }
                val granted = checkSelfPermission(
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED ||
                    checkSelfPermission(
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    callback.invoke(origin, true, false)
                } else {
                    pendingGeoOrigin = origin
                    pendingGeoCallback = callback
                    requestPermissions(
                        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
                        REQ_GEO_PERMISSION
                    )
                }
            }
        }

    private fun webChromeHideCustom() {
        val view = customView ?: return
        (view.parent as? ViewGroup)?.removeView(view)
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        window.clearFlags(
            android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
    }

    private fun showPopup(child: WebView) {
        closePopup()
        popupWeb = child
        val holder = FrameLayout(this).apply {
            setBackgroundColor(Color.argb(190, 0, 0, 0))
            layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(10, 10, 10), 18, Color.rgb(52, 52, 52))
            layoutParams = FrameLayout.LayoutParams(-1, -1).apply {
                val m = dp(12); setMargins(m, m, m, m)
            }
        }
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(8), dp(8))
        }
        head.addView(TextView(this).apply {
            text = "Jendela popup"
            textSize = 14f; typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        })
        head.addView(TextView(this).apply {
            text = "✕"; textSize = 20f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE); isClickable = true
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { closePopup() }
        })
        card.addView(head)
        child.layoutParams = LinearLayout.LayoutParams(-1, 0, 1f)
        card.addView(child)
        holder.addView(card)
        popupHolder = holder
        rootFrame.addView(holder)
    }

    private fun closePopup() {
        flushCookies(force = true)
        val holder = popupHolder ?: return
        popupHolder = null
        rootFrame.removeView(holder)
        popupWeb?.apply {
            // webViewClient non-null di Kotlin: reset pakai client kosong.
            stopLoading(); webChromeClient = null; webViewClient = WebViewClient()
            (parent as? ViewGroup)?.removeView(this); destroy()
        }
        popupWeb = null
    }

    inner class BlobBridge {
        @JavascriptInterface
        fun fail() {
            runOnUiThread { toast("Unduhan blob gagal atau terlalu besar (maks 40 MB)") }
        }

        @JavascriptInterface
        fun save(name: String, mime: String, base64: String) {
            runOnUiThread {
                runCatching {
                    saveBytesDownload(
                        name.ifBlank { "unduhan" }, mime,
                        Base64.decode(base64, Base64.DEFAULT)
                    )
                }.onFailure { toast("Unduhan blob gagal: " + (it.message ?: "")) }
            }
        }
    }

    private fun saveBytesDownload(name: String, mime: String, bytes: ByteArray) {
        val safeName = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                put(MediaStore.Downloads.MIME_TYPE, mime.ifBlank { "application/octet-stream" })
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = contentResolver.insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
            ) ?: error("MediaStore menolak")
            contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: error("Tidak bisa menulis file")
        } else {
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS
            )
            dir.mkdirs()
            java.io.File(dir, safeName).writeBytes(bytes)
        }
        toast("Tersimpan di Download: $safeName")
    }

    private fun handleDownload(
        url: String, userAgent: String?, disposition: String?, mime: String?
    ) {
        if (stayInWeb() && (url.substringBefore('?').lowercase().endsWith(".apk") ||
                mime == "application/vnd.android.package-archive")) {
            toast("Tetap di web: unduhan APK diblokir")
            return
        }
        when {
            url.startsWith("blob:") -> {
                val name = URLUtil.guessFileName(url, disposition, mime)
                val js = "(function(){fetch(" + JSONObject.quote(url) +
                    ").then(function(r){return r.blob()}).then(function(b){" +
                    "if(b.size>41943040){throw new Error('terlalu besar')}" +
                    "var fr=new FileReader();fr.onload=function(){" +
                    "var d=fr.result;MoraBlob.save(" + JSONObject.quote(name) + "," +
                    JSONObject.quote(mime ?: "") +
                    ",d.substring(d.indexOf(',')+1))};fr.readAsDataURL(b)})" +
                    ".catch(function(e){MoraBlob.fail()})})()"
                web.evaluateJavascript(js, null)
                toast("Menyiapkan unduhan...")
            }
            url.startsWith("data:") -> runCatching {
                val comma = url.indexOf(',')
                require(comma > 0) { "data tidak valid" }
                val meta = url.substring(5, comma)
                val dataMime = meta.substringBefore(';')
                    .ifBlank { mime ?: "application/octet-stream" }
                val payload = url.substring(comma + 1)
                val bytes = if (meta.contains("base64")) {
                    Base64.decode(payload, Base64.DEFAULT)
                } else Uri.decode(payload).toByteArray()
                saveBytesDownload(
                    URLUtil.guessFileName(url, disposition, dataMime),
                    dataMime, bytes
                )
            }.onFailure { toast("Unduhan gagal: " + (it.message ?: "")) }
            else -> runCatching {
                val name = URLUtil.guessFileName(url, disposition, mime)
                val req = DownloadManager.Request(Uri.parse(url))
                    .setTitle(name)
                    .setMimeType(mime)
                    .setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                    .setDestinationInExternalPublicDir(
                        Environment.DIRECTORY_DOWNLOADS, name
                    )
                activeCookieManager().getCookie(url)?.let {
                    req.addRequestHeader("Cookie", it)
                }
                if (!userAgent.isNullOrBlank()) {
                    req.addRequestHeader("User-Agent", userAgent)
                }
                currentUrl().takeIf { it.startsWith("http") }?.let {
                    req.addRequestHeader("Referer", it)
                }
                (getSystemService(DOWNLOAD_SERVICE) as DownloadManager)
                    .enqueue(req)
                toast("Mengunduh $name")
            }.onFailure { toast("Download gagal: " + (it.message ?: "")) }
        }
    }


    // ---------- Prefs / extension state ----------
    private var prefsCache: android.content.SharedPreferences? = null
    private fun prefs(): android.content.SharedPreferences =
        prefsCache ?: getSharedPreferences("mora_nora", MODE_PRIVATE).also { prefsCache = it }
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

    private fun injectExtensions(target: WebView = web) {
        val scripts = mutableListOf<String>()
        if (stayInWeb()) {
            // Sembunyikan banner "install/open app" + link store, dan
            // cegat klik deep-link aplikasi sebelum navigasi terjadi.
            scripts.add(
                "if(!window.__moraStayWeb){window.__moraStayWeb=1;" +
                "var css=\"[class*='app-banner'],[id*='app-banner'],[class*='smart-banner']," +
                "[class*='install-app'],[class*='download-app'],[class*='open-app']," +
                "[class*='app-install'],[id*='install-app'],a[href*='play.google.com/store']," +
                "a[href^='market:'],a[href^='intent:']{display:none!important}\";" +
                "var st=document.createElement('style');st.textContent=css;" +
                "document.head&&document.head.appendChild(st);" +
                "var metas=document.querySelectorAll('meta[name=apple-itunes-app],meta[name=google-play-app]');" +
                "for(var i=0;i<metas.length;i++)metas[i].remove();" +
                "var re=/(download|install|get|open in|buka|unduh|pasang).{0,24}(the |our )?app|aplikasi/i;" +
                "var scan=function(){var els=document.querySelectorAll('a,button,div,section');" +
                "for(var i=0;i<els.length;i++){var e=els[i];var t=(e.innerText||'').trim();" +
                "if(!t||t.length>90||!re.test(t))continue;" +
                "var cs=getComputedStyle(e);var cls=((e.className||'')+' '+(e.id||'')).toLowerCase();" +
                "if(cs.position==='fixed'||cs.position==='sticky'||" +
                "/app|banner|install|download|open/.test(cls))e.style.display='none';}};" +
                "scan();var pending=false;new MutationObserver(function(){if(pending)return;pending=true;" +
                "setTimeout(function(){pending=false;scan();},600);}).observe(document.documentElement,{childList:true,subtree:true});" +
                "document.addEventListener('click',function(ev){var a=ev.target.closest&&ev.target.closest('a[href]');" +
                "if(!a)return;var h=a.getAttribute('href')||'';" +
                "if(/^(intent|market|android-app):/i.test(h)||h.indexOf('play.google.com/store')>=0){" +
                "ev.preventDefault();ev.stopPropagation();}},true);}"
            )
        }
        // Player video situs streaming/dewasa: paksa inline (tidak lompat
        // fullscreen sendiri) + preload metadata supaya durasi/thumbnail
        // muncul dan tombol play langsung responsif.
        scripts.add(
            "if(!window.__moraVideoFix){window.__moraVideoFix=1;" +
            "var fix=function(root){var vs=(root&&root.querySelectorAll)?root.querySelectorAll('video'):[];" +
            "for(var i=0;i<vs.length;i++){vs[i].setAttribute('playsinline','');" +
            "vs[i].setAttribute('webkit-playsinline','');" +
            "if(!vs[i].getAttribute('preload'))vs[i].setAttribute('preload','metadata');}};" +
            "fix(document);" +
            "new MutationObserver(function(ms){for(var i=0;i<ms.length;i++){" +
            "var ns=ms[i].addedNodes;for(var j=0;j<ns.length;j++){" +
            "if(ns[j].nodeName==='VIDEO')fix(ns[j].parentNode||document);" +
            "else if(ns[j].querySelectorAll&&ns[j].querySelector('video'))fix(ns[j]);}}})" +
            ".observe(document.documentElement,{childList:true,subtree:true});}"
        )
        if (adblockSiteOn() && prefBool("adblock_cosmetic", true)) {
            scripts.add(
                "if(!document.getElementById('mora-adblock')){var s=document.createElement('style');s.id='mora-adblock';s.textContent=" + JSONObject.quote(
                    "ins.adsbygoogle,iframe[src*='doubleclick'],iframe[src*='googlesyndication']," +
                    "[id^='google_ads'],[class*='ad-banner'],[class*='adsbygoogle']," +
                    "div[data-ad-slot],div[data-ad-client]{display:none!important}"
                ) + ";document.head&&document.head.appendChild(s);}"
            )
        }
        if (privacyOn() && prefBool("privacy_referrer", true)) {
            scripts.add(
                // strict-origin: CDN video memeriksa referrer host untuk
                // hotlink protection; no-referrer membuat player ditolak
                // 403. Origin saja cukup lolos, path halaman tetap privat.
                "if(!document.querySelector('meta[name=referrer]')){var m=document.createElement('meta');m.name='referrer';m.content='strict-origin-when-cross-origin';" +
                "document.head&&document.head.appendChild(m);}"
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
            target.evaluateJavascript("(function(){try{" + scripts.joinToString("\n") + "}catch(e){}})()", null)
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
        overlayRoot.bringToFront()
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
            overScrollMode = View.OVER_SCROLL_NEVER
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
            layoutParams = LinearLayout.LayoutParams(-1, dp(50))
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

    // ---------- Menu ⋮ simple ----------
    // 4 aksi cepat di atas, lalu 5 baris saja. Zoom ada di
    // Settings > Preferences, Proxy/VPN di Extensions, Scroll to top +
    // Add to Home screen di Tools.
    private fun quickAction(icon: String, label: String, click: () -> Unit): LinearLayout {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            isClickable = true; isFocusable = true
            contentDescription = label
            background = rounded(Color.rgb(30, 30, 30), 16)
            setPadding(dp(4), dp(10), dp(4), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply {
                marginStart = dp(3); marginEnd = dp(3)
            }
            setOnClickListener { click() }
        }
        cell.addView(TextView(this).apply {
            text = icon; textSize = 20f; gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
        })
        cell.addView(TextView(this).apply {
            text = label; textSize = 11f; gravity = Gravity.CENTER
            setTextColor(Color.rgb(200, 200, 200)); maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        return cell
    }

    private fun showOverflowMenu() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(Color.rgb(22, 22, 22), 20, Color.rgb(48, 48, 48))
            setPadding(dp(8), dp(10), dp(8), dp(8))
            elevation = dp(14).toFloat()
        }
        val quick = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        }
        quick.addView(quickAction("↻", "Reload") { hideOverlay(); web.reload() })
        quick.addView(quickAction("◎", "Open URL") { hideOverlay(); showOpenUrl() })
        quick.addView(quickAction("⚑", "Bookmark") { hideOverlay(); addBookmark() })
        quick.addView(quickAction("↗", "Share") { hideOverlay(); shareCurrent() })
        panel.addView(quick)
        panel.addView(divider())
        val desktop = prefBool("desktop_" + currentHost(), prefBool("desktop_default", false))
        panel.addView(menuRow("▭", "Desktop site", if (desktop) "On" else "Off") {
            setPrefBool("desktop_" + currentHost(), !desktop)
            applyDesktop(); hideOverlay(); web.reload()
        })
        panel.addView(menuRow("⛨", "Block ads", if (adblockSiteOn()) "On" else "Off") {
            setPrefBool("adblock_off_" + currentHost(), adblockSiteOn())
            toast(if (adblockSiteOn()) "AdBlock nyala di situs ini" else "AdBlock mati di situs ini")
            showOverflowMenu()
        })
        val extValue = when {
            proxyStatusLabel() == "On" -> "Proxy On"
            vpnStatusLabel() == "On" -> "VPN On"
            else -> if (adblockOn()) "On" else "Off"
        }
        panel.addView(menuRow("▣", "Extensions", extValue) { showExtensions() })
        panel.addView(menuRow("⚒", "Tools") { showTools("download") })
        panel.addView(menuRow("⚙", "Settings") { showSettings() })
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

    private fun applyDesktopFor(url: String) {
        val host = hostOf(url).lowercase()
        val desktop = prefBool("desktop_$host", prefBool("desktop_default", false))
        val ua = if (desktop)
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
        else defaultUserAgent
        if (ua != null && ua != lastAppliedUa) {
            web.settings.userAgentString = ua
            lastAppliedUa = ua
        }
    }

    private fun applyDesktop() {
        val desktop = prefBool("desktop_" + currentHost(), prefBool("desktop_default", false))
        val ua = if (desktop)
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
        else defaultUserAgent
        // Hanya sentuh UA bila benar-benar berubah; UA stabil = sesi awet.
        if (ua != null && ua != lastAppliedUa) {
            web.settings.userAgentString = ua
            lastAppliedUa = ua
        }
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
        body.addView(sectionLabel("Proxy"))
        body.addView(settingRow("⇄", "Proxy Extension", "Proxy gratis browser-only, tanpa izin VPN.", proxyStatusLabel()) { showProxyExtension() })
        body.addView(settingRow("⛉", "VPN", "WireGuard built-in, import config sendiri.", vpnStatusLabel()) { showVpn() })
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
            webCache.values.forEach { cookieManagerFor(it).setAcceptThirdPartyCookies(it, !on) }
            popupWeb?.let { cookieManagerFor(it).setAcceptThirdPartyCookies(it, !on) }
            if (on) toast("Cookie pihak ketiga diblokir: login OAuth bisa gagal")
        })
        body.addView(toggleRow("HTTPS upgrade", "http:// otomatis jadi https://",
            "privacy_https", true, { showExtensions() }))
        body.addView(toggleRow("Referrer protection", "Hanya origin yang dikirim, path tetap privat",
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


    // ---------- 120 Hz + frame meter ----------
    private fun applyRefreshRate() {
        runCatching {
            val attrs = window.attributes
            if (prefBool("pref_120hz", true)) {
                @Suppress("DEPRECATION")
                val disp: Display? = if (android.os.Build.VERSION.SDK_INT >= 30) display
                    else windowManager.defaultDisplay
                val modes = disp?.supportedModes.orEmpty()
                val currentMode = disp?.mode
                val best = modes.filter {
                    currentMode == null ||
                        (it.physicalWidth == currentMode.physicalWidth &&
                            it.physicalHeight == currentMode.physicalHeight)
                }.maxByOrNull { it.refreshRate } ?: modes.maxByOrNull { it.refreshRate }
                if (best != null) {
                    attrs.preferredDisplayModeId = best.modeId
                    attrs.preferredRefreshRate = best.refreshRate
                } else attrs.preferredRefreshRate = 120f
            } else {
                attrs.preferredDisplayModeId = 0
                attrs.preferredRefreshRate = 0f
            }
            window.attributes = attrs
        }
    }

    private fun displayRefreshHz(): Float = runCatching {
        @Suppress("DEPRECATION")
        val d: Display? = if (android.os.Build.VERSION.SDK_INT >= 30) display
            else windowManager.defaultDisplay
        d?.refreshRate ?: 60f
    }.getOrDefault(60f)

    private fun updateFrameMeter() {
        if (!::frameMeter.isInitialized) return
        if (prefBool("pref_frame_meter", false)) {
            frameMeter.visibility = View.VISIBLE
            if (frameCallback == null) startFrameMeter()
        } else {
            frameMeter.visibility = View.GONE
            stopFrameMeter()
        }
    }

    private fun startFrameMeter() {
        val deltas = ArrayDeque<Long>()
        var last = 0L
        var shownAt = 0L
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (last != 0L) {
                    deltas.addLast(frameTimeNanos - last)
                    while (deltas.size > 90) deltas.removeFirst()
                }
                last = frameTimeNanos
                if (frameTimeNanos - shownAt > 500_000_000L && deltas.isNotEmpty()) {
                    shownAt = frameTimeNanos
                    val sorted = deltas.sorted()
                    val p50 = sorted[sorted.size / 2] / 1_000_000.0
                    val avgMs = deltas.average() / 1_000_000.0
                    val fps = if (avgMs > 0) 1000.0 / avgMs else 0.0
                    frameMeter.text = String.format(
                        java.util.Locale.US, "%.0fHz  %.0ffps  p50 %.1fms",
                        displayRefreshHz(), fps, p50
                    )
                }
                if (frameCallback === this) Choreographer.getInstance().postFrameCallback(this)
            }
        }
        frameCallback = cb
        Choreographer.getInstance().postFrameCallback(cb)
    }

    private fun stopFrameMeter() {
        frameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        frameCallback = null
    }

    // ---------- Proxy Extension (browser-only) ----------
    // WebView Android tidak bisa memasang extension Chrome (.crx), jadi
    // fungsi extension proxy dibuat bawaan: ProxyController AndroidX
    // mengarahkan semua WebView MoraNora saja, tanpa VpnService/izin VPN
    // dan tanpa mengubah aplikasi lain. Proxy publik gratis TIDAK aman
    // untuk login: operator tidak dikenal, bisa melihat tujuan situs dan
    // isi HTTP. Karena itu hanya dipakai sesudah konfirmasi user, dites
    // konektivitasnya, dan tidak pernah diklaim aman/privat.
    private fun proxySupported(): Boolean =
        runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE) }
            .getOrDefault(false)

    private fun proxyRules(): List<String> =
        prefStr("proxy_rules", "").lines().map { it.trim() }
            .filter { normalizeProxyRule(it) != null }
            .mapNotNull { normalizeProxyRule(it) }
            .distinct().take(3)

    private fun proxyEnabled(): Boolean = prefBool("proxy_enabled", false) && proxyRules().isNotEmpty()

    private fun proxyStatusLabel(): String = when {
        !proxySupported() -> "No support"
        proxyBusy -> "Testing"
        proxyEnabled() -> "On"
        proxyRules().isNotEmpty() -> "Off"
        else -> "Free"
    }

    private fun normalizeProxyRule(raw: String): String? {
        var value = raw.trim().lowercase()
        if (value.isBlank() || value.contains('@') || value.contains(' ')) return null
        if (!value.contains("://")) value = "http://$value"
        val scheme = value.substringBefore("://")
        if (scheme !in setOf("http", "socks5")) return null
        val authority = value.substringAfter("://").substringBefore('/')
        val host = authority.substringBeforeLast(':', "")
        val port = authority.substringAfterLast(':', "").toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        val hostOk = host == "localhost" ||
            host.matches(Regex("""[a-z0-9.-]+""")) && host.contains('.') &&
            !host.startsWith(".") && !host.endsWith(".") && !host.contains("..")
        return if (hostOk) "$scheme://$host:$port" else null
    }

    private fun applyProxyExtension(reload: Boolean) {
        if (!proxySupported()) {
            if (prefBool("proxy_enabled", false)) {
                setPrefBool("proxy_enabled", false)
                toast("WebView HP ini tidak mendukung proxy override")
            }
            return
        }
        val executor = java.util.concurrent.Executor { command -> runOnUiThread(command) }
        runCatching {
            if (proxyEnabled()) {
                val builder = ProxyConfig.Builder()
                // Tanpa addDirect: proxy mati = gagal, bukan bocor langsung.
                proxyRules().forEach { builder.addProxyRule(it) }
                ProxyController.getInstance().setProxyOverride(builder.build(), executor) {
                    if (reload && ::web.isInitialized) web.reload()
                }
            } else {
                ProxyController.getInstance().clearProxyOverride(executor) {
                    if (reload && ::web.isInitialized) web.reload()
                }
            }
        }.onFailure { toast("Proxy gagal diterapkan: " + (it.message ?: "WebView")) }
    }

    private fun showProxyExtension() {
        val (shell, body) = panelShell("Proxy Extension") { showExtensions() }
        val rules = proxyRules()
        body.addView(panelTitle(
            when {
                !proxySupported() -> "Proxy tidak didukung"
                proxyBusy -> "Mencari proxy yang hidup..."
                proxyEnabled() -> "Proxy nyala"
                else -> "Proxy mati"
            }
        ))
        body.addView(panelDesc(
            "Extension proxy bawaan MoraNora, gratis dan browser-only: " +
                "hanya trafik MoraNora yang lewat proxy, aplikasi lain tidak, " +
                "dan Android tidak meminta izin VPN.\n" +
                "Status: " + proxyStatusLabel() +
                if (rules.isNotEmpty()) "\nServer: " + rules.joinToString("\n") +
                    "\nSumber: " + prefStr("proxy_source", "-") +
                    if (prefStr("proxy_latency", "").isNotBlank())
                        " • tes " + prefStr("proxy_latency", "") else ""
                else "\nBelum ada server tersimpan."
        ))
        if (!proxySupported()) {
            body.addView(panelDesc("Versi WebView di HP ini tidak menyediakan PROXY_OVERRIDE. VPN WireGuard tetap bisa dipakai."))
        } else {
            if (proxyEnabled()) {
                body.addView(actionButton("Matikan proxy", primary = true) {
                    setPrefBool("proxy_enabled", false)
                    applyProxyExtension(reload = true)
                    toast("Proxy mati, koneksi langsung")
                    showProxyExtension()
                })
                body.addView(actionButton("Cek IP publik lewat proxy") {
                    hideOverlay(); web.loadUrl("https://api.ipify.org")
                })
            } else if (rules.isNotEmpty()) {
                body.addView(actionButton("Nyalakan proxy tersimpan", primary = true) {
                    confirmFreeProxy { enableProxy(rules, prefStr("proxy_source", "tersimpan")) }
                })
            }
            body.addView(actionButton(
                if (proxyBusy) "Sedang mencari dan mengetes..." else "Cari & tes proxy gratis",
                primary = !proxyEnabled()
            ) {
                if (!proxyBusy) confirmFreeProxy { findFreeProxies() }
            })
            body.addView(actionButton("Pakai proxy sendiri") {
                inputDialog(
                    "Proxy sendiri",
                    "http://host:port atau socks5://host:port",
                    rules.firstOrNull().orEmpty()
                ) { raw -> testAndSaveManualProxy(raw) }
            })
            if (rules.isNotEmpty()) {
                body.addView(actionButton("Hapus proxy tersimpan") {
                    setPrefBool("proxy_enabled", false)
                    setPrefStr("proxy_rules", "")
                    setPrefStr("proxy_source", "")
                    setPrefStr("proxy_latency", "")
                    applyProxyExtension(reload = true)
                    toast("Proxy tersimpan dihapus")
                    showProxyExtension()
                })
            }
        }
        body.addView(panelDesc(
            "Peringatan proxy gratis publik: server dioperasikan orang tak " +
                "dikenal. Ia bisa melihat situs tujuan dan seluruh isi HTTP, " +
                "serta mencatat trafik. HTTPS mengenkripsi isi, tetapi nama " +
                "situs tetap terlihat. Jangan login, bayar, atau unduh file " +
                "penting lewat proxy publik. Tes MoraNora hanya membuktikan " +
                "proxy hidup dan bisa HTTPS, bukan membuktikan aman. Untuk " +
                "akun SNS, pakai VPN WireGuard dari provider tepercaya. " +
                "Proxy tanpa username/password saja yang didukung."
        ))
        showOverlay(shell)
    }

    private fun confirmFreeProxy(action: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Proxy publik tidak aman untuk login")
            .setMessage(
                "Semua trafik MoraNora akan lewat server orang tak dikenal. " +
                    "Jangan login/bayar/unduh penting saat proxy ini nyala. " +
                    "Lanjutkan hanya untuk browsing biasa?"
            )
            .setNegativeButton("Batal", null)
            .setPositiveButton("Lanjutkan") { _, _ -> action() }
            .show()
    }

    private fun enableProxy(rules: List<String>, source: String, latency: String = "") {
        val clean = rules.mapNotNull { normalizeProxyRule(it) }.distinct().take(3)
        if (clean.isEmpty()) { toast("Proxy tidak valid"); return }
        setPrefStr("proxy_rules", clean.joinToString("\n"))
        setPrefStr("proxy_source", source)
        if (latency.isNotBlank()) setPrefStr("proxy_latency", latency)
        setPrefBool("proxy_enabled", true)
        applyProxyExtension(reload = true)
        toast("Proxy nyala: " + clean.first())
        showProxyExtension()
    }

    private fun testProxyRule(rule: String): Pair<Long, String>? {
        val clean = normalizeProxyRule(rule) ?: return null
        val scheme = clean.substringBefore("://")
        val authority = clean.substringAfter("://")
        val host = authority.substringBeforeLast(':')
        val port = authority.substringAfterLast(':').toInt()
        val started = System.currentTimeMillis()
        return runCatching {
            val type = if (scheme == "socks5") java.net.Proxy.Type.SOCKS
                else java.net.Proxy.Type.HTTP
            val proxy = java.net.Proxy(type, java.net.InetSocketAddress(host, port))
            val conn = (java.net.URL("https://api.ipify.org")
                .openConnection(proxy) as java.net.HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 5000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MoraNora/0.1 proxy-test")
            }
            val ip = conn.inputStream.bufferedReader().use { it.readText().trim() }
            conn.disconnect()
            if (!ip.matches(Regex("""[0-9a-fA-F:.]{3,45}"""))) error("IP tidak valid")
            Pair(System.currentTimeMillis() - started, ip)
        }.getOrNull()
    }

    private fun findFreeProxies() {
        if (proxyBusy) return
        proxyBusy = true
        showProxyExtension()
        toast("Mencari proxy gratis, mengetes yang hidup...")
        Thread {
            val result = runCatching {
                val listUrl = "https://api.proxyscrape.com/v2/?request=displayproxies" +
                    "&protocol=http&timeout=5000&country=all&ssl=yes" +
                    "&anonymity=elite&limit=80"
                val conn = (java.net.URL(listUrl).openConnection()
                    as java.net.HttpURLConnection).apply {
                    connectTimeout = 12000
                    readTimeout = 15000
                    setRequestProperty("User-Agent", "MoraNora/0.1")
                }
                val candidates = conn.inputStream.bufferedReader().useLines { lines ->
                    lines.map { it.trim() }
                        .mapNotNull { normalizeProxyRule(it) }
                        .distinct().take(36).toList()
                }
                conn.disconnect()
                if (candidates.isEmpty()) error("daftar proxy kosong")
                val pool = java.util.concurrent.Executors.newFixedThreadPool(12)
                try {
                    val futures = candidates.map { rule ->
                        pool.submit(java.util.concurrent.Callable {
                            testProxyRule(rule)?.let { Pair(rule, it) }
                        })
                    }
                    futures.mapNotNull {
                        runCatching { it.get(8, java.util.concurrent.TimeUnit.SECONDS) }
                            .getOrNull()
                    }.sortedBy { it.second.first }.take(3)
                } finally {
                    pool.shutdownNow()
                }
            }
            runOnUiThread {
                proxyBusy = false
                result.onSuccess { found ->
                    if (found.isEmpty()) {
                        toast("Tidak ada proxy gratis yang hidup, coba lagi")
                        showProxyExtension()
                    } else {
                        enableProxy(
                            found.map { it.first },
                            "ProxyScrape free elite/SSL",
                            found.first().second.first.toString() + " ms"
                        )
                    }
                }.onFailure {
                    toast("Gagal cari proxy: " + (it.message ?: "jaringan"))
                    showProxyExtension()
                }
            }
        }.start()
    }

    private fun testAndSaveManualProxy(raw: String) {
        val rule = normalizeProxyRule(raw)
        if (rule == null) {
            toast("Format proxy salah: http://host:port atau socks5://host:port")
            return
        }
        if (proxyBusy) return
        proxyBusy = true
        showProxyExtension()
        toast("Mengetes proxy...")
        Thread {
            val tested = testProxyRule(rule)
            runOnUiThread {
                proxyBusy = false
                if (tested == null) {
                    toast("Proxy tidak bisa HTTPS / tidak hidup")
                    showProxyExtension()
                } else {
                    enableProxy(listOf(rule), "proxy sendiri", tested.first.toString() + " ms")
                }
            }
        }.start()
    }

    // ---------- VPN WireGuard built-in ----------
    // Mesin VPN asli (WireGuard GoBackend + VpnService Android), bukan UI
    // palsu. Server TIDAK dibundel: VPN butuh server, jadi user import
    // config .conf dari provider/server sendiri (mis. Proton VPN free,
    // server pribadi, config WARP). Private key hanya tersimpan lokal
    // di filesDir aplikasi, tidak dikirim ke mana pun oleh MoraNora.
    private fun vpnConfigFile() = java.io.File(filesDir, "mora_vpn.conf")
    private fun vpnConfigText(): String =
        runCatching { vpnConfigFile().takeIf { it.exists() }?.readText().orEmpty() }
            .getOrDefault("")
    private fun vpnEndpoint(): String =
        Regex("""(?im)^\s*Endpoint\s*=\s*(.+)$""").find(vpnConfigText())
            ?.groupValues?.get(1)?.trim().orEmpty()
    private fun vpnStatusLabel(): String = when {
        vpnState == "On" -> "On"
        vpnConfigText().isBlank() -> "No config"
        else -> "Off"
    }

    private fun showVpn() {
        val (shell, body) = panelShell("VPN") { showSettings() }
        val hasConfig = vpnConfigText().isNotBlank()
        body.addView(panelTitle(
            if (vpnState == "On") "VPN terhubung" else "VPN mati"
        ))
        body.addView(panelDesc(
            "WireGuard built-in. Status: " + vpnStatusLabel() +
                if (hasConfig) "\nServer: " + vpnEndpoint().ifBlank { "(dari config)" }
                else "\nBelum ada config."
        ))
        if (vpnState == "On") {
            body.addView(actionButton("Putuskan VPN", primary = true) { disconnectVpn() })
        } else if (hasConfig) {
            body.addView(actionButton("Hubungkan VPN", primary = true) { prepareVpn() })
        }
        body.addView(actionButton("Import config .conf", primary = !hasConfig) {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(intent, REQ_VPN_IMPORT)
        })
        body.addView(actionButton("Paste config WireGuard") {
            inputDialog(
                "Paste config WireGuard",
                "[Interface] PrivateKey=... [Peer] PublicKey=... Endpoint=...",
                "", multiline = true
            ) { saveVpnConfig(it) }
        })
        if (hasConfig) {
            body.addView(actionButton("Cek IP publik") {
                hideOverlay(); web.loadUrl("https://api.ipify.org")
            })
            body.addView(actionButton("Hapus config VPN") {
                AlertDialog.Builder(this).setTitle("Hapus config VPN?")
                    .setMessage("Private key di config ikut terhapus dari HP ini.")
                    .setNegativeButton("Batal", null)
                    .setPositiveButton("Hapus") { _, _ ->
                        disconnectVpn()
                        runCatching { vpnConfigFile().delete() }
                        toast("Config VPN dihapus"); showVpn()
                    }.show()
            })
        }
        body.addView(panelDesc(
            "Bisa, VPN-nya built-in, tapi server tidak bisa ikut dibundel " +
                "(server bersama = tidak aman dan cepat mati). Ambil config " +
                "WireGuard gratis dari provider yang kamu percaya, mis. Proton " +
                "VPN free (menu Downloads > WireGuard), atau server sendiri, " +
                "lalu import di sini. Android akan minta izin VPN sekali. " +
                "Selama VPN nyala, semua trafik HP lewat server itu, bukan " +
                "cuma MoraNora. Matikan VPN lain dulu sebelum menghubungkan."
        ))
        showOverlay(shell)
    }

    private fun saveVpnConfig(text: String) {
        val clean = text.trim()
        if (clean.isBlank()) { toast("Config kosong"); return }
        val parsed = runCatching {
            Config.parse(ByteArrayInputStream(clean.toByteArray(Charsets.UTF_8)))
        }
        parsed.onSuccess {
            runCatching { vpnConfigFile().writeText(clean) }
                .onSuccess { toast("Config VPN tersimpan"); showVpn() }
                .onFailure { toast("Gagal simpan config") }
        }.onFailure {
            toast("Config WireGuard tidak valid: " + (it.message ?: "format salah"))
        }
    }

    private fun prepareVpn() {
        if (vpnConfigText().isBlank()) { toast("Import config dulu"); showVpn(); return }
        val intent = VpnService.prepare(this)
        if (intent != null) startActivityForResult(intent, REQ_VPN_PREPARE)
        else connectVpn()
    }

    private fun connectVpn() {
        val text = vpnConfigText()
        if (text.isBlank()) { toast("Import config dulu"); return }
        toast("Menghubungkan VPN...")
        Thread {
            val result = runCatching {
                val config = Config.parse(
                    ByteArrayInputStream(text.toByteArray(Charsets.UTF_8))
                )
                val backend = vpnBackend ?: GoBackend(applicationContext).also {
                    vpnBackend = it
                }
                backend.setState(vpnTunnel, Tunnel.State.UP, config)
            }
            runOnUiThread {
                result.onSuccess {
                    vpnState = "On"; toast("VPN terhubung")
                }.onFailure {
                    vpnState = "Off"
                    toast("VPN gagal: " + (it.message ?: "cek config/server"))
                }
                if (overlayRoot.visibility == View.VISIBLE) showVpn()
            }
        }.start()
    }

    private fun disconnectVpn() {
        Thread {
            runCatching {
                vpnBackend?.setState(vpnTunnel, Tunnel.State.DOWN, null)
            }
            runOnUiThread {
                vpnState = "Off"
                if (overlayRoot.visibility == View.VISIBLE) showVpn()
            }
        }.start()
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
        body.addView(panelTitle("Halaman ini"))
        body.addView(actionButton("Scroll to top") {
            hideOverlay(); web.evaluateJavascript("window.scrollTo(0,0)", null)
        })
        body.addView(actionButton("Add to Home screen") { hideOverlay(); addHomeShortcut() })
        body.addView(actionButton("Zoom " + prefInt("zoom", 100) + "%") { showZoom() })
        body.addView(divider().apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(22)
        })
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
            val cookie = activeCookieManager().getCookie(url)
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
                    activeCookieManager().getCookie(pageUrl)?.let { setRequestProperty("Cookie", it) }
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
                val cm = activeCookieManager()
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
        val raw = activeCookieManager().getCookie(currentUrl()).orEmpty()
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
        val host = currentHost(); val cm = activeCookieManager()
        val raw = cm.getCookie(currentUrl()).orEmpty()
        raw.split(';').map { it.trim().substringBefore('=') }.filter { it.isNotEmpty() }.forEach { name ->
            listOf(host, ".$host").forEach { domain ->
                cm.setCookie(currentUrl(), "$name=; Domain=$domain; Path=/; Max-Age=0")
            }
        }
        cm.flush()
        runCatching { activeWebStorage().deleteOrigin(Uri.parse(currentUrl()).scheme + "://" + host) }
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
        body.addView(settingRow("⇄", "Proxy Extension", "Cari dan tes proxy gratis, hanya MoraNora.", proxyStatusLabel()) { showProxyExtension() })
        body.addView(settingRow("⛉", "VPN", "WireGuard built-in, import config sendiri.", vpnStatusLabel()) { showVpn() })
        body.addView(sectionLabel("Accounts & Data"))
        body.addView(settingRow("◎", "Profiles & Sessions", "Multiple accounts with separate cookies and browsing state.") { showProfiles() })
        body.addView(settingRow("⚑", "Bookmarks", "Manage pinned websites.") { showBookmarks() })
        body.addView(settingRow("⌕", "Search", "Manage search providers.", prefStr("search_provider", "DuckDuckGo")) { showSearch() })
        body.addView(settingRow("↻", "Sync", "Bookmarks and settings sync across devices.", "LOCAL") { showSync() })
        body.addView(settingRow("⤓", "Backup", "Export or restore settings, bookmarks and user styles.") { showSync() })
        body.addView(sectionLabel("About"))
        body.addView(settingRow("ⓘ", "About", "Version info, source code, and support links.", "v0.1.0-mora.14") { showAbout() })
        body.addView(settingRow("☷", "Changelog", "Recent releases and fixes from GitHub.") { showChangelog() })
        showOverlay(shell)
    }

    private fun showPreferences() {
        val (shell, body) = panelShell("Preferences") { showSettings() }
        body.addView(sectionLabel("Kelancaran 120 Hz"))
        body.addView(toggleRow("Mode 120 Hz", "Minta refresh rate tertinggi layar (target 120 Hz)", "pref_120hz", true,
            { showPreferences() }) { applyRefreshRate() })
        body.addView(toggleRow("Frame meter", "Pill fps + p50 frame time buat bukti kelancaran", "pref_frame_meter", false,
            { showPreferences() }) { updateFrameMeter() })
        body.addView(panelDesc("120 fps tidak diklaim tanpa bukti: nyalakan frame meter, scroll, lihat fps/p50 di HP. WebView tetap mengikuti kemampuan situs dan GPU."))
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
        body.addView(sectionLabel("Kompatibilitas website"))
        body.addView(toggleRow("Popup & jendela baru", "Login OAuth, pembayaran, target=_blank", "compat_popups", true,
            { showPreferences() }) { on ->
            web.settings.setSupportMultipleWindows(on)
            web.settings.javaScriptCanOpenWindowsAutomatically = on
        })
        body.addView(toggleRow("Blokir popunder", "Popup tanpa ketukan ditolak, player tidak tertutup iklan", "compat_popunder", true,
            { showPreferences() }))
        body.addView(toggleRow("Mixed content", "Aset http di halaman https tetap dimuat", "compat_mixed", true,
            { showPreferences() }) { on ->
            web.settings.mixedContentMode = if (on)
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            else WebSettings.MIXED_CONTENT_NEVER_ALLOW
            web.reload()
        })
        body.addView(toggleRow("Kamera & mikrofon", "Situs bisa minta izin saat dibutuhkan", "compat_media", true,
            { showPreferences() }))
        body.addView(toggleRow("Lokasi", "Situs bisa minta izin lokasi saat dibutuhkan", "compat_location", true,
            { showPreferences() }) { on -> web.settings.setGeolocationEnabled(on) })
        body.addView(toggleRow("Tetap di web (anti paksa aplikasi)", "Blokir intent/deep-link ke aplikasi, link Play Store, unduhan APK, dan banner install app. Matikan bila pembayaran butuh aplikasi lain", "stay_in_web", true,
            { showPreferences() }) { injectExtensions() })
        body.addView(toggleRow("Buka aplikasi lain", "Link tel:, mailto:, intent: diteruskan ke aplikasi (kalah dari Tetap di web)", "compat_external", true,
            { showPreferences() }))
        body.addView(panelDesc(
            "Hampir semua website jalan di mesin WebView Android. Yang tidak bisa: " +
            "ekstensi Chrome, WebUSB/WebSerial, dan DRM Widevine L1 (Netflix HD dsb)."
        ))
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
        body.addView(sectionLabel("Multi-akun per SNS"))
        body.addView(panelDesc(
            "Akun 1/2/3 per SNS dengan cookie dan storage terpisah, ganti " +
                "tanpa logout dan tanpa restart. Juga bisa dari chip akun " +
                "atau tekan lama SNS di drawer."
        ))
        SNS_LIST.forEach { site ->
            body.addView(settingRow(
                site.name.first().uppercase(), site.name,
                "Aktif: " + activeAccount(site).label,
                accountsFor(site).size.toString() + " akun"
            ) { showAccounts(site) { showProfiles() } })
        }
        body.addView(sectionLabel("Profil global"))
        body.addView(panelDesc("Tiap profil global cookie dan storage terpisah. Ganti profil global me-restart app."))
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
            if (!k.startsWith("proxy_") && k != "pending_profile_deletes") {
                p.put(k, JSONObject().put("t", v?.javaClass?.simpleName ?: "String").put("v", v?.toString() ?: ""))
            }
        }
        root.put("app", "MoraNora").put("version", "0.1.0-mora.14").put("prefs", p)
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
                if (k.startsWith("proxy_") || k == "pending_profile_deletes") continue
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
        body.addView(panelTitle("MoraNora v0.1.0-mora.14"))
        body.addView(panelDesc(
            "SNS browser AMOLED hitam-putih, Rust core + WebView.\n" +
            "Clone fitur Nora (nonbili/Nora v0.9.10, AGPL-3.0), kode ditulis ulang.\n" +
            "Extension AdBlock + Privacy + Proxy gratis browser-only.\n" +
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
            "mora.14 — Tetap di web: website tidak bisa lagi memaksa download APK atau menyuruh buka aplikasi lain. Intent/market/deep-link aplikasi dan link Play Store diblokir (fallback web intent tetap dibuka), unduhan .apk ditolak, banner install/open app disembunyikan. Toggle Settings > Preferences > Tetap di web, default nyala; matikan bila pembayaran butuh aplikasi lain. tel/mailto/sms/geo dari ketukan tetap jalan.\n\n" +
            "mora.13 — Fix logout X + semua SNS: popup login/OAuth sekarang memakai profil akun yang sama (dulu cookie auth_token X nyangkut di profil Default), x.com/twitter.com/twimg dianggap satu situs sesi, host API/auth tidak diblokir AdBlock/Privacy, host halaman dibaca per-request bukan global, UA mobile dibekukan supaya update WebView tidak mengubah identitas sesi, toggle hapus-cookie-saat-keluar + blokir cookie pihak ketiga dimatikan sekali, flush cookie semua profil termasuk popup. Login sekali lagi sesudah update, sesudah itu harus persisten.\n\n" +
            "mora.12 — Icon launcher diperkecil masuk safe-zone adaptive icon (inset 15%), pesut tengkorak koboy tidak lagi kepotong mask bulat/squircle, background tactical camo tetap.\n\n" +
            "mora.11 — Icon baru: background tactical camo ala Discord, pesut tengkorak koboy diberi outline gelap + shadow supaya lebih tegas dan terbaca di launcher.\n\n" +
            "mora.10 — Panel akun tidak lagi stuck di belakang drawer: drawer ditutup sebelum panel akun dibuka dan overlay selalu di atas drawer. Buka drawer tanpa bangun ulang isi (animasi murni), animasi lama dibatalkan supaya tidak nyangkut, refresh rate 120 Hz diterapkan ulang tiap kembali ke app, cookie login di-flush juga saat sistem mau membunuh proses. Login tetap tersimpan sesudah keluar/update APK (selama tidak uninstall/hapus data).\n\n" +
            "mora.9 — Player video situs streaming/dewasa jalan: request media (mp4/m3u8/segmen) tidak lagi diblokir AdBlock/Privacy, referrer jadi origin saja supaya CDN video tidak menolak 403, popunder tanpa ketukan ditolak agar player tidak tertutup iklan, video dipaksa inline + preload, dialog gagal muat menawarkan Proxy Extension bila situs diblokir ISP.\n\n" +
            "mora.9 — Multi-akun per SNS: Akun 1/2/3 (maks 5) per SNS, cookie + storage terpisah via multi-profile WebView, ganti dari chip akun/tekan lama di drawer atau Settings > Profiles & Sessions, tanpa logout dan tanpa restart. Akun 1 memakai login yang sudah ada. Tambah/ubah nama/hapus akun; hapus akun membersihkan data profilnya. WebView lama tanpa multi-profile hanya bisa Akun 1.\n\n" +
            "mora.8 — Menu ⋮ simple: 4 aksi cepat + 5 baris. Sesi login awet: cookie di-flush tiap halaman selesai, AdBlock/Privacy tidak lagi memblokir API satu domain (graph.facebook.com dsb), UA tidak ganti di tengah sesi, hapus-cookie-saat-keluar hanya saat app benar-benar ditutup.\n\n" +
            "mora.7 — Proxy Extension bawaan: cari + tes proxy HTTP gratis elite/SSL, fallback 3 server, proxy manual HTTP/SOCKS5, browser-only tanpa izin VPN. Proxy publik tidak dipercaya untuk login.\n\n" +
            "mora.6 — Mode 120 Hz (refresh rate tertinggi) + frame meter fps/p50, VPN WireGuard built-in (import config .conf/paste, connect/disconnect, status), scroll WebView tanpa overscroll/scrollbar. Server VPN tidak dibundel: pakai config provider/server sendiri.\n\n" +
            "mora.5 — Kompatibilitas website seluas mungkin: popup OAuth, upload file, " +
            "fullscreen video, kamera/mikrofon/lokasi, dialog JS, skema aplikasi lain, " +
            "mixed content, unduhan blob/data, halaman error + retry, state tersimpan, " +
            "AdBlock tidak memblokir first-party, build minify.\n\n" +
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
        if (requestCode == REQ_FILE_CHOOSER) {
            val callback = filePathCallback; filePathCallback = null
            val uris = mutableListOf<Uri>()
            if (resultCode == RESULT_OK && data != null) {
                data.data?.let { uris.add(it) }
                data.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { uris.add(it) }
                }
            }
            callback?.onReceiveValue(
                if (uris.isEmpty()) null else uris.distinct().toTypedArray()
            )
            return
        }
        if (requestCode == REQ_VPN_PREPARE) {
            if (resultCode == RESULT_OK) connectVpn() else toast("Izin VPN ditolak")
            return
        }
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        when (requestCode) {
            REQ_EXPORT_COOKIES, REQ_EXPORT_BACKUP -> runCatching {
                contentResolver.openOutputStream(uri)?.use { it.write(pendingExportText.toByteArray()) }
                toast("File disimpan")
            }.onFailure { toast("Gagal simpan file") }
            REQ_VPN_IMPORT -> runCatching {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                saveVpnConfig(text)
            }.onFailure { toast("Gagal baca config VPN") }
            REQ_IMPORT_BACKUP -> runCatching {
                val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                importBackup(text)
            }.onFailure { toast("Gagal baca file") }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (!::web.isInitialized) return
        val url = intent?.getStringExtra("open_url")
            ?: intent?.takeIf { it.action == Intent.ACTION_VIEW }?.dataString
            ?: intent?.takeIf { it.action == Intent.ACTION_SEND }
                ?.getStringExtra(Intent.EXTRA_TEXT)
                ?.let { Regex("""https?://\S+""").find(it)?.value }
        if (!url.isNullOrBlank()) web.loadUrl(url)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::web.isInitialized) web.saveState(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_WEB_PERMISSION -> {
                val request = pendingPermission; pendingPermission = null
                if (request == null) return
                val granted = request.resources.filter { resource ->
                    when (resource) {
                        PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                            checkSelfPermission(Manifest.permission.CAMERA) ==
                                PackageManager.PERMISSION_GRANTED
                        PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                            checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                                PackageManager.PERMISSION_GRANTED
                        else -> true
                    }
                }.toTypedArray()
                if (granted.isEmpty()) request.deny() else request.grant(granted)
            }
            REQ_GEO_PERMISSION -> {
                val ok = grantResults.any { it == PackageManager.PERMISSION_GRANTED }
                pendingGeoOrigin?.let { pendingGeoCallback?.invoke(it, ok, false) }
                pendingGeoOrigin = null; pendingGeoCallback = null
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyRefreshRate()
        if (::web.isInitialized) { applyCookiePolicy(web); web.onResume() }
        usageHandler.removeCallbacks(usageRunnable)
        usageHandler.postDelayed(usageRunnable, 30000)
        if (::frameMeter.isInitialized) updateFrameMeter()
    }

    override fun onPause() {
        stopFrameMeter()
        usageHandler.removeCallbacks(usageRunnable)
        if (::web.isInitialized) web.onPause()
        flushCookies(force = true)
        super.onPause()
    }

    override fun onStop() {
        flushCookies(force = true)
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        // Sistem mau membunuh proses: simpan cookie login ke disk dulu.
        flushCookies(force = true)
        super.onTrimMemory(level)
    }

    override fun onDestroy() {
        closePopup()
        filePathCallback?.onReceiveValue(null); filePathCallback = null
        pendingPermission?.deny(); pendingPermission = null
        // Flush semua profil akun sebelum WebView dihancurkan.
        flushCookies(force = true)
        val clearManagers = mutableSetOf(CookieManager.getInstance())
        webCache.values.forEach { clearManagers.add(cookieManagerFor(it)) }
        webCache.values.toList().forEach { view ->
            view.stopLoading()
            (view.parent as? ViewGroup)?.removeView(view)
            view.destroy()
        }
        webCache.clear()
        // Hapus cookie hanya bila user benar-benar menutup app, bukan saat
        // rotasi/recreate/update. Dulu onDestroy apa pun = logout semua.
        if (isFinishing && prefBool("privacy_clear_exit", false)) {
            runCatching {
                // Semua profil akun, bukan cuma profil utama.
                val managers = clearManagers
                if (multiProfileSupported()) {
                    ProfileStore.getInstance().allProfileNames.forEach { name ->
                        ProfileStore.getInstance().getProfile(name)
                            ?.let { managers.add(it.cookieManager) }
                    }
                }
                managers.forEach { it.removeAllCookies(null); it.flush() }
            }
        } else flushCookies(force = true)
        super.onDestroy()
    }


    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            customView != null -> webChromeHideCustom()
            popupHolder != null -> closePopup()
            overlayRoot.visibility == View.VISIBLE -> hideOverlay()
            drawerOpen -> closeDrawer()
            web.canGoBack() -> web.goBack()
            else -> super.onBackPressed()
        }
    }
}
