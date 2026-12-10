package com.flipcover.flip_cover_hub

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings

/**
 * Wireless debugging switch (the app holds WRITE_SECURE_SETTINGS). Samsung turns it off by
 * itself whenever the Wi-Fi drops and comes back, which cuts the PC off from the phone.
 * With "keepAdb" on, the camera service switches it on again when it finds it off (on Wi-Fi),
 * and the bot's /adb on|off|status does it on demand.
 */
object AdbWifi {
    private const val KEY = "adb_wifi_enabled"

    fun isOn(ctx: Context): Boolean = try {
        Settings.Global.getInt(ctx.contentResolver, KEY, 0) == 1
    } catch (_: Exception) {
        false
    }

    fun set(ctx: Context, on: Boolean): Boolean = try {
        Settings.Global.putInt(ctx.contentResolver, KEY, if (on) 1 else 0)
        isOn(ctx) == on
    } catch (_: Exception) {
        false
    }

    fun onWifi(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } catch (_: Exception) {
        false
    }

    /** Called every minute or so by the camera service: puts it back on when it was switched off. */
    fun keepAlive(ctx: Context) {
        if (!CctvPrefs.keepAdb(ctx) || !onWifi(ctx) || isOn(ctx)) return
        if (set(ctx, true)) android.util.Log.i("FlipGuard", "wireless debugging was off: switched it back on")
    }
}
