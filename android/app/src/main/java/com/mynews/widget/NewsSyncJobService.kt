package com.mynews.widget

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.Executors

class NewsSyncJobService : JobService() {

    override fun onStartJob(params: JobParameters?): Boolean {
        executor.execute {
            try {
                val result = NewsRepository.fetchAndCache(applicationContext)
                if (result is NewsRepository.FetchResult.Success) {
                    NewsWidgetProvider.triggerLocalRedraw(applicationContext)
                }
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean = false

    companion object {
        private const val JOB_ID = 3001
        private const val INTERVAL_MS = 15 * 60 * 1000L
        private val executor = Executors.newSingleThreadExecutor()

        fun schedulePeriodicSync(context: Context) {
            try {
                val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                val existing = scheduler.allPendingJobs.any { it.id == JOB_ID }
                if (existing) return

                val component = ComponentName(context, NewsSyncJobService::class.java)
                // Omit setRequiredNetworkType so only INTERNET permission is required (avoids Android 15 SecurityException)
                val jobInfo = JobInfo.Builder(JOB_ID, component)
                    .setPeriodic(INTERVAL_MS)
                    .build()
                scheduler.schedule(jobInfo)
            } catch (_: Exception) {
                // Never crash caller if OEM restricts background JobScheduler
            }
        }
    }
}
