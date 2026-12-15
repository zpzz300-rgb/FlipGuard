package com.flipcover.flip_cover_hub

import android.app.job.JobParameters
import android.app.job.JobService

/** Runs MyCloudUploader background pass under Wi-Fi/charging constraints. */
class MyCloudUploadJobService : JobService() {
    override fun onStartJob(params: JobParameters?): Boolean {
        Thread {
            var reschedule = false
            try {
                MyCloudUploader.runCycle(applicationContext)
                MyCloudUploader.checkRadar(applicationContext)
                reschedule = MyCloudUploader.stopRequested
            } catch (_: Throwable) {
            } finally {
                jobFinished(params, reschedule)
            }
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        MyCloudUploader.stopRequested = true
        return true
    }
}
