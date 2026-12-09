package com.progeo.toolbox.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.progeo.toolbox.graph
import java.util.concurrent.TimeUnit

/** Daily sync with a network constraint (PLAN.md section 4, step 1). */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        // Never compete with a running flash for CPU or storage.
        if (graph.flash.isActive || graph.m5.isActive) return Result.retry()
        // Routers: send what waited for the network (passwords, backups, reports).
        val routersSent = graph.routerSync.flush()
        // Photos of installations that waited for the network.
        val photosSent = graph.photoSync.flush()
        // What staff assigned in the meantime (offline/logged out: nothing to do, no retry).
        graph.assigned.check()
        val lua = graph.sync.sync().isSuccess
        val m5 = graph.syncM5().isSuccess
        return if (lua && m5 && routersSent && photosSent) Result.success() else Result.retry()
    }

    companion object {
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            val workManager = WorkManager.getInstance(context)
            // "bundle-sync" was scheduled under the old package name (com.progeo.luaflasher.data.SyncWorker);
            // WorkManager stores the class name, so that entry would fail forever. Drop it and use a new name.
            workManager.cancelUniqueWork("bundle-sync")
            workManager.enqueueUniquePeriodicWork("bundle-sync-2", ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
