package com.zamazmi.gs1300home

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * "Dashboard mode": Waze runs full screen and this BMW panel is drawn on the right side,
 * on top of it, like a CarPlay dashboard. Needs "Display over other apps".
 */
object DashboardOverlay {
    private const val BG = 0xFF0B0D10.toInt()
    private const val CARD = 0xFF12161C.toInt()
    private const val BMW_BLUE = 0xFF1C69D4.toInt()
    private const val PILL = 0xFF1B2129.toInt()
    private const val PILL_LINE = 0xFF2A323D.toInt()
    private const val TEXT = 0xFFF3F5F7.toInt()
    private const val MUTED = 0xFF9AA4B2.toInt()
    private const val GREEN = 0xFF3DD68C.toInt()
    private const val AMBER = 0xFFF5A524.toInt()
    private const val RED = 0xFFE5484D.toInt()

    private var root: View? = null
    private var topStrip: View? = null
    private var bottomStrip: View? = null
    /** false = small (Waze left + BMW panel right), true = full (Waze full + thin frame) */
    private var fullMode = false
    private var wm: WindowManager? = null
    private var scale = 1f
    private lateinit var app: Context
    private lateinit var fontRegular: Typeface
    private lateinit var fontBold: Typeface
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var clock: TextView
    private lateinit var speed: TextView
    private lateinit var topView: TextView
    private lateinit var cardoSub: TextView
    private lateinit var netIcon: ImageView
    private lateinit var btIcon: ImageView
    private lateinit var gpsIcon: ImageView
    private var lastFixAt = 0L
    private var kmh = 0
    private var lm: LocationManager? = null

    val isShowing get() = root != null || topStrip != null
    var lastError: String? = null

    private val gps = LocationListener { loc ->
        lastFixAt = SystemClock.elapsedRealtime()
        kmh = if (loc.hasSpeed()) (loc.speed * 3.6f).roundToInt().let { if (it < 2) 0 else it } else 0
        val p = app.getSharedPreferences("gs1300", Context.MODE_PRIVATE)
        val key = "top_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        if (kmh > p.getInt(key, 0)) p.edit().putInt(key, kmh).apply()
        refresh()
    }

    private val ticker = object : Runnable {
        override fun run() { refresh(); handler.postDelayed(this, 1000) }
    }

    fun canShow(ctx: Context) = Settings.canDrawOverlays(ctx)

