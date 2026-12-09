package com.weinproduction.isle

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import fi.iki.elonen.NanoHTTPD
import org.json.JSONObject

/**
 * What must outlive the screen: the local server and the hotspot.
 * The activity and the background service both use this one copy.
 */
object Host {
    var server: GameServer? = null
    var port = 8080
    var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    var ssid: String? = null
    var pass: String? = null
    var lastError: String? = null

    /** true while the app's screen is in front (then no message notifications are needed) */
    @Volatile var visible = false

    /** the activity redraws its connection panel through this */
    var onUpdate: (() -> Unit)? = null
    /** the service shows notifications through this: (message, sent from this phone) */
    var onChat: ((JSONObject, Boolean) -> Unit)? = null
    /** the service hears that the hotspot closed */
    var onHotspotStopped: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())

    fun ensureServer(ctx: Context) {
        if (server != null) return
        for (p in listOf(8080, 8181, 8282, 8383)) {
            try {
                val s = GameServer(ctx.applicationContext, p)
                s.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false)
                server = s; port = p; return
            } catch (_: Exception) { }
        }
    }

    /** must be called while the app is in front; the network then stays up in the background */
    fun startHotspot(ctx: Context) {
        if (reservation != null) { onUpdate?.invoke(); return }
        val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        lastError = null
        wm.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                reservation = res
                readCredentials(res)
                onUpdate?.invoke()
                main.postDelayed({ onUpdate?.invoke() }, 1500)
                main.postDelayed({ onUpdate?.invoke() }, 4000)
            }
            override fun onStopped() {
                reservation = null; ssid = null; pass = null
                onUpdate?.invoke()
                onHotspotStopped?.invoke()
            }
            override fun onFailed(reason: Int) {
                reservation = null
                lastError = when (reason) {
                    ERROR_INCOMPATIBLE_MODE -> "נקודה חמה אחרת כבר פועלת — כבו אותה ונסו שוב"
                    ERROR_TETHERING_DISALLOWED -> "המכשיר לא מאפשר נקודה חמה כרגע"
                    ERROR_NO_CHANNEL -> "אין ערוץ Wi‑Fi פנוי — כבו והדליקו Wi‑Fi ונסו שוב"
                    else -> "שגיאה $reason"
                }
                onUpdate?.invoke()
            }
        }, main)
    }

    @Suppress("DEPRECATION")
    private fun readCredentials(res: WifiManager.LocalOnlyHotspotReservation) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                val c = res.softApConfiguration
                ssid = if (Build.VERSION.SDK_INT >= 33) c.wifiSsid?.toString()?.trim('"') else c.ssid
                pass = c.passphrase
            } else {
                val c = res.wifiConfiguration
                ssid = c?.SSID?.trim('"'); pass = c?.preSharedKey?.trim('"')
            }
        } catch (_: Exception) { }
    }

    fun shutdown() {
        try { reservation?.close() } catch (_: Exception) { }
        reservation = null; ssid = null; pass = null
        try { server?.stop() } catch (_: Exception) { }
        server = null
    }
}
