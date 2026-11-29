package com.flipcover.flip_cover_hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class ScheduleAlarmReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_START = "com.flipcover.flip_cover_hub.ALARM_CCTV_START"
        const val ACTION_STOP = "com.flipcover.flip_cover_hub.ALARM_CCTV_STOP"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_START -> {
                SurveillanceForegroundService.start(context)
                CctvPrefs.rescheduleAllAlarms(context)
            }
            ACTION_STOP -> {
                SurveillanceForegroundService.stop(context)
                CctvPrefs.rescheduleAllAlarms(context)
            }
            else -> {
                // Legacy single-shot trigger fallback
                val durationMin = intent?.getIntExtra("durationMin", 30) ?: 30
                val surveillance = intent?.getBooleanExtra("surveillance", false) ?: false
                val lowBitrate = intent?.getBooleanExtra("lowBitrate", false) ?: false
                if (surveillance) {
                    SurveillanceForegroundService.start(context)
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
