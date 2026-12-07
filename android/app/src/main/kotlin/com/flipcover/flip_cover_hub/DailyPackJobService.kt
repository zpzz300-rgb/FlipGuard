package com.flipcover.flip_cover_hub

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/**
 * Wakes up every few hours while the phone is charging and makes the missing day packs
 * (summary video + report). The work itself runs on its own thread in the app's process
 * (kept alive by the surveillance service), so Android's 10-minute job limit can't cut a
 * long encode in half; an interrupted pack is simply made again next time.
 */
class DailyPackJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        DailyPack.runPendingAsync(applicationContext)
        return false
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    companion object {
        private const val JOB_ID = 4401

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
            try {
                if (!CctvPrefs.dailyPack(ctx)) {
                    js.cancel(JOB_ID)
                    return
                }
                if (js.getPendingJob(JOB_ID) != null) return
                js.schedule(
                    JobInfo.Builder(JOB_ID, ComponentName(ctx, DailyPackJobService::class.java))
                        .setRequiresCharging(true)
                        .setPeriodic(3 * 60 * 60 * 1000L)
                        .setPersisted(true)
                        .build()
                )
            } catch (_: Exception) {
            }
        }
    }
}
