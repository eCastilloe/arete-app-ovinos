package com.arete.app.data.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.arete.app.AreteApplication
import com.arete.app.data.repository.SyncOutcome
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** Envía la cola offline (HU-42). Solo arranca cuando el celular tiene red. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val container = (applicationContext as AreteApplication).container
        when (container.syncProcessor.run()) {
            SyncOutcome.DONE -> {
                // La copia del rancho se actualiza con lo que el servidor acaba de aplicar (HU-42).
                container.refreshRanchSnapshot()
                // HU-26: con los partos ya en el servidor, se suben sus fotos pendientes.
                container.uploadPendingBirthPhotos()
                Result.success()
            }
            SyncOutcome.STOPPED -> Result.success()
            SyncOutcome.RETRY -> Result.retry()
        }
    } catch (e: CancellationException) {
        throw e                 // WorkManager detuvo el trabajo; lo volverá a programar él
    } catch (_: Exception) {
        Result.retry()
    }
}

object SyncScheduler {
    private const val NAME = "sync-cola"

    /**
     * Pide un envío en cuanto haya red. Si ya hay uno en curso, este queda formado detrás
     * para recoger lo que se capturó mientras tanto.
     */
    fun request(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}
