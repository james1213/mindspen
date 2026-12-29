package app.mindspen.android.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import app.mindspen.android.MindsPenApp
import app.mindspen.android.data.NotesRepository
import app.mindspen.android.api.ApiException
import app.mindspen.android.api.SessionExpiredException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Kiedy synchronizować (api/README.md, rozdział 6.3): ~1 s po zmianie (zbiera szybkie pisanie),
 * od razu po powiadomieniu z WebSocket, co godzinę w tle. WorkManager czeka na sieć i działa
 * także po zamknięciu aplikacji.
 */
class SyncScheduler(private val context: Context, private val scope: CoroutineScope) {
    private var debounce: Job? = null

    fun requestSoon() {
        debounce?.cancel()
        debounce = scope.launch {
            delay(1_000)
            syncNow()
        }
    }

    /**
     * Synchronizuje od razu. Po nieudanych próbach WorkManager czeka coraz dłużej (do kilku godzin), a praca dopisana do
     * kolejki czekałaby razem z nim — dlatego czekającą próbę zastępujemy, a dopisujemy się tylko do trwającej.
     */
    fun syncNow() {
        scope.launch {
            val manager = WorkManager.getInstance(context)
            val running = manager.getWorkInfosForUniqueWorkFlow(WORK).first().any { it.state == WorkInfo.State.RUNNING }
            enqueue(manager, if (running) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.REPLACE)
        }
    }

    private fun enqueue(manager: WorkManager, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build()
        manager.enqueueUniqueWork(WORK, policy, request)
    }

    fun schedulePeriodic() {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(1, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancelAll() {
        debounce?.cancel()
        WorkManager.getInstance(context).cancelUniqueWork(WORK)
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
    }

    companion object {
        const val WORK = "sync"
        const val PERIODIC = "sync-periodic"
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MindsPenApp).container
        if (container.session.current() == null) return Result.success()
        return try {
            container.sync.sync()
            // Notatki dłużej niż 30 dni w koszu znikają na zawsze (api/README.md, rozdział 3)
            if (container.notes.emptyTrash(NotesRepository.TRASH_DAYS) > 0) container.sync.sync()
            Result.success()
        } catch (e: SessionExpiredException) {
            Result.success() // interfejs pokaże ekran logowania
        } catch (e: ApiException) {
            if (e.status >= 500) Result.retry() else Result.failure()
        } catch (e: IOException) {
            Result.retry()
        }
    }
}
