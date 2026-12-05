package com.flipcover.flip_cover_hub

import android.app.Activity

/**
 * Invisible, instantly-finishing activity used by scheduled/boot starts so the camera
 * foreground service is started while the app is in the foreground and is therefore
 * allowed to open the camera (Android 11+ "while-in-use" rule).
 */
class CctvLaunchActivity : Activity() {
    private var started = false

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        // Shown above the lock screen, so it really comes to the front (and the camera
        // start counts as "in use") when the phone is locked but the screen is on.
        // It never turns the screen on by itself.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) setShowWhenLocked(true)
    }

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
