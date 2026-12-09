package com.progeo.toolbox.data

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.progeo.toolbox.graph
import java.util.concurrent.TimeUnit

/** Sends the photos that wait on the phone as soon as it is online, also after the app was closed. */
class PhotoUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val photos = applicationContext.graph.photoStore
        photos.load()
        if (photos.pending.isEmpty()) return Result.success()
        if (applicationContext.graph.photoSync.flush()) return Result.success()
        // Not logged in: the next app start or the daily sync tries again; no point in retrying here.
        return if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    companion object {
        private const val MAX_ATTEMPTS = 8

        fun enqueue(context: Context) {
            val request = OneTimeWorkRequestBuilder<PhotoUploadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("photo-upload", ExistingWorkPolicy.KEEP, request)
        }
    }
}
