package com.zamazmi.gs1300home

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : Activity(), LocationListener {

    enum class Tile { WAZE, SPEEDO, CARDO, YOUTUBE }

    companion object {
        const val BG = 0xFF0B0D10.toInt()
        const val CARD = 0xFF12161C.toInt()
        const val PILL = 0xFF1B2129.toInt()
        const val PILL_LINE = 0xFF2A323D.toInt()
        const val BMW_BLUE = 0xFF1C69D4.toInt()
        var splashShown = false
        const val PLATE = "VRH 722"
        const val M_LIGHT = 0xFF81C4FF.toInt()
        const val M_DARK = 0xFF16588E.toInt()
        const val M_RED = 0xFFE7222E.toInt()
        const val TEXT = 0xFFF3F5F7.toInt()
        const val MUTED = 0xFF9AA4B2.toInt()
        const val GREEN = 0xFF3DD68C.toInt()
        const val AMBER = 0xFFF5A524.toInt()
        const val RED = 0xFFE5484D.toInt()
        const val WAZE_BLUE = 0xFF3BB4F2.toInt()
        const val DARK = 0xFF0B0D10.toInt()

        const val PKG_WAZE = "com.waze"
        const val PKG_NEWPIPE = "org.schabi.newpipe"
        const val NEWPIPE_URL = "https://github.com/TeamNewPipe/NewPipe/releases/latest"
        const val REQ_PERMS = 7
        const val MY_REPO = "getfmtech/gs1300-home"
        const val NEWPIPE_REPO = "TeamNewPipe/NewPipe"
        const val ACTION_INSTALL_DONE = "com.zamazmi.gs1300home.INSTALL_DONE"
    }

    private var scale = 1f
    private var fontRegular: Typeface = Typeface.DEFAULT
    private var fontBold: Typeface = Typeface.DEFAULT_BOLD
    private var fontHeavy: Typeface = Typeface.DEFAULT_BOLD
    private lateinit var prefs: SharedPreferences
    private lateinit var grid: LinearLayout
    private lateinit var drawer: FrameLayout
    private var bigTileView: View? = null
    private lateinit var frameView: FrameLayout
    private lateinit var frameInner: View
    private lateinit var splashView: View
    private var framedIntent: Intent? = null
    private var frameOpenedAt = 0L
    private var dashboardOpenedAt = 0L
    private val order = mutableListOf(Tile.WAZE, Tile.SPEEDO, Tile.CARDO, Tile.YOUTUBE)

    // Live views, rebuilt each time the tiles are drawn
    private val speedViews = mutableListOf<TextView>()
    private val topSpeedViews = mutableListOf<TextView>()
    private val cardoViews = mutableListOf<TextView>()

    private class Chip(val icon: ImageView, val label: TextView)
    private lateinit var clockView: TextView
    private lateinit var netChip: Chip
    private lateinit var btChip: Chip
    private lateinit var gpsChip: Chip
    private lateinit var frameNetChip: Chip
    private lateinit var frameBtChip: Chip
    private lateinit var frameGpsChip: Chip

    private val handler = Handler(Looper.getMainLooper())
    private var lastFixAt = 0L
    private var currentKmh = 0
    private var locationOn = false

    private var a2dp: BluetoothProfile? = null
    private var headset: BluetoothProfile? = null

    private val ticker = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, 2000)
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 28) {
            try {
                org.lsposed.hiddenapibypass.HiddenApiBypass.addHiddenApiExemptions("Landroid/app/ActivityOptions;")
            } catch (t: Throwable) {
                android.util.Log.w("GS1300Box", "bypass failed: $t")
            }
        }
        prefs = getSharedPreferences("gs1300", Context.MODE_PRIVATE)
        loadOrder()

        // Size everything from the whole screen, not the area left after system bars
        val (sw, sh) = if (Build.VERSION.SDK_INT >= 30) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
        scale = min(sw / 1024f, sh / 600f).coerceIn(0.5f, 3f)
        fontRegular = resources.getFont(R.font.inter_regular)
        fontBold = resources.getFont(R.font.inter_bold)
        fontHeavy = resources.getFont(R.font.inter_extrabold)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Hide floating buttons that other apps draw on top, while our home screen is showing
        if (Build.VERSION.SDK_INT >= 31) window.setHideOverlayWindows(true)
        setContentView(buildRoot())
        hideStatusBar()
        askPermissions()
        setupBluetoothProfiles()
        renderTiles()
        if (!splashShown) {
            splashShown = true
            handler.postDelayed({ hideSplash() }, 2500)
        } else {
            splashView.visibility = View.GONE
        }
    }

    override fun onStart() {
        super.onStart()
        startLocation()
        handler.post(ticker)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(ticker)
        stopLocation()
    }

    override fun onResume() {
        super.onResume()
        // Home screen came back to the front: remove the panel (but not in the moment it was opened)
        if (SystemClock.elapsedRealtime() - dashboardOpenedAt > 2500) DashboardOverlay.hide()
        hideStatusBar()
        if (intent?.getBooleanExtra("open_drawer", false) == true) {
            intent.removeExtra("open_drawer")
            showDrawer()
        }
        handleBoxTest(intent)
        renderTiles() // picks up apps installed while we were away
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideStatusBar()
        // While the framed app is on screen we never get focus; getting it back means it was closed
        if (hasFocus && ::frameView.isInitialized && frameView.visibility == View.VISIBLE &&
            SystemClock.elapsedRealtime() - frameOpenedAt > 3000) exitFrame()
    }

    @Deprecated("Launcher: back does nothing")
    override fun onBackPressed() {
        // Home screen: stay here, but close the app list if it is open
        if (::frameView.isInitialized && frameView.visibility == View.VISIBLE) exitFrame()
        else if (::drawer.isInitialized && drawer.visibility == View.VISIBLE) hideDrawer()
    }

    override fun onDestroy() {
        super.onDestroy()
        val adapter = btAdapter()
        try {
            a2dp?.let { adapter?.closeProfileProxy(BluetoothProfile.A2DP, it) }
            headset?.let { adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun px(v: Float): Int = (v * scale).roundToInt()

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = s
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
            setTextColor(color)
            typeface = if (bold) fontBold else fontRegular
            includeFontPadding = false
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun rounded(color: Int, radius: Float, stroke: Int? = null, strokeW: Float = 2f) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radius * scale
            if (stroke != null) setStroke(max(1, px(strokeW)), stroke)
        }

    private fun icon(res: Int, tint: Int, size: Float): ImageView = ImageView(this).apply {
        setImageResource(res)
        imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    private fun iconBox(res: Int, bg: Int, fg: Int, box: Float, radius: Float, iconSize: Float): FrameLayout =
        FrameLayout(this).apply {
            background = rounded(bg, radius)
            val img = ImageView(this@MainActivity).apply {
                setImageResource(res)
                imageTintList = ColorStateList.valueOf(fg)
            }
            addView(img, FrameLayout.LayoutParams(px(iconSize), px(iconSize), Gravity.CENTER))
            layoutParams = LinearLayout.LayoutParams(px(box), px(box))
        }

    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    private fun installed(pkg: String): Boolean =
        packageManager.getLaunchIntentForPackage(pkg) != null

    // ---------------------------------------------------------------- layout

    private fun buildRoot(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(px(20f), px(14f), px(20f), px(20f))
        }
        root.addView(buildHeader(), lp(MATCH, px(44f)))

        val stripe = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (c in listOf(M_LIGHT, M_DARK, M_RED)) {
            stripe.addView(View(this).apply { setBackgroundColor(c) }, lp(0, MATCH, 1f))
        }
        root.addView(stripe, lp(MATCH, px(6f)).apply { topMargin = px(12f) })

        grid = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(grid, lp(MATCH, 0, 1f).apply { topMargin = px(12f) })

        drawer = FrameLayout(this).apply {
            setBackgroundColor(BG)
            visibility = View.GONE
            isClickable = true
        }
        frameView = buildFrame()
        splashView = buildSplash()
        return FrameLayout(this).apply {
            addView(root, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(drawer, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(frameView, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(splashView, FrameLayout.LayoutParams(MATCH, MATCH))
        }
    }

    // ---------------------------------------------------------------- app drawer

    private fun headerButton(res: Int, label: String, onTap: () -> Unit): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(PILL, 10f, PILL_LINE, 1f)
            setPadding(px(13f), 0, px(13f), 0)
            minimumHeight = px(34f)
            addView(icon(res, TEXT, 18f))
            addView(text(label, 15f, TEXT), lp(WRAP, WRAP).apply { leftMargin = px(7f) })
            isClickable = true
            setOnClickListener { onTap() }
        }

    /** Opens Accessibility settings so the Remote Helper can be switched on (hidden from the menu). */
    private fun openRemoteSetup() {
        if (RemoteHelperService.instance != null) {
            val code = RemoteHelperService.secret(this)
            AlertDialog.Builder(this)
                .setTitle("Remote Helper is ON")
                .setMessage("Send this code to Claude:\n\n$code\n\nClaude can only control the screen while the bike is stopped.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        toast("Turn on 'GS1300 Remote Helper' in the list")
        if (!safeStart(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)))
            toast("Accessibility settings are blocked on this screen")
    }

    /** Opens Developer options directly (the screen maker hides it from the Settings menu). */
    private fun openDeveloperOptions() {
        val on = try {
            Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        } catch (_: Exception) { false }
        toast(if (on) "Developer options: ON" else "Developer options: OFF - turn on 'Use developer options' at the top")
        val tries = listOf(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS),
            Intent().setClassName("com.android.settings", "com.android.settings.Settings\$DevelopmentSettingsDashboardActivity"),
            Intent().setClassName("com.android.settings", "com.android.settings.DevelopmentSettings")
        )
        for (i in tries) if (safeStart(i)) return
        toast("Developer options is blocked on this screen")
    }

    private fun showDrawer() {
        drawer.removeAllViews()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(28f), px(20f), px(28f), px(20f))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(text("All apps", 26f, TEXT, true), lp(0, WRAP, 1f))
            addView(headerButton(R.drawable.ic_gear, "Remote") { openRemoteSetup() })
            addView(headerButton(R.drawable.ic_gear, "Developer") { openDeveloperOptions() },
                lp(WRAP, WRAP).apply { leftMargin = px(12f) })
            addView(headerButton(R.drawable.ic_grid, "Check update") { checkForUpdate() },
                lp(WRAP, WRAP).apply { leftMargin = px(12f) })
            addView(headerButton(R.drawable.ic_gear, "Settings") { hideDrawer(); safeStart(Intent(Settings.ACTION_SETTINGS)) },
                lp(WRAP, WRAP).apply { leftMargin = px(12f) })
            addView(headerButton(R.drawable.ic_home, "Close") { hideDrawer() }, lp(WRAP, WRAP).apply { leftMargin = px(12f) })
        }
        col.addView(top)

        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != packageName }
            .sortedBy { it.loadLabel(packageManager).toString().lowercase(Locale.US) }

        val perRow = 6
        var row: LinearLayout? = null
        apps.forEachIndexed { i, ri ->
            if (i % perRow == 0) {
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row = r
                col.addView(r, lp(MATCH, WRAP).apply { topMargin = px(18f) })
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                isClickable = true
                val img = ImageView(this@MainActivity).apply { setImageDrawable(ri.loadIcon(packageManager)) }
                addView(img, lp(px(64f), px(64f)))
                addView(text(ri.loadLabel(packageManager).toString(), 14f, TEXT).apply { gravity = Gravity.CENTER },
                    lp(MATCH, WRAP).apply { topMargin = px(6f) })
                setOnClickListener {
                    hideDrawer()
                    val i2 = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setClassName(ri.activityInfo.packageName, ri.activityInfo.name)
                    safeStart(i2)
                }
            }
            row?.addView(item, lp(0, WRAP, 1f))
        }
        // pad the last row so items keep their size
        val rest = (perRow - apps.size % perRow) % perRow
        repeat(rest) { row?.addView(View(this), lp(0, 1, 1f)) }

        drawer.addView(ScrollView(this).apply { addView(col) }, FrameLayout.LayoutParams(MATCH, MATCH))
        drawer.visibility = View.VISIBLE
    }

    private fun hideDrawer() {
        drawer.visibility = View.GONE
        drawer.removeAllViews()
    }

    private fun buildHeader(): View {
        val h = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.logo_m)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        h.addView(logo, lp(WRAP, px(40f)))
        h.addView(text("BMW Motorrad", 22f, TEXT, true), lp(WRAP, WRAP).apply { leftMargin = px(14f) })
        clockView = text("", 20f, MUTED)
        h.addView(clockView, lp(WRAP, WRAP).apply { leftMargin = px(24f) })
        h.addView(View(this), lp(0, 1, 1f))

        netChip = chip(R.drawable.ic_wifi, "Internet")
        btChip = chip(R.drawable.ic_bt, "Bluetooth")
        gpsChip = chip(R.drawable.ic_pin, "GPS")
        h.addView(statusButtons(listOf(netChip, btChip, gpsChip), inFrame = false), lp(WRAP, px(34f)))
        return h
    }

    /** Internet / Bluetooth / GPS status boxes plus Apps and Settings buttons, all one style (Header B). */
    private fun statusButtons(chips: List<Chip>, inFrame: Boolean): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val chipTaps = listOf(Settings.ACTION_WIFI_SETTINGS, Settings.ACTION_BLUETOOTH_SETTINGS,
            Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        for ((i, c) in chips.withIndex()) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(PILL, 10f, PILL_LINE, 1f)
                setPadding(px(13f), 0, px(13f), 0)
                minimumHeight = px(34f)
                addView(c.icon)
                addView(c.label, lp(WRAP, WRAP).apply { leftMargin = px(7f) })
                isClickable = true
                setOnClickListener { safeStart(Intent(chipTaps[i])) }
            }
            row.addView(box, lp(WRAP, px(34f)).apply { if (i > 0) leftMargin = px(8f) })
        }
        row.addView(headerButton(R.drawable.ic_grid, "Apps") {
            if (inFrame) exitFrame()
            showDrawer()
        }, lp(WRAP, px(34f)).apply { leftMargin = px(14f) })
        row.addView(headerButton(R.drawable.ic_gear, "Settings") { safeStart(Intent(Settings.ACTION_SETTINGS)) },
            lp(WRAP, px(34f)).apply { leftMargin = px(8f) })
        return row
    }

    private fun chip(res: Int, label: String) = Chip(icon(res, MUTED, 18f), text(label, 15f, 0xFFC9D1DA.toInt()))

    private fun renderTiles() {
        if (!::grid.isInitialized) return
        grid.removeAllViews()
        speedViews.clear(); topSpeedViews.clear(); cardoViews.clear()

        val big = buildTile(order[0], true)
        bigTileView = big
        grid.addView(big, lp(0, MATCH, 1.55f))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        order.drop(1).forEachIndexed { i, t ->
            col.addView(buildTile(t, false), lp(MATCH, 0, 1f).apply { if (i > 0) topMargin = px(14f) })
        }
        grid.addView(col, lp(0, MATCH, 1f).apply { leftMargin = px(16f) })
        refreshStatus()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildTile(t: Tile, big: Boolean): View {
        val card = LinearLayout(this).apply {
            background = rounded(CARD, 24f, BMW_BLUE, 2f)
            if (big) setPadding(px(28f), px(28f), px(28f), px(28f))
            else setPadding(px(22f), px(12f), px(22f), px(12f))
        }
        if (t == Tile.SPEEDO) buildSpeedo(card, big) else buildApp(card, t, big)

        // Tap = open, double tap (2 taps within 0.5 s) = Waze dashboard / move tile to the big box
        var downX = 0f; var downY = 0f
        card.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = ev.x; downY = ev.y }
                MotionEvent.ACTION_UP -> {
                    if (abs(ev.x - downX) < px(30f) && abs(ev.y - downY) < px(30f)) onTileTap(t)
                }
            }
            true
        }
        return card
    }

    private var lastTapTile: Tile? = null
    private var lastTapAt = 0L
    private var pendingSingle: Runnable? = null

    private fun onTileTap(t: Tile) {
        val now = SystemClock.elapsedRealtime()
        if (lastTapTile == t && now - lastTapAt < 500) {
            pendingSingle?.let { handler.removeCallbacks(it) }
            pendingSingle = null; lastTapTile = null
            if (t == Tile.WAZE && order[0] == Tile.WAZE) { toast("Opening dashboard..."); openDashboard() }
            else makeBig(t)
            return
        }
        lastTapTile = t; lastTapAt = now
        pendingSingle?.let { handler.removeCallbacks(it) }
        val r = Runnable { pendingSingle = null; lastTapTile = null; openTile(t) }
        pendingSingle = r
        handler.postDelayed(r, 500)
    }

    private fun buildApp(card: LinearLayout, t: Tile, big: Boolean) {
        val title: String
        val res: Int
        val bg: Int
        val fg: Int
        var sub: String
        var subColor = MUTED
        when (t) {
            Tile.WAZE -> {
                title = "Waze"; res = R.drawable.ic_nav; bg = WAZE_BLUE; fg = DARK
                sub = if (big) "Tap to open" else "Navigation"
                if (!installed(PKG_WAZE)) { sub = "Not installed: tap to install"; subColor = AMBER }
            }
            Tile.YOUTUBE -> {
                title = "YouTube"; res = R.drawable.ic_play; bg = RED; fg = Color.WHITE
                sub = "Ad-free"
                if (!installed(PKG_NEWPIPE)) { sub = "Tap to install player"; subColor = AMBER }
            }
            else -> {
                title = "Cardo"; res = R.drawable.ic_headset; bg = AMBER; fg = DARK
                sub = "Checking..."
            }
        }

        val titleView = text(title, if (big) 60f else 26f, TEXT, true)
        val subView = text(sub, if (big) 18f else 15f, subColor)
        if (t == Tile.CARDO) cardoViews.add(subView)

        val words = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleView)
            addView(subView, lp(WRAP, WRAP).apply { topMargin = px(if (big) 8f else 4f) })
        }

        if (big) {
            card.orientation = LinearLayout.VERTICAL
            val top = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(iconBox(res, bg, fg, 112f, 32f, 60f))
                addView(words, lp(0, WRAP, 1f).apply { leftMargin = px(24f) })
            }
            card.addView(top, lp(MATCH, WRAP))
            card.addView(View(this), lp(MATCH, 0, 1f))
            if (t == Tile.WAZE) {
                card.addView(text("Go straight to:", 15f, MUTED), lp(WRAP, WRAP))
                val pills = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                pills.addView(pill(R.drawable.ic_home, "Home", "dest_home"))
                pills.addView(pill(R.drawable.ic_shop, "Shop", "dest_shop"),
                    lp(WRAP, WRAP).apply { leftMargin = px(12f) })
                card.addView(pills, lp(WRAP, WRAP).apply { topMargin = px(10f) })
            }
        } else {
            card.orientation = LinearLayout.HORIZONTAL
            card.gravity = Gravity.CENTER_VERTICAL
            card.addView(iconBox(res, bg, fg, 64f, 20f, 34f))
            card.addView(words, lp(0, WRAP, 1f).apply { leftMargin = px(16f) })
        }
    }

    private fun pill(res: Int, label: String, key: String): View {
        val p = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(PILL, 16f, PILL_LINE, 1f)
            setPadding(px(20f), px(14f), px(20f), px(14f))
            addView(icon(res, BMW_BLUE, 24f))
            addView(text(label, 20f, TEXT, true), lp(WRAP, WRAP).apply { leftMargin = px(10f) })
            isClickable = true
        }
        p.setOnClickListener {
            val dest = prefs.getString(key, "") ?: ""
            if (dest.isBlank()) askDestination(key, label) else navigateTo(dest)
        }
        p.setOnLongClickListener { askDestination(key, label); true }
        return p
    }

    private fun buildSpeedo(card: LinearLayout, big: Boolean) {
        val speed = text("0", if (big) 200f else 72f, TEXT, true)
        val unit = text("km/h", if (big) 28f else 18f, MUTED)
        val top = text("", if (big) 20f else 14f, MUTED)
        speedViews.add(speed); topSpeedViews.add(top)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            addView(speed)
            addView(unit, lp(WRAP, WRAP).apply { leftMargin = px(8f); bottomMargin = px(if (big) 24f else 8f) })
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row)
            addView(top, lp(WRAP, WRAP).apply { topMargin = px(4f) })
        }
        if (big) {
            card.orientation = LinearLayout.VERTICAL
            card.gravity = Gravity.CENTER
            card.addView(col, lp(WRAP, WRAP))
        } else {
            card.orientation = LinearLayout.HORIZONTAL
            card.gravity = Gravity.CENTER_VERTICAL
            card.addView(col, lp(0, WRAP, 1f))
            card.addView(icon(R.drawable.ic_gauge, GREEN, 40f))
        }
    }

    // ---------------------------------------------------------------- splash & Waze frame

    private fun darkGlow(): GradientDrawable = GradientDrawable().apply {
        gradientType = GradientDrawable.RADIAL_GRADIENT
        colors = intArrayOf(0xFF1A2230.toInt(), 0xFF0B0D10.toInt(), 0xFF050608.toInt())
        gradientRadius = 700f * scale
        setGradientCenter(0.5f, 0.45f)
    }

    private fun poweredBy(size: Float): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(text("Powered by ", size, 0xFF7D8794.toInt()).apply { letterSpacing = 0.07f })
        addView(text("getfmtech", size, 0xFFC9D1DA.toInt(), true).apply { letterSpacing = 0.07f })
    }

    private fun image(res: Int): ImageView = ImageView(this).apply {
        setImageResource(res)
        scaleType = ImageView.ScaleType.FIT_CENTER
        adjustViewBounds = true
    }

    /** Start-up screen: big M logo, BMW MOTORRAD, Powered by getfmtech. */
    private fun buildSplash(): View = FrameLayout(this).apply {
        background = darkGlow()
        isClickable = true
        setOnClickListener { hideSplash() }
        val col = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(image(R.drawable.logo_m), LinearLayout.LayoutParams(WRAP, px(170f)))
            addView(image(R.drawable.wordmark_bmw_motorrad),
                LinearLayout.LayoutParams(WRAP, px(44f)).apply { topMargin = px(30f) })
        }
        addView(col, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        addView(poweredBy(15f), FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { bottomMargin = px(34f) })
    }

    private fun hideSplash() {
        if (splashView.visibility != View.VISIBLE) return
        splashView.animate().alpha(0f).setDuration(400).withEndAction { splashView.visibility = View.GONE }.start()
    }

    /** Frame shown around Waze: BMW header, M stripes, plate number, Powered by getfmtech. */
    private fun buildFrame(): FrameLayout = FrameLayout(this).apply {
        background = darkGlow()
        visibility = View.GONE
        isClickable = true

        addView(StripesView(this@MainActivity, px(5f).toFloat()),
            FrameLayout.LayoutParams(px(256f), px(42f), Gravity.BOTTOM or Gravity.START).apply { leftMargin = px(12f) })
        frameNetChip = chip(R.drawable.ic_wifi, "Internet")
        frameBtChip = chip(R.drawable.ic_bt, "Bluetooth")
        frameGpsChip = chip(R.drawable.ic_pin, "GPS")
        val buttons = statusButtons(listOf(frameNetChip, frameBtChip, frameGpsChip), inFrame = true)
        addView(FrameLayout(this@MainActivity).apply {
            addView(buttons, FrameLayout.LayoutParams(WRAP, px(34f), Gravity.CENTER_VERTICAL))
        }, FrameLayout.LayoutParams(WRAP, px(62f), Gravity.TOP or Gravity.END).apply { rightMargin = px(16f) })

        val header = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(image(R.drawable.logo_bmw), lp(px(42f), px(42f)))
            addView(text("BMW MOTORRAD", 24f, TEXT, true).apply { letterSpacing = 0.06f; typeface = fontHeavy },
                lp(WRAP, WRAP).apply { leftMargin = px(16f) })
            addView(View(this@MainActivity).apply { setBackgroundColor(0xFF2E3642.toInt()) },
                lp(px(2f), px(30f)).apply { leftMargin = px(16f) })
            addView(image(R.drawable.logo_m), lp(WRAP, px(30f)).apply { leftMargin = px(16f) })
            isClickable = true
            setOnClickListener { exitFrame() }
        }
        addView(header, FrameLayout.LayoutParams(WRAP, px(62f), Gravity.TOP or Gravity.START).apply { leftMargin = px(26f) })

        frameInner = FrameLayout(this@MainActivity).apply {
            background = rounded(CARD, 20f, BMW_BLUE, 2f)
            addView(text("Starting Waze...", 18f, MUTED), FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER))
        }
        addView(frameInner, FrameLayout.LayoutParams(MATCH, MATCH).apply {
            leftMargin = px(16f); topMargin = px(62f); rightMargin = px(16f); bottomMargin = px(42f)
        })

        addView(poweredBy(15.7f), FrameLayout.LayoutParams(MATCH, WRAP, Gravity.BOTTOM).apply { bottomMargin = px(11f) })

        val plate = text(PLATE, 16f, Color.WHITE, true).apply {
            letterSpacing = 0.15f
            gravity = Gravity.CENTER
            background = rounded(Color.BLACK, 5f, 0xFFC9D1DA.toInt(), 1.5f)
            setPadding(px(12f), 0, px(12f), 0)
        }
        addView(plate, FrameLayout.LayoutParams(WRAP, px(26f), Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = px(26f); bottomMargin = px(8f)
        })
    }

    /** Dashboard mode: Waze full screen with the BMW panel drawn on the right, like CarPlay. */
    private fun openDashboard(launchOverride: Intent? = null) {
        val launch = launchOverride ?: packageManager.getLaunchIntentForPackage(PKG_WAZE)
        if (launch == null) { openTile(Tile.WAZE); return }
        if (!DashboardOverlay.canShow(this)) {
            toast("Allow 'Display over other apps' for GS1300 Home, then double-tap Waze again")
            if (!safeStart(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))))
                safeStart(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
            return
        }
        dashboardOpenedAt = SystemClock.elapsedRealtime()
        safeStart(launch)
        handler.postDelayed({
            DashboardOverlay.show(this)
            if (!DashboardOverlay.isShowing) toast("Panel blocked: " + (DashboardOverlay.lastError ?: "unknown"))
        }, 400)
    }

    private fun openWazeFramed() {
        val launch = packageManager.getLaunchIntentForPackage(PKG_WAZE)
        if (launch == null) { openTile(Tile.WAZE); return }
        enterFrame(launch)
    }

    /** Shows the frame, then opens the app as a window that fits exactly inside it. */
    private fun enterFrame(launch: Intent) {
        if (!freeformOn()) {
            toast("Turn on 'Enable freeform windows' in Developer options to use the frame")
            safeStart(launch)
            return
        }
        framedIntent = launch
        frameOpenedAt = SystemClock.elapsedRealtime()
        frameView.visibility = View.VISIBLE
        frameInner.post {
            val loc = IntArray(2)
            frameInner.getLocationOnScreen(loc)
            val r = Rect(loc[0], loc[1], loc[0] + frameInner.width, loc[1] + frameInner.height)
            if (!launchInRect(Intent(launch), r)) {
                frameView.visibility = View.GONE
                safeStart(launch)
            }
        }
    }

    /** Leaves the frame and shows the home screen again (the framed app is closed or minimised). */
    private fun exitFrame() {
        android.util.Log.i("GS1300Box", "exitFrame")
        frameView.visibility = View.GONE
        framedIntent = null
    }

    // ---------------------------------------------------------------- actions

    private fun loadOrder() {
        val saved = prefs.getString("order", null) ?: return
        val parsed = saved.split(",").mapNotNull { n -> Tile.values().firstOrNull { it.name == n } }
        if (parsed.size == 4 && parsed.toSet().size == 4) {
            order.clear(); order.addAll(parsed)
        }
    }

    private fun makeBig(t: Tile) {
        val i = order.indexOf(t)
        if (i <= 0) return
        val old = order[0]
        order[0] = t
        order[i] = old
        prefs.edit().putString("order", order.joinToString(",") { it.name }).apply()
        renderTiles()
    }

    private fun openTile(t: Tile) {
        when (t) {
            Tile.WAZE -> {
                val launch = packageManager.getLaunchIntentForPackage(PKG_WAZE)
                if (launch != null) safeStart(launch)
                else launchOrInstall(PKG_WAZE, "market://details?id=$PKG_WAZE",
                    "https://play.google.com/store/apps/details?id=$PKG_WAZE")
            }
            Tile.YOUTUBE -> {
                val launch = packageManager.getLaunchIntentForPackage(PKG_NEWPIPE)
                if (launch != null) safeStart(launch)
                else installLatestRelease(NEWPIPE_REPO, "YouTube player (NewPipe)")
            }
            Tile.CARDO -> safeStart(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            Tile.SPEEDO -> Unit
        }
    }

    private fun launchOrInstall(pkg: String, installUri: String, fallbackUri: String) {
        val launch = packageManager.getLaunchIntentForPackage(pkg)
        if (launch != null) {
            safeStart(launch)
            return
        }
        if (!safeStart(Intent(Intent.ACTION_VIEW, Uri.parse(installUri)))) {
            safeStart(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUri)))
        }
    }

    // ---------------------------------------------------------------- install & update

    private fun toast(msg: String) = runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }

    private fun fetchText(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.connectTimeout = 15000
        c.readTimeout = 15000
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    /** Latest release of a GitHub repo: (version number from tag or 0, first .apk url or null). */
    private fun latestRelease(repo: String): Pair<Int, String?> {
        val obj = JSONObject(fetchText("https://api.github.com/repos/$repo/releases/latest"))
        val tag = obj.optString("tag_name")
        val n = tag.removePrefix("build-").toIntOrNull() ?: 0
        val assets = obj.optJSONArray("assets")
        var apk: String? = null
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) { apk = a.optString("browser_download_url"); break }
            }
        }
        return n to apk
    }

    private fun canInstall(): Boolean {
        if (packageManager.canRequestPackageInstalls()) return true
        toast("Allow GS1300 Home to install apps, then tap again")
        safeStart(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        return false
    }

    private fun checkForUpdate() {
        if (!canInstall()) return
        toast("Checking for update...")
        thread {
            try {
                @Suppress("DEPRECATION")
                val current = packageManager.getPackageInfo(packageName, 0).versionCode
                val (latest, url) = latestRelease(MY_REPO)
                if (url == null || latest <= current) toast("Already up to date (build-$current)")
                else { toast("Downloading build-$latest..."); installApk(url) }
            } catch (e: Exception) {
                toast("Update check failed: ${e.message}")
            }
        }
    }

    /** If an in-app install fails, open this page in the browser instead. */
    private var installFallbackUrl: String? = null

    private fun openFallback() {
        val url = installFallbackUrl ?: return
        installFallbackUrl = null
        runOnUiThread {
            toast("Opening the download page in the browser")
            safeStart(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    private fun installLatestRelease(repo: String, label: String) {
        installFallbackUrl = "https://github.com/$repo/releases/latest"
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Allow GS1300 Home to install apps, then tap again")
            if (!safeStart(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))))
                openFallback()
            return
        }
        toast("Downloading $label...")
        thread {
            try {
                val (_, url) = latestRelease(repo)
                if (url == null) openFallback() else installApk(url)
            } catch (e: Exception) {
                toast("Download failed: ${e.message}")
                openFallback()
            }
        }
    }

    /** Downloads an APK and hands it to Android's installer (runs on a background thread). */
    private fun installApk(url: String) {
        try {
            val installer = packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                val c = URL(url).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = true
                c.connectTimeout = 20000
                c.readTimeout = 60000
                c.inputStream.use { input ->
                    session.openWrite("app.apk", 0, -1).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val done = Intent(this, MainActivity::class.java).setAction(ACTION_INSTALL_DONE)
                val pending = PendingIntent.getActivity(this, id, done,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pending.intentSender)
            }
            toast("Installing...")
        } catch (e: Exception) {
            toast("Install failed: ${e.message}")
            openFallback()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleBoxTest(intent)
        if (intent.action != ACTION_INSTALL_DONE) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33)
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (confirm != null) safeStart(confirm)
            }
            PackageInstaller.STATUS_SUCCESS -> { toast("Installed"); installFallbackUrl = null; renderTiles() }
            else -> {
                toast("Install stopped: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""))
                openFallback()
            }
        }
    }

    /** Freeform windows switched on in Developer options? */
    private fun freeformOn(): Boolean {
        val feature = packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT)
        val setting = try {
            Settings.Global.getInt(contentResolver, "enable_freeform_support", 0) == 1
        } catch (_: Exception) { false }
        return feature || setting
    }

    /** Opens Waze inside the big box (like a CarPlay dashboard) when Waze is the big tile. */
    private fun startInBox(i: Intent) {
        if (order[0] == Tile.WAZE && launchInBox(i)) return
        safeStart(i)
    }

    /** Launches an app as a freeform window sized exactly to the big box. */
    private fun launchInBox(i: Intent): Boolean {
        val box = bigTileView ?: return false
        if (!freeformOn()) return false
        val loc = IntArray(2)
        box.getLocationOnScreen(loc)
        return launchInRect(i, Rect(loc[0], loc[1], loc[0] + box.width, loc[1] + box.height))
    }

    private fun launchInRect(i: Intent, r: Rect): Boolean {
        return try {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
            val opts = ActivityOptions.makeBasic().setLaunchBounds(r)
            try { // ask for a freeform window (hidden API, best effort)
                ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                    .invoke(opts, 5)
                android.util.Log.i("GS1300Box", "freeform mode requested, bounds=$r")
            } catch (t: Throwable) {
                android.util.Log.w("GS1300Box", "freeform request blocked: $t")
            }
            startActivity(i, opts.toBundle())
            true
        } catch (_: Exception) {
            false
        }
    }

    /** Test hook used by the emulator test: opens a given app in the big box. */
    private fun handleBoxTest(intent: Intent?) {
        intent?.getStringExtra("dash_test_pkg")?.let { pkg ->
            intent.removeExtra("dash_test_pkg")
            handler.postDelayed({
                splashView.visibility = View.GONE
                packageManager.getLaunchIntentForPackage(pkg)?.let { openDashboard(it) }
                if (intent.getBooleanExtra("dash_toggle_test", false)) {
                    handler.postDelayed({ DashboardOverlay.toggleMode() }, 8000)   // -> full mode
                    handler.postDelayed({ DashboardOverlay.toggleMode() }, 16000)  // -> back to small
                }
            }, 3000)
        }
        intent?.getStringExtra("frame_test_pkg")?.let { pkg ->
            intent.removeExtra("frame_test_pkg")
            handler.postDelayed({
                splashView.visibility = View.GONE
                packageManager.getLaunchIntentForPackage(pkg)?.let { enterFrame(it) }
            }, 3000)
        }
        val pkg = intent?.getStringExtra("box_test_pkg") ?: return
        intent.removeExtra("box_test_pkg")
        handler.postDelayed({
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch == null) toast("Test app not found") else if (!launchInBox(launch)) toast("Freeform not available")
        }, 2000)
    }

    private fun safeStart(i: Intent): Boolean = try {
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(i)
        true
    } catch (_: Exception) {
        false
    }

    private fun navigateTo(dest: String) {
        val q = Uri.encode(dest)
        val nav = Intent(Intent.ACTION_VIEW, Uri.parse("waze://?q=$q&navigate=yes"))
        if (nav.resolveActivity(packageManager) != null) { startInBox(nav); return }
        if (!safeStart(nav)) {
            safeStart(Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?q=$q&navigate=yes")))
        }
    }

    private fun askDestination(key: String, label: String) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            setText(prefs.getString(key, "") ?: "")
            hint = "Address or place name"
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Set $label")
            .setView(input)
            .setPositiveButton("Save & go") { _, _ ->
                val v = input.text.toString().trim()
                if (v.isNotEmpty()) {
                    prefs.edit().putString(key, v).apply()
                    navigateTo(v)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------------------------------------------------------------- status

    private fun refreshStatus() {
        if (!::clockView.isInitialized) return
        clockView.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

        // Internet
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = try { cm.getNetworkCapabilities(cm.activeNetwork) } catch (_: Exception) { null }
        val online = caps != null &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (::frameNetChip.isInitialized) setChip(frameNetChip, if (online) "Internet" else "No internet", if (online) GREEN else RED)
        setChip(netChip, if (online) "Internet" else "No internet", if (online) GREEN else RED)

        // Bluetooth
        val adapter = btAdapter()
        val btOn = try { adapter?.isEnabled == true } catch (_: Exception) { false }
        if (::frameBtChip.isInitialized) setChip(frameBtChip, if (btOn) "Bluetooth" else "Bluetooth off", if (btOn) GREEN else RED)
        setChip(btChip, if (btOn) "Bluetooth" else "Bluetooth off", if (btOn) GREEN else RED)

        // GPS
        val fresh = lastFixAt > 0 && SystemClock.elapsedRealtime() - lastFixAt < 5000
        if (::frameGpsChip.isInitialized) setChip(frameGpsChip, if (fresh) "GPS" else "GPS: searching", if (fresh) GREEN else AMBER)
        setChip(gpsChip, if (fresh) "GPS" else "GPS: searching", if (fresh) GREEN else AMBER)
        if (!fresh) currentKmh = 0

        // Speed
        val speedText = if (fresh) currentKmh.toString() else "--"
        speedViews.forEach { it.text = speedText }
        val top = topSpeedToday()
        topSpeedViews.forEach { it.text = "Top speed today: $top km/h" }

        // Cardo
        val dev = connectedHeadset()
        val (label, color) = when {
            !btOn -> "Bluetooth is off" to RED
            dev != null -> "Connected: $dev" to GREEN
            else -> "Not connected: tap to pair" to AMBER
        }
        cardoViews.forEach { it.text = label; it.setTextColor(color) }
    }

    private fun setChip(c: Chip, label: String, color: Int) {
        c.label.text = label
        c.icon.imageTintList = ColorStateList.valueOf(color)
    }

    private fun todayKey() = "top_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())

    private fun topSpeedToday(): Int = prefs.getInt(todayKey(), 0)

    // ---------------------------------------------------------------- location

    private fun hasPerm(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun askPermissions() {
        val want = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) want.add(Manifest.permission.BLUETOOTH_CONNECT)
        val missing = want.filter { !hasPerm(it) }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), REQ_PERMS)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            startLocation()
            setupBluetoothProfiles()
            refreshStatus()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocation() {
        if (locationOn || !hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, this, Looper.getMainLooper())
            locationOn = true
        } catch (_: Exception) {
        }
    }

    private fun stopLocation() {
        if (!locationOn) return
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try { lm.removeUpdates(this) } catch (_: Exception) {}
        locationOn = false
    }

    override fun onLocationChanged(location: Location) {
        lastFixAt = SystemClock.elapsedRealtime()
        currentKmh = if (location.hasSpeed()) (location.speed * 3.6f).roundToInt() else 0
        if (currentKmh < 2) currentKmh = 0 // ignore GPS jitter when parked
        if (currentKmh > topSpeedToday()) prefs.edit().putInt(todayKey(), currentKmh).apply()
        val s = currentKmh.toString()
        speedViews.forEach { it.text = s }
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    // ---------------------------------------------------------------- bluetooth

    private fun btAdapter(): BluetoothAdapter? =
        (getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun setupBluetoothProfiles() {
        if (Build.VERSION.SDK_INT >= 31 && !hasPerm(Manifest.permission.BLUETOOTH_CONNECT)) return
        val adapter = btAdapter() ?: return
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile == BluetoothProfile.A2DP) a2dp = proxy
                if (profile == BluetoothProfile.HEADSET) headset = proxy
                refreshStatus()
            }
            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.A2DP) a2dp = null
                if (profile == BluetoothProfile.HEADSET) headset = null
            }
        }
        try {
            if (a2dp == null) adapter.getProfileProxy(this, listener, BluetoothProfile.A2DP)
            if (headset == null) adapter.getProfileProxy(this, listener, BluetoothProfile.HEADSET)
        } catch (_: Exception) {
        }
    }

    /** Name of the connected Bluetooth headset (Cardo first), or null. */
    @SuppressLint("MissingPermission")
    private fun connectedHeadset(): String? {
        if (Build.VERSION.SDK_INT >= 31 && !hasPerm(Manifest.permission.BLUETOOTH_CONNECT)) return null
        val devices = mutableListOf<BluetoothDevice>()
        try {
            a2dp?.connectedDevices?.let { devices.addAll(it) }
            headset?.connectedDevices?.let { devices.addAll(it) }
        } catch (_: Exception) {
            return null
        }
        if (devices.isEmpty()) return null
        val names = devices.map { d -> (try { d.name } catch (_: Exception) { null }) ?: "Headset" }
        val keys = listOf("cardo", "packtalk", "freecom", "spirit")
        return names.firstOrNull { n -> keys.any { n.lowercase(Locale.US).contains(it) } } ?: names.first()
    }

    // ---------------------------------------------------------------- system bars

    private fun hideStatusBar() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                // Hide status bar AND the side navigation bar on our home screen.
                // A swipe from the edge brings them back for a moment.
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        }
    }
}
