package com.weinproduction.isle

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : Activity() {
    private val port get() = Host.port

    private lateinit var web: WebView
    private lateinit var panel: LinearLayout
    private lateinit var status: TextView
    private lateinit var qrWifi: ImageView
    private lateinit var qrUrl: ImageView
    private lateinit var capWifi: TextView
    private lateinit var capUrl: TextView
    private lateinit var toggle: Button
    private lateinit var battery: Button
    private val main = Handler(Looper.getMainLooper())

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.parseColor("#0B5768")

        // the local server lives on in the background service
        Host.ensureServer(this)
        ChatService.start(this)
        Host.onUpdate = { main.post { refreshAddress() } }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 8)

        buildUi()
        web.loadUrl("http://127.0.0.1:$port/chat")
        refreshAddress()
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setOnClickListener { onClick() }
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0E6A7E"))
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(4))
        }
        bar.addView(TextView(this).apply {
            text = "אי הסוחרים · מארח · גרסה " + (try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" })
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        toggle = button("הסתר חיבור") { setPanel(panel.visibility != View.VISIBLE) }
        bar.addView(toggle)
        root.addView(bar)

        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(4), dp(14), dp(10))
        }
        status = TextView(this).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.15f)
        }
        panel.addView(status)

        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(button("צור רשת") { startHotspot() },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        btns.addView(button("רענן כתובת") { refreshAddress() },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(btns)
        battery = button("אפשר לצ'ט לרוץ ברקע בלי הגבלת סוללה") { askBattery() }
        panel.addView(battery)

        val qrs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        fun qrCol(): Triple<LinearLayout, ImageView, TextView> {
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(dp(6), dp(6), dp(6), 0) }
            val img = ImageView(this).apply { setBackgroundColor(Color.WHITE); setPadding(dp(4), dp(4), dp(4), dp(4)) }
            val cap = TextView(this).apply { setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); gravity = Gravity.CENTER }
            col.addView(img, LinearLayout.LayoutParams(dp(130), dp(130)))
            col.addView(cap)
            return Triple(col, img, cap)
        }
        val (c1, i1, t1) = qrCol(); val (c2, i2, t2) = qrCol()
        qrWifi = i1; capWifi = t1; qrUrl = i2; capUrl = t2
        qrs.addView(c1, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        qrs.addView(c2, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        panel.addView(qrs)
        root.addView(panel)

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            setBackgroundColor(Color.parseColor("#0E6A7E"))
        }
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun setPanel(show: Boolean) {
        panel.visibility = if (show) View.VISIBLE else View.GONE
        toggle.text = if (show) "הסתר חיבור" else "חיבור המכשיר השני"
    }

    // ---------- local-only hotspot ----------
    private fun neededPerms(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES, Manifest.permission.ACCESS_FINE_LOCATION)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun startHotspot() {
        if (Host.reservation != null) { refreshAddress(); return }
        val missing = neededPerms().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        // on Android 13+ only NEARBY_WIFI_DEVICES is required
        val blocking = if (Build.VERSION.SDK_INT >= 33) missing.filter { it == Manifest.permission.NEARBY_WIFI_DEVICES } else missing
        if (blocking.isNotEmpty()) { requestPermissions(missing.toTypedArray(), 7); return }
        ChatService.start(this)
        status.text = "יוצרים רשת…"
        try {
            Host.startHotspot(this)
        } catch (e: Exception) {
            status.text = "לא הצלחנו ליצור רשת (${e.javaClass.simpleName}). ודאו ש-Wi‑Fi ושירותי מיקום פועלים, או הפעילו נקודה חמה מההגדרות ולחצו \"רענן כתובת\"."
        }
    }

    private fun batteryFree(): Boolean = try {
        (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
    } catch (_: Exception) { true }

    @android.annotation.SuppressLint("BatteryLife")
    private fun askBattery() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7) {
            val needed = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
            if (checkSelfPermission(needed) == PackageManager.PERMISSION_GRANTED) startHotspot()
            else status.text = "בלי הרשאת \"מכשירים בקרבת מקום\" אי אפשר ליצור רשת. אפשר להפעיל נקודה חמה מההגדרות ולחצו \"רענן כתובת\"."
        }
    }

    // ---------- address + QR ----------
    private fun lanAddresses(): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        try {
            for (ni in (NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList())) {
                if (!ni.isUp || ni.isLoopback) continue
                for (a in ni.inetAddresses.toList()) {
                    if (a is Inet4Address && !a.isLoopbackAddress) out.add(ni.name to a.hostAddress!!)
                }
            }
        } catch (_: Exception) { }
        fun rank(n: String) = when {
            n.startsWith("swlan") || n.startsWith("ap") -> 0
            n.startsWith("wlan") -> 1
            n.startsWith("rmnet") || n.startsWith("ccmni") -> 9
            else -> 5
        }
        return out.sortedBy { rank(it.first) }
    }

    private fun refreshAddress() {
        if (!::status.isInitialized) return
        battery.visibility = if (batteryFree()) View.GONE else View.VISIBLE
        val ssid = Host.ssid; val pass = Host.pass
        if (Host.server == null) {
            status.text = "שרת המשחק לא הצליח לעלות. סגרו את האפליקציה ופתחו שוב."
            return
        }
        val addrs = lanAddresses().filter { !it.first.startsWith("rmnet") && !it.first.startsWith("ccmni") }
        val url = addrs.firstOrNull()?.let { "http://${it.second}:$port/chat" }
        val sb = StringBuilder()
        if (ssid != null) {
            sb.append("רשת: $ssid\nסיסמה: ${pass ?: "—"}\n")
            qrWifi.setImageBitmap(qr("WIFI:T:WPA;S:${qrEsc(ssid)};P:${qrEsc(pass ?: "")};;"))
            capWifi.text = "1. במצלמת האייפון: סריקה מחברת לרשת"
        } else {
            qrWifi.setImageDrawable(null)
            capWifi.text = "1. לחצו \"צור רשת\"\n(או הפעילו נקודה חמה)"
        }
        if (url != null) {
            sb.append("כתובת הצ'ט: $url")
            if (addrs.size > 1) sb.append("\n(כתובות נוספות: ${addrs.drop(1).joinToString { it.second }})")
            qrUrl.setImageBitmap(qr(url))
            capUrl.text = "2. סריקה פותחת את הצ'ט ב-Safari\n(יש בו כפתור למשחק)"
        } else {
            sb.append("אין עדיין רשת מקומית. לחצו \"צור רשת\".")
            qrUrl.setImageDrawable(null)
            capUrl.text = "2. כתובת הצ'ט תופיע כאן"
        }
        Host.lastError?.let { sb.append("\nלא הצלחנו ליצור רשת: $it.\nאפשר במקום זה להפעיל נקודה חמה מההגדרות ואז ללחוץ \"רענן כתובת\".") }
        if (Host.reservation != null || ssid != null) sb.append("\nהצ'ט ממשיך לעבוד גם כשהמסך כבוי — הודעות יופיעו בהתראות.")
        status.text = sb.toString()
    }

    private fun qrEsc(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")

    private fun qr(text: String, size: Int = 420): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size,
            mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.CHARACTER_SET to "UTF-8"))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.RGB_565)
    }

    override fun onResume() {
        super.onResume()
        Host.visible = true
        if (Host.server == null) { Host.ensureServer(this); ChatService.start(this); web.reload() }
        ChatService.clearMessages(this)
        refreshAddress()
    }

    override fun onPause() {
        Host.visible = false
        super.onPause()
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (panel.visibility == View.GONE) setPanel(true) else super.onBackPressed()
    }

    override fun onDestroy() {
        // server and network stay up in ChatService; stop them from its notification
        Host.onUpdate = null
        Host.visible = false
        web.destroy()
        super.onDestroy()
    }
}
