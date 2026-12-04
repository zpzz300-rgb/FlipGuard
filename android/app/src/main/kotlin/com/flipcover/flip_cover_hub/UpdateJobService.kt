package com.flipcover.flip_cover_hub

import android.app.job.JobParameters
import android.app.job.JobService

/** Periodic (≈6h) background update check scheduled by UpdateManager. */
class UpdateJobService : JobService() {
    @Volatile
    private var worker: Thread? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        worker = Thread {
            try {
                UpdateManager.runBackgroundCycle(applicationContext)
            } catch (_: Throwable) {
            } finally {
                jobFinished(params, false)
            }
        }.apply { start() }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        worker?.interrupt()
        return true
    }
}
