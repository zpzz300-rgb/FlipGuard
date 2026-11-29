package com.flipcover.flip_cover_hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            if (CctvPrefs.isSchedulerEnabled(context)) {
                CctvPrefs.rescheduleAllAlarms(context)
                if (CctvPrefs.isNowInsideActiveWindow(context)) {
                    try {
                        SurveillanceForegroundService.start(context)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }
}
