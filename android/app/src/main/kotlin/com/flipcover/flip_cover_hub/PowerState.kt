package com.flipcover.flip_cover_hub

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/**
 * "On the charger" for our purposes. BatteryManager.isCharging turns false while the phone is
 * still plugged in once Samsung battery protection holds it at 85% (status NOT_CHARGING), which
 * made "the charger was unplugged!" alerts fire every time the cap was reached (2026-12-09).
 */
object PowerState {
    fun plugged(ctx: Context): Boolean {
        val b = try {
            ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        } catch (_: Exception) {
            null
        }
        if (b != null) return b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        return (ctx.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).isCharging
    }
}
