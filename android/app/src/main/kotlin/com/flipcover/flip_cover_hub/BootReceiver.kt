package com.flipcover.flip_cover_hub

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        // LOCKED_BOOT_COMPLETED is intentionally not handled: before the first unlock the
        // app's SharedPreferences are encrypted and reading them crashes the app.
        // BOOT_COMPLETED arrives right after the user unlocks the phone.
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return

        try {
            UpdateManager.scheduleBackgroundChecks(context)
            DriveUploader.scheduleJobs(context)
            MyCloudUploader.scheduleJobs(context)
            AdbWifi.keepAlive(context)
            LanRemoteServer.ensureStarted(context)
            if (action == Intent.ACTION_MY_PACKAGE_REPLACED) UpdateManager.onAppUpdated(context)

            val scheduler = CctvPrefs.isSchedulerEnabled(context)
            if (scheduler) CctvPrefs.rescheduleAllAlarms(context)

            val wantRunning = CctvPrefs.shouldCctvRun(context) ||
                (scheduler && (CctvPrefs.isNowInsideActiveWindow(context) || CctvPrefs.offHoursMode(context) == "watch"))
            if (wantRunning) {
                // Not started directly: Android 14/15 block camera services started from
                // boot/update broadcasts. A short exact alarm is an allowed trigger.
                CctvPrefs.scheduleDeferredStart(context, 15_000L)
            }
        } catch (_: Exception) {
        }
    }
}
