package com.mirrorai.studio.relay

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.mirrorai.studio.MirrorApp
import com.mirrorai.studio.core.api.MirrorUploader
import com.mirrorai.studio.core.api.RelayTarget
import com.mirrorai.studio.core.ingest.IngestState
import java.util.concurrent.TimeUnit

/** Finishes uploads after the relay is stopped, whenever the phone next has internet. */
class FlushWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = MirrorApp.instance
        val prefs = app.prefs
        val studio = prefs.studioId ?: return Result.success()
        val wedding = prefs.weddingId ?: return Result.success()
        if (prefs.demoMode) return Result.success()
        MirrorUploader(app.api, app.queue, RelayTarget(studio, wedding)).drain()
        app.api.session?.let { prefs.session = it }
        val left = app.queue.counts().filterKeys { it == IngestState.READY || it == IngestState.RETRY_WAIT }.values.sum()
        return if (left > 0) Result.retry() else Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = OneTimeWorkRequestBuilder<FlushWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("mirror-flush", ExistingWorkPolicy.REPLACE, req)
        }
    }
}
