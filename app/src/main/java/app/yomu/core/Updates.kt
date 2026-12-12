package app.yomu.core

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.yomu.Yomu
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Looks for new chapters of everything in the library; in the background and on demand. */
object Updates {

    private const val WORK = "library_update"
    private val lock = Mutex()

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    /** "3 / 40" while running. */
    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status.asStateFlow()

    /** (Re)plans the background check from the settings; 0 hours = off. */
    fun schedule(context: Context) {
        val hours = Yomu.prefs.updateIntervalHours.get()
        val wm = WorkManager.getInstance(context)
        if (hours <= 0) {
            wm.cancelUniqueWork(WORK)
            return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (Yomu.prefs.updateOnlyWifi.get()) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(hours.toLong(), TimeUnit.HOURS)
            .setConstraints(constraints)
            .setInitialDelay(hours.toLong(), TimeUnit.HOURS)
            .build()
        wm.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Checks every saved comic. Returns the number of new chapters found. */
    suspend fun checkAll(notify: Boolean): Int = lock.withLock {
        withContext(Dispatchers.IO) {
            _running.value = true
            try {
                if (Yomu.extensions.installed.value.isEmpty()) Yomu.extensions.loadInstalled()
                val list = Yomu.library.favorites.value
                val done = java.util.concurrent.atomic.AtomicInteger(0)
                val limit = Semaphore(4)
                coroutineScope {
                    list.map { saved ->
                        async {
                            limit.withPermit {
                                val found = runCatching { checkOne(saved, notify) }.getOrDefault(0)
                                _status.value = "${done.incrementAndGet()} / ${list.size}"
                                found
                            }
                        }
                    }.awaitAll().sum()
                }
            } finally {
                _running.value = false
                _status.value = null
            }
        }
    }

    private suspend fun checkOne(saved: SavedManga, notify: Boolean): Int {
        val source = Yomu.extensions.source(saved.sourceId) ?: return 0
        val manga = SManga.create().apply {
            url = saved.url
            title = saved.title
            thumbnail_url = saved.thumbnail
        }
        val chapters = source.getMangaUpdate(manga, emptyList(), fetchDetails = false, fetchChapters = true).chapters
        if (chapters.isEmpty()) return 0
        val fresh = ChapterCache.store(saved.sourceId, saved.url, chapters)
        if (fresh.isEmpty()) return 0
        if (notify) Notifications.newChapters(saved.sourceId, saved.url, saved.title, fresh.map { it.name })
        if (Yomu.prefs.autoDownloadNew.get() && source is HttpSource) {
            Downloads.enqueue(source, saved.url, saved.title, saved.thumbnail, fresh)
        }
        return fresh.size
    }
}

class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Updates.checkAll(notify = true)
        return Result.success()
    }
}
