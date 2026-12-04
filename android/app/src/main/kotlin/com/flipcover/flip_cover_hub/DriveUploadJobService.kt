package com.flipcover.flip_cover_hub

import android.app.job.JobParameters
import android.app.job.JobService

/** Runs DriveUploader passes under the Wi-Fi/charging constraints chosen by the user. */
class DriveUploadJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            var reschedule = false
            try {
                DriveUploader.runCycle(applicationContext)
                reschedule = DriveUploader.stopRequested
            } catch (_: Throwable) {
            } finally {
                jobFinished(params, reschedule)
            }
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        // Android's time limit or lost Wi-Fi: stop after the current 8 MB piece; the
        // resumable session lets the next run continue from there.
        DriveUploader.stopRequested = true
        return true
    }
}
