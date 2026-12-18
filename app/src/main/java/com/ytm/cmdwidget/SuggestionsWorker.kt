package com.ytm.cmdwidget

import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf

class SuggestionsWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val style = inputData.getString(KEY_STYLE)
            ?: MusicRepository.getActiveStyle(applicationContext)
        val forceNetwork = inputData.getBoolean(KEY_FORCE_NETWORK, false)

        return try {
            MusicRepository.setRefreshing(applicationContext, style, true)
            YtmGlanceWidget().updateAll(applicationContext)

            MusicRepository.refreshSuggestionsAndCovers(
                context = applicationContext,
                style = style,
                forceNetwork = forceNetwork,
                isCancelled = { isStopped }
            )
            Result.success()
        } catch (_: Exception) {
            Result.success()
        } finally {
            MusicRepository.setRefreshing(applicationContext, style, false)
            try {
                YtmGlanceWidget().updateAll(applicationContext)
            } catch (_: Exception) { }
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "ytm_suggestions_fetch"
        const val KEY_STYLE = "style"
        const val KEY_FORCE_NETWORK = "force_network"

        fun enqueue(context: Context, style: String, forceNetwork: Boolean) {
            val request = OneTimeWorkRequestBuilder<SuggestionsWorker>()
                .setInputData(
                    workDataOf(
                        KEY_STYLE to style,
                        KEY_FORCE_NETWORK to forceNetwork
                    )
                )
                .build()

            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
