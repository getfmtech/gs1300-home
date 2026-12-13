package com.zamazmi.gs1300home

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Remote Helper: lets Claude look at and operate this screen while the bike is stopped.
 * The screen polls a private Cloudflare Worker with its own secret code (made on this screen,
 * never stored in the app or on GitHub). Commands are refused while moving faster than 5 km/h.
 */
class RemoteHelperService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var running = false

    override fun onServiceConnected() {
        instance = this
        running = true
        thread(name = "gs1300-remote") { pollLoop() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        running = false
        instance = null
        super.onDestroy()
    }

    // ------------------------------------------------------------ polling

    private fun pollLoop() {
        val key = secret(this)
        while (running) {
            try {
                val cmds = JSONArray(http("GET", "$BASE/poll?k=$key", null, null).toString(Charsets.UTF_8))
                for (i in 0 until cmds.length()) handle(key, cmds.getJSONObject(i))
            } catch (_: Exception) {
            }
            SystemClock.sleep(2000)
        }
    }

    private fun http(method: String, url: String, body: ByteArray?, type: String?): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 10000
        c.readTimeout = 15000
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", type ?: "text/plain")
            c.outputStream.use { it.write(body) }
        }
        return c.inputStream.use { it.readBytes() }
    }

    private fun reply(key: String, id: String, body: ByteArray, type: String) {
        try { http("POST", "$BASE/result?k=$key&id=$id", body, type) } catch (_: Exception) {}
    }

    private fun replyText(key: String, id: String, s: String) = reply(key, id, s.toByteArray(), "text/plain")

    // ------------------------------------------------------------ commands

    @SuppressLint("MissingPermission")
    private fun movingKmh(): Int {
        return try {
            val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
            val loc = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: return 0
            val ageMs = (System.currentTimeMillis() - loc.time)
            if (ageMs > 15000 || !loc.hasSpeed()) 0 else (loc.speed * 3.6f).toInt()
        } catch (_: Exception) { 0 }
    }

    private fun handle(key: String, c: JSONObject) {
        val id = c.optString("id", "x")
        val t = c.optString("t")
        if (t != "shot" && t != "dump" && movingKmh() > 5) {
            replyText(key, id, "blocked: bike is moving"); return
        }
        notifyUser(t)
        when (t) {
            "shot" -> screenshot(key, id, c.optInt("q", 60), c.optDouble("s", 0.75))
            "dump" -> replyText(key, id, dumpScreen())
            "tap" -> replyText(key, id, gesture(c.getInt("x").toFloat(), c.getInt("y").toFloat(), c.getInt("x").toFloat(), c.getInt("y").toFloat(), 60))
            "long" -> replyText(key, id, gesture(c.getInt("x").toFloat(), c.getInt("y").toFloat(), c.getInt("x").toFloat(), c.getInt("y").toFloat(), 800))
            "swipe" -> replyText(key, id, gesture(c.getInt("x1").toFloat(), c.getInt("y1").toFloat(),
                c.getInt("x2").toFloat(), c.getInt("y2").toFloat(), c.optInt("ms", 300).toLong()))
            "back" -> replyText(key, id, global(GLOBAL_ACTION_BACK))
            "home" -> replyText(key, id, global(GLOBAL_ACTION_HOME))
            "recents" -> replyText(key, id, global(GLOBAL_ACTION_RECENTS))
            "text" -> replyText(key, id, typeText(c.optString("s")))
            "open" -> replyText(key, id, openApp(c.optString("pkg")))
            "ping" -> replyText(key, id, "pong build ${BuildInfo.version(this)} speed ${movingKmh()}")
            else -> replyText(key, id, "unknown command $t")
        }
    }

    private fun notifyUser(t: String) {
        if (t == "ping") return
        main.post { Toast.makeText(this, "Claude remote: $t", Toast.LENGTH_SHORT).show() }
    }

    private fun global(action: Int): String {
        val l = CountDownLatch(1); var ok = false
        main.post { ok = performGlobalAction(action); l.countDown() }
        l.await(3, TimeUnit.SECONDS)
        return if (ok) "ok" else "failed"
    }

    private fun gesture(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): String {
        val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build()
        val l = CountDownLatch(1); var result = "failed"
        main.post {
            val sent = dispatchGesture(g, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { result = "ok"; l.countDown() }
                override fun onCancelled(d: GestureDescription?) { result = "cancelled"; l.countDown() }
            }, null)
            if (!sent) l.countDown()
        }
        l.await(ms + 3000, TimeUnit.MILLISECONDS)
        return result
    }

    private fun screenshot(key: String, id: String, quality: Int, scale: Double) {
        if (android.os.Build.VERSION.SDK_INT < 30) { replyText(key, id, "screenshot needs Android 11+"); return }
        val l = CountDownLatch(1)
        var jpg: ByteArray? = null
        var err = "timeout"
        main.post {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    thread {
                        try {
                            val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                            val bmp = hw!!.copy(Bitmap.Config.ARGB_8888, false)
                            r.hardwareBuffer.close()
                            val w = (bmp.width * scale).toInt(); val h = (bmp.height * scale).toInt()
                            val small = Bitmap.createScaledBitmap(bmp, w, h, true)
                            val out = ByteArrayOutputStream()
                            small.compress(Bitmap.CompressFormat.JPEG, quality, out)
                            jpg = out.toByteArray()
                        } catch (e: Exception) { err = e.toString() }
                        l.countDown()
                    }
                }
                override fun onFailure(code: Int) { err = "screenshot failed $code"; l.countDown() }
            })
        }
        l.await(10, TimeUnit.SECONDS)
        val bytes = jpg
        if (bytes != null) reply(key, id, bytes, "image/jpeg") else replyText(key, id, err)
    }

    private fun dumpScreen(): String {
        val sb = StringBuilder()
        val l = CountDownLatch(1)
        main.post {
            try {
                val root = rootInActiveWindow
                sb.append("package: ").append(root?.packageName).append('\n')
                if (root != null) walk(root, sb, 0)
            } catch (e: Exception) { sb.append(e.toString()) }
            l.countDown()
        }
        l.await(5, TimeUnit.SECONDS)
        return sb.toString().take(60000)
    }

    private fun walk(n: AccessibilityNodeInfo, sb: StringBuilder, depth: Int) {
        if (depth > 40) return
        val text = n.text?.toString() ?: ""
        val desc = n.contentDescription?.toString() ?: ""
        if (text.isNotBlank() || desc.isNotBlank() || n.isClickable) {
            val r = Rect(); n.getBoundsInScreen(r)
            sb.append("  ".repeat(depth.coerceAtMost(8)))
            if (text.isNotBlank()) sb.append('"').append(text.take(80)).append("\" ")
            if (desc.isNotBlank()) sb.append("[").append(desc.take(60)).append("] ")
            if (n.isClickable) sb.append("(click) ")
            if (n.isEditable) sb.append("(edit) ")
            sb.append("@").append(r.centerX()).append(',').append(r.centerY()).append('\n')
        }
        for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, sb, depth + 1) }
    }

    private fun typeText(s: String): String {
        val l = CountDownLatch(1); var res = "no text field focused"
        main.post {
            val f = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (f != null) {
                val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s) }
                res = if (f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) "ok" else "failed"
            }
            l.countDown()
        }
        l.await(3, TimeUnit.SECONDS)
        return res
    }

    private fun openApp(pkg: String): String {
        val i = packageManager.getLaunchIntentForPackage(pkg) ?: return "not installed"
        return try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "ok" } catch (e: Exception) { e.toString() }
    }

    companion object {
        const val BASE = "https://gs1300-remote.getfmtech.workers.dev"
        @Volatile var instance: RemoteHelperService? = null

        /** This screen's private code, created once on the screen itself. */
        fun secret(ctx: Context): String {
            val p = ctx.getSharedPreferences("gs1300", Context.MODE_PRIVATE)
            p.getString("remote_key", null)?.let { return it }
            val chars = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
            val r = SecureRandom()
            val k = (1..28).map { chars[r.nextInt(chars.length)] }.joinToString("")
            p.edit().putString("remote_key", k).apply()
            return k
        }
    }
}

object BuildInfo {
    @Suppress("DEPRECATION")
    fun version(ctx: Context): Int = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionCode } catch (_: Exception) { 0 }
}
