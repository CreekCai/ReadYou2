package me.ash.reader.domain.service

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class FeedRewriteWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted parameters: WorkerParameters,
    private val rewrites: FeedRewriteService,
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val feedId = inputData.getString(FEED_ID) ?: return Result.failure()
        return if (rewrites.process(feedId)) Result.success() else Result.retry()
    }

    companion object {
        private const val FEED_ID = "feedId"

        internal fun enqueue(workManager: WorkManager, feedId: String, expediteRetry: Boolean = false) {
            val policy = if (expediteRetry) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.APPEND_OR_REPLACE
            workManager.enqueueUniqueWork(
                workName(feedId),
                policy,
                OneTimeWorkRequestBuilder<FeedRewriteWorker>()
                    .setInputData(workDataOf(FEED_ID to feedId))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
        }

        internal fun cancel(workManager: WorkManager, feedId: String) {
            workManager.cancelUniqueWork(workName(feedId))
        }

        private fun workName(feedId: String) = "FEED_REWRITE:$feedId"
    }
}
