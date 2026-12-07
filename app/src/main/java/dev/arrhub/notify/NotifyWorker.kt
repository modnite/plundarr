package dev.arrhub.notify

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/** Background check every 15 minutes (Android's minimum for periodic work). */
class NotifyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Notifier.runCheck(applicationContext)
        return Result.success()
    }
}
