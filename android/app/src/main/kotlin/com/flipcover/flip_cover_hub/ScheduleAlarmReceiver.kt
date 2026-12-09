package com.flipcover.flip_cover_hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings

class ScheduleAlarmReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_START = "com.flipcover.flip_cover_hub.ALARM_CCTV_START"
        const val ACTION_STOP = "com.flipcover.flip_cover_hub.ALARM_CCTV_STOP"

        /**
         * Android 11+ only lets a camera foreground service use the camera when it was
         * started while the app was visible. With "display over other apps" granted we may
         * briefly open an invisible activity, which makes the start count as foreground.
         * Without it we fall back to a direct start (works on older Android versions).
         */
        fun startCctvReliably(context: Context) {
            if (Settings.canDrawOverlays(context)) {
                try {
                    val i = Intent(context, CctvLaunchActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    }
                    context.startActivity(i)
                    return
                } catch (_: Exception) {
                }
            }
            SurveillanceForegroundService.start(context)
        }
    }

    override fun onReceive(context: Context, intent: Intent?) {
        android.util.Log.i("FlipGuard", "schedule alarm: ${intent?.action?.substringAfterLast('.')} overlay=${Settings.canDrawOverlays(context)}")
        when (intent?.action) {
            ACTION_START -> {
                startCctvReliably(context)
                CctvPrefs.rescheduleAllAlarms(context)
            }
            ACTION_STOP -> {
                // "Watch" outside the windows: keep running; the service drops to motion-only by itself.
                if (CctvPrefs.offHoursMode(context) != "watch") SurveillanceForegroundService.stop(context)
                CctvPrefs.rescheduleAllAlarms(context)
            }
            else -> {
                // Legacy single-shot trigger fallback
                val durationMin = intent?.getIntExtra("durationMin", 30) ?: 30
                val surveillance = intent?.getBooleanExtra("surveillance", false) ?: false
                val lowBitrate = intent?.getBooleanExtra("lowBitrate", false) ?: false
                if (surveillance) {
                    startCctvReliably(context)
                } else {
                    val launchIntent = Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        putExtra("auto_record", true)
                        putExtra("durationMin", durationMin)
                        putExtra("surveillance", false)
                        putExtra("lowBitrate", lowBitrate)
                    }
                    try {
                        context.startActivity(launchIntent)
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }
}
