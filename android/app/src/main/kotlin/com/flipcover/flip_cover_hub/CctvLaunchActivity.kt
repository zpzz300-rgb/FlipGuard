package com.flipcover.flip_cover_hub

import android.app.Activity

/**
 * Invisible, instantly-finishing activity used by scheduled/boot starts so the camera
 * foreground service is started while the app is in the foreground and is therefore
 * allowed to open the camera (Android 11+ "while-in-use" rule).
 */
class CctvLaunchActivity : Activity() {
    private var started = false

    override fun onResume() {
        super.onResume()
        if (started) return
        started = true
        SurveillanceForegroundService.start(this)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