    @SuppressLint("MissingPermission")
    fun show(ctx: Context) {
        if (isShowing) return
        if (!canShow(ctx)) { lastError = "'Display over other apps' is off"; return }
        app = ctx.applicationContext
        wm = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val (sw, sh) = if (Build.VERSION.SDK_INT >= 30) {
            val b = wm!!.currentWindowMetrics.bounds; b.width() to b.height()
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") wm!!.defaultDisplay.getRealMetrics(dm); dm.widthPixels to dm.heightPixels
        }
        scale = min(sw / 1024f, sh / 600f).coerceIn(0.5f, 3f)
        fontRegular = try { app.resources.getFont(R.font.inter_regular) } catch (_: Exception) { Typeface.DEFAULT }
        fontBold = try { app.resources.getFont(R.font.inter_bold) } catch (_: Exception) { Typeface.DEFAULT_BOLD }

        if (!attachWindows()) return
        lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try { lm?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, gps, Looper.getMainLooper()) } catch (_: Exception) {}
        handler.post(ticker)
    }

    fun hide() {
        if (!isShowing) return
        detachWindows()
        handler.removeCallbacks(ticker)
        try { lm?.removeUpdates(gps) } catch (_: Exception) {}
    }

    private fun overlayParams(w: Int, h: Int, gravity: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.OPAQUE
    ).apply { this.gravity = gravity }

    private fun attachWindows(): Boolean = try {
        if (fullMode) {
            val t = withDoubleTap(buildTopStrip()); val b = withDoubleTap(buildBottomStrip())
            wm!!.addView(t, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, px(40f), Gravity.TOP or Gravity.START))
            wm!!.addView(b, overlayParams(WindowManager.LayoutParams.MATCH_PARENT, px(30f), Gravity.BOTTOM or Gravity.START))
            topStrip = t; bottomStrip = b
        } else {
            val v = withDoubleTap(buildPanel())
            wm!!.addView(v, overlayParams(px(356f), WindowManager.LayoutParams.MATCH_PARENT, Gravity.TOP or Gravity.END))
            root = v
        }
        refresh()
        true
    } catch (e: Exception) {
        lastError = e.javaClass.simpleName + ": " + (e.message ?: "")
        detachWindows(); false
    }

    private fun detachWindows() {
        for (v in listOf(root, topStrip, bottomStrip)) if (v != null) try { wm?.removeView(v) } catch (_: Exception) {}
        root = null; topStrip = null; bottomStrip = null
    }

    /** Double-tap anywhere on the panel / frame switches between small and full mode. */
    fun toggleMode() {
        detachWindows()
        fullMode = !fullMode
        attachWindows()
    }

    private fun withDoubleTap(content: View): View {
        val detector = GestureDetector(app, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean { handler.post { toggleMode() }; return true }
        })
        return object : FrameLayout(app) {
            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean { detector.onTouchEvent(ev); return false }
            override fun onTouchEvent(ev: MotionEvent): Boolean { detector.onTouchEvent(ev); return true }
        }.apply { addView(content, FrameLayout.LayoutParams(MATCH, MATCH)) }
    }

    // ------------------------------------------------------------ views

    private fun px(v: Float) = (v * scale).roundToInt()

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(app).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
        setTextColor(color)
        typeface = if (bold) fontBold else fontRegular
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun rounded(color: Int, radius: Float, stroke: Int? = null, w: Float = 2f) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius * scale
        if (stroke != null) setStroke(max(1, px(w)), stroke)
    }

    private fun icon(res: Int, tint: Int, size: Float) = ImageView(app).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(tint)
        layoutParams = LinearLayout.LayoutParams(px(size), px(size))
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    private const val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private const val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    private fun card(): LinearLayout = LinearLayout(app).apply {
        background = rounded(CARD, 18f, BMW_BLUE, 2f)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(16f), 0, px(16f), 0)
    }

    private fun iconBox(res: Int, bg: Int, fg: Int) = LinearLayout(app).apply {
        background = rounded(bg, 14f); gravity = Gravity.CENTER
        addView(icon(res, fg, 28f))
    }

    private fun goHome(openDrawer: Boolean = false) {
        hide()
        val i = Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        if (openDrawer) i.putExtra("open_drawer", true)
        try { app.startActivity(i) } catch (_: Exception) {}
    }

    private fun open(action: String) {
        try { app.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    private fun mediaKey(code: Int) {
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun buildPanel(): View {
        val col = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(px(14f), px(12f), px(14f), px(10f))
        }

        // Header: tap to go back to the home screen
        val header = LinearLayout(app).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(app).apply {
                setImageResource(R.drawable.logo_m); adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, lp(WRAP, px(24f)))
            addView(text("BMW Motorrad", 17f, TEXT, true), lp(WRAP, WRAP).apply { leftMargin = px(10f) })
            addView(View(app), lp(0, 1, 1f))
            clock = text("", 17f, MUTED)
            addView(clock)
        }
        col.addView(header, lp(MATCH, px(30f)))

        val stripe = LinearLayout(app)
        for (c in intArrayOf(0xFF81C4FF.toInt(), 0xFF16588E.toInt(), 0xFFE7222E.toInt()))
            stripe.addView(View(app).apply { setBackgroundColor(c) }, lp(0, MATCH, 1f))
        col.addView(stripe, lp(MATCH, px(5f)).apply { topMargin = px(10f) })

        // Speed
        val sp = card()
        speed = text("0", 64f, TEXT, true)
        topView = text("", 12f, MUTED)
        val words = LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(app).apply {
                gravity = Gravity.BOTTOM
                addView(speed)
                addView(text("km/h", 16f, MUTED), lp(WRAP, WRAP).apply { leftMargin = px(6f); bottomMargin = px(8f) })
            })
            addView(topView, lp(WRAP, WRAP).apply { topMargin = px(2f) })
        }
        sp.addView(words, lp(0, WRAP, 1f))
        sp.addView(icon(R.drawable.ic_gauge, GREEN, 34f))
        col.addView(sp, lp(MATCH, 0, 1.2f).apply { topMargin = px(10f) })

        // Cardo
        val cardo = card()
        cardo.addView(iconBox(R.drawable.ic_headset, AMBER, BG), lp(px(48f), px(48f)))
        cardoSub = text("", 13f, MUTED)
        cardo.addView(LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            addView(text("Cardo", 20f, TEXT, true))
            addView(cardoSub, lp(WRAP, WRAP).apply { topMargin = px(3f) })
        }, lp(0, WRAP, 1f).apply { leftMargin = px(12f) })
        cardo.setOnClickListener { open(Settings.ACTION_BLUETOOTH_SETTINGS) }
        col.addView(cardo, lp(MATCH, 0, 1f).apply { topMargin = px(10f) })

        // YouTube with player buttons (works with any media app playing)
        val yt = card()
        yt.addView(iconBox(R.drawable.ic_play, RED, Color.WHITE), lp(px(48f), px(48f)))
        val ctl = LinearLayout(app)
        for ((res, code, bg) in listOf(
            Triple(R.drawable.ic_prev, KeyEvent.KEYCODE_MEDIA_PREVIOUS, PILL),
            Triple(R.drawable.ic_pause, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, RED),
            Triple(R.drawable.ic_next, KeyEvent.KEYCODE_MEDIA_NEXT, PILL))) {
            ctl.addView(LinearLayout(app).apply {
                background = rounded(bg, 8f); gravity = Gravity.CENTER
                addView(icon(res, Color.WHITE, 16f))
                setOnClickListener { mediaKey(code) }
            }, lp(px(40f), px(30f)).apply { rightMargin = px(6f) })
        }
        yt.addView(LinearLayout(app).apply {
            orientation = LinearLayout.VERTICAL
            addView(text("YouTube", 20f, TEXT, true))
            addView(ctl, lp(WRAP, WRAP).apply { topMargin = px(8f) })
        }, lp(0, WRAP, 1f).apply { leftMargin = px(12f) })
        yt.setOnClickListener {
            val launch = app.packageManager.getLaunchIntentForPackage("org.schabi.newpipe")
            if (launch != null) {
                hide()
                try { app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            } else goHome()
        }
        col.addView(yt, lp(MATCH, 0, 1.2f).apply { topMargin = px(10f) })

        // Status + buttons row
        col.addView(buttonsRow(18f, 6f), lp(MATCH, px(34f)).apply { topMargin = px(10f) })

        // Powered by + plate
        col.addView(footer(), lp(MATCH, WRAP).apply { topMargin = px(10f) })
        return col
    }

    private fun buttonsRow(iconSize: Float, gap: Float, fixedWidth: Float = 0f): LinearLayout {
        val row = LinearLayout(app).apply { gravity = Gravity.CENTER_VERTICAL }
        netIcon = icon(R.drawable.ic_wifi, MUTED, iconSize)
        btIcon = icon(R.drawable.ic_bt, MUTED, iconSize)
        gpsIcon = icon(R.drawable.ic_pin, MUTED, iconSize)
        val items = listOf<Pair<ImageView, () -> Unit>>(
            netIcon to { open(Settings.ACTION_WIFI_SETTINGS) },
            btIcon to { open(Settings.ACTION_BLUETOOTH_SETTINGS) },
            gpsIcon to { open(Settings.ACTION_LOCATION_SOURCE_SETTINGS) },
            icon(R.drawable.ic_grid, TEXT, iconSize) to { goHome(openDrawer = true) },
            icon(R.drawable.ic_gear, TEXT, iconSize) to { open(Settings.ACTION_SETTINGS) })
        for ((i, pair) in items.withIndex()) {
            val b = LinearLayout(app).apply {
                background = rounded(PILL, 8f, PILL_LINE, 1f); gravity = Gravity.CENTER
                addView(pair.first)
                setOnClickListener { pair.second() }
            }
            val p = if (fixedWidth > 0) lp(px(fixedWidth), MATCH) else lp(0, MATCH, 1f)
            row.addView(b, p.apply { if (i > 0) leftMargin = px(gap) })
        }
        return row
    }

    private fun footer(): LinearLayout {
        val foot = LinearLayout(app).apply { gravity = Gravity.CENTER_VERTICAL }
        foot.addView(text("Powered by ", 12.5f, 0xFF7D8794.toInt()).apply { letterSpacing = 0.06f })
        foot.addView(text("getfmtech", 12.5f, 0xFFC9D1DA.toInt(), true).apply { letterSpacing = 0.06f })
        foot.addView(View(app), lp(0, 1, 1f))
        foot.addView(text(MainActivity.PLATE, 14f, Color.WHITE, true).apply {
            letterSpacing = 0.15f; gravity = Gravity.CENTER
            background = rounded(Color.BLACK, 5f, 0xFFC9D1DA.toInt(), 1.5f)
            setPadding(px(10f), 0, px(10f), 0)
        }, lp(WRAP, px(24f)))
        return foot
    }

    /** Full mode, top: BMW roundel, BMW MOTORRAD, M logo, 5 small buttons. */
    private fun buildTopStrip(): View = LinearLayout(app).apply {
        setBackgroundColor(BG)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(12f), px(4f), px(12f), px(4f))
        addView(ImageView(app).apply { setImageResource(R.drawable.logo_bmw) }, lp(px(28f), px(28f)))
        addView(text("BMW MOTORRAD", 17f, TEXT, true).apply { letterSpacing = 0.05f },
            lp(WRAP, WRAP).apply { leftMargin = px(10f) })
        addView(View(app).apply { setBackgroundColor(0xFF2E3642.toInt()) }, lp(px(1f), px(24f)).apply { leftMargin = px(12f) })
        addView(ImageView(app).apply {
            setImageResource(R.drawable.logo_m); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
        }, lp(WRAP, px(22f)).apply { leftMargin = px(12f) })
        addView(View(app), lp(0, 1, 1f))
        addView(buttonsRow(15f, 6f, fixedWidth = 40f), lp(WRAP, px(28f)))
    }

    /** Full mode, bottom: M stripes, Powered by getfmtech, plate. */
    private fun buildBottomStrip(): View = FrameLayout(app).apply {
        setBackgroundColor(BG)
        addView(StripesView(app, px(4f).toFloat()), FrameLayout.LayoutParams(px(150f), MATCH, Gravity.START).apply { leftMargin = px(6f) })
        addView(LinearLayout(app).apply {
            gravity = Gravity.CENTER
            addView(text("Powered by ", 13f, 0xFF7D8794.toInt()).apply { letterSpacing = 0.07f })
            addView(text("getfmtech", 13f, 0xFFC9D1DA.toInt(), true).apply { letterSpacing = 0.07f })
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(text(MainActivity.PLATE, 13f, Color.WHITE, true).apply {
            letterSpacing = 0.15f; gravity = Gravity.CENTER
            background = rounded(Color.BLACK, 5f, 0xFFC9D1DA.toInt(), 1.5f)
            setPadding(px(9f), 0, px(9f), 0)
        }, FrameLayout.LayoutParams(WRAP, px(22f), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = px(12f) })
    }

    // ------------------------------------------------------------ live values

    @SuppressLint("MissingPermission")
    private fun refresh() {
        if (!isShowing) return
        if (root != null) refreshPanel()
        refreshStatus()
    }

    private fun refreshPanel() {
        clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val fresh = lastFixAt > 0 && SystemClock.elapsedRealtime() - lastFixAt < 5000
        speed.text = if (fresh) kmh.toString() else "--"
        val p = app.getSharedPreferences("gs1300", Context.MODE_PRIVATE)
        val key = "top_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        topView.text = "Top speed today: ${p.getInt(key, 0)} km/h"
    }

    @SuppressLint("MissingPermission")
    private fun refreshStatus() {
        val fresh = lastFixAt > 0 && SystemClock.elapsedRealtime() - lastFixAt < 5000
        gpsIcon.imageTintList = ColorStateList.valueOf(if (fresh) GREEN else AMBER)

        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val online = caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        netIcon.imageTintList = ColorStateList.valueOf(if (online) GREEN else RED)

        val adapter: BluetoothAdapter? = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        val btOn = try { adapter?.isEnabled == true } catch (_: Exception) { false }
        btIcon.imageTintList = ColorStateList.valueOf(if (btOn) GREEN else RED)
        val connected = try {
            btOn && (adapter?.getProfileConnectionState(BluetoothProfile.A2DP) == BluetoothProfile.STATE_CONNECTED ||
                adapter?.getProfileConnectionState(BluetoothProfile.HEADSET) == BluetoothProfile.STATE_CONNECTED)
        } catch (_: Exception) { false }
        if (root == null) return
        cardoSub.text = when {
            !btOn -> "Bluetooth is off"
            connected -> "Connected"
            else -> "Not connected: tap to pair"
        }
        cardoSub.setTextColor(if (connected) GREEN else AMBER)
    }
}
