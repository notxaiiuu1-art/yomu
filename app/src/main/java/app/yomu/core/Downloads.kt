package app.yomu.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.yomu.Yomu
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * Chapters saved on the phone for reading offline. Each chapter is a folder with its pages
 * (001.img, 002.img, …) and a small info file; a chapter counts as downloaded once all pages
 * are there. One chapter is downloaded at a time.
 */
object Downloads {

    /** Pages of downloaded chapters have this in front of their file path as [Page.url]. */
    const val LOCAL_PREFIX = "yomu-local:"

    data class Task(
        val sourceId: Long,
        val mangaUrl: String,
        val mangaTitle: String,
        val thumbnail: String?,
        val chapterUrl: String,
        val chapterName: String,
    ) {
        val id get() = "$sourceId|$chapterUrl"
    }

    @Serializable
    private data class ChapterInfo(val sourceId: Long, val mangaUrl: String, val chapterUrl: String, val chapterName: String, val pages: Int)

    @Serializable
    data class ComicInfo(val sourceId: Long, val mangaUrl: String, val title: String, val thumbnail: String? = null)

    private val json = Json { ignoreUnknownKeys = true }
    private val root by lazy { File(Yomu.app.filesDir, "downloads").apply { mkdirs() } }

    private val _queue = MutableStateFlow<List<Task>>(emptyList())
    val queue: StateFlow<List<Task>> = _queue.asStateFlow()

    /** Task id → 0..1 for the chapter being downloaded. */
    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val progress: StateFlow<Map<String, Float>> = _progress.asStateFlow()

    /** Ids ("sourceId|chapterUrl") of chapters that are fully downloaded. */
    private val _done = MutableStateFlow<Set<String>>(emptySet())
    val done: StateFlow<Set<String>> = _done.asStateFlow()

    /** Last problem, shown in the download list. */
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private var runner: Job? = null
    @Volatile private var scanned = false

    private fun hash(text: String) =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }.take(24)

    private fun comicDir(sourceId: Long, mangaUrl: String) = File(root, hash("$sourceId|$mangaUrl"))
    private fun chapterDir(sourceId: Long, mangaUrl: String, chapterUrl: String) =
        File(comicDir(sourceId, mangaUrl), hash(chapterUrl))

    /** Reads what is on disk once (call from a background thread at start). */
    fun scan() {
        if (scanned) return
        val found = HashSet<String>()
        root.listFiles()?.forEach { comic ->
            comic.listFiles()?.forEach { ch ->
                val info = File(ch, "info.json")
                if (info.exists()) {
                    runCatching { json.decodeFromString<ChapterInfo>(info.readText()) }.getOrNull()?.let {
                        found += "${it.sourceId}|${it.chapterUrl}"
                    }
                }
            }
        }
        _done.value = found
        scanned = true
    }

    fun isDownloaded(sourceId: Long, chapterUrl: String) = "$sourceId|$chapterUrl" in _done.value

    /** Comics that have at least one downloaded chapter. */
    fun comics(): List<ComicInfo> = root.listFiles()?.mapNotNull { dir ->
        runCatching { json.decodeFromString<ComicInfo>(File(dir, "comic.json").readText()) }.getOrNull()
            ?.takeIf { dir.listFiles()?.any { File(it, "info.json").exists() } == true }
    }.orEmpty()

    fun hasDownloads(sourceId: Long, mangaUrl: String): Boolean =
        comicDir(sourceId, mangaUrl).listFiles()?.any { File(it, "info.json").exists() } == true

    /** The pages of a downloaded chapter, or null if it isn't (fully) downloaded. */
    fun localPages(sourceId: Long, mangaUrl: String, chapterUrl: String): List<Page>? {
        val dir = chapterDir(sourceId, mangaUrl, chapterUrl)
        if (!File(dir, "info.json").exists()) return null
        val files = dir.listFiles { f -> f.name.endsWith(".img") }?.sortedBy { it.name } ?: return null
        if (files.isEmpty()) return null
        return files.mapIndexed { i, f -> Page(i, LOCAL_PREFIX + f.absolutePath) }
    }

    fun enqueue(source: HttpSource, mangaUrl: String, mangaTitle: String, thumbnail: String?, chapters: List<SChapter>) {
        val tasks = chapters
            .filter { !isDownloaded(source.id, it.url) }
            .map { Task(source.id, mangaUrl, mangaTitle, thumbnail, it.url, it.name) }
        _queue.update { q -> q + tasks.filter { t -> q.none { it.id == t.id } } }
        runCatching {
            val dir = comicDir(source.id, mangaUrl).apply { mkdirs() }
            File(dir, "comic.json").writeText(json.encodeToString(ComicInfo(source.id, mangaUrl, mangaTitle, thumbnail)))
        }
        start()
    }

    fun cancel(task: Task) {
        _queue.update { q -> q.filterNot { it.id == task.id } }
    }

    fun cancelAll() {
        _queue.value = emptyList()
    }

    fun delete(sourceId: Long, mangaUrl: String, chapterUrls: Collection<String>) {
        for (url in chapterUrls) {
            chapterDir(sourceId, mangaUrl, url).deleteRecursively()
            _done.update { it - "$sourceId|$url" }
        }
        val comic = comicDir(sourceId, mangaUrl)
        if (comic.listFiles()?.none { it.isDirectory } == true) comic.deleteRecursively()
    }

    /** Deletes every downloaded chapter of one comic. */
    fun deleteComic(sourceId: Long, mangaUrl: String) {
        val dir = comicDir(sourceId, mangaUrl)
        val ids = dir.listFiles()?.mapNotNull { ch ->
            runCatching { json.decodeFromString<ChapterInfo>(File(ch, "info.json").readText()) }.getOrNull()
                ?.let { "${it.sourceId}|${it.chapterUrl}" }
        }.orEmpty().toSet()
        dir.deleteRecursively()
        _done.update { it - ids }
    }

    fun totalBytes(): Long = root.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    private fun onUnmeteredNetwork(): Boolean {
        val cm = Yomu.app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    @Synchronized
    private fun start() {
        if (runner?.isActive == true) return
        runner = Yomu.scope.launch(Dispatchers.IO) {
            while (true) {
                val task = _queue.value.firstOrNull() ?: break
                if (Yomu.prefs.downloadOnlyWifi.get() && !onUnmeteredNetwork()) {
                    _error.value = "Wartet auf WLAN (Einstellung „Nur über WLAN“)"
                    Notifications.downloadProgress(task.mangaTitle, "Wartet auf WLAN …", -1f, _queue.value.size)
                    delay(15_000)
                    continue
                }
                _error.value = null
                try {
                    download(task)
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    _error.value = "${task.mangaTitle} – ${task.chapterName}: ${Errors.friendly(e)}"
                }
                _progress.update { it - task.id }
                _queue.update { q -> q.filterNot { it.id == task.id } }
            }
            Notifications.downloadsFinished(_error.value)
        }
    }

    private suspend fun download(task: Task) {
        if (Yomu.extensions.installed.value.isEmpty()) Yomu.extensions.loadInstalled()
        val source = Yomu.extensions.source(task.sourceId) as? HttpSource
            ?: error("Quelle ist nicht installiert")
        val chapter = SChapter.create().apply {
            url = task.chapterUrl
            name = task.chapterName
        }
        val pages = source.getPageList(chapter)
        check(pages.isNotEmpty()) { "Kapitel hat keine Seiten" }
        val dir = chapterDir(task.sourceId, task.mangaUrl, task.chapterUrl).apply { mkdirs() }
        pages.forEachIndexed { i, page ->
            // Stop early if the task was cancelled.
            if (_queue.value.none { it.id == task.id }) {
                dir.deleteRecursively()
                return
            }
            val target = File(dir, "%04d.img".format(i))
            if (!target.exists() || target.length() == 0L) {
                val cached = Images.pageFile(source, task.chapterUrl, page)
                cached.copyTo(target, overwrite = true)
            }
            val p = (i + 1f) / pages.size
            _progress.update { it + (task.id to p) }
            Notifications.downloadProgress(task.mangaTitle, task.chapterName, p, _queue.value.size)
        }
        File(dir, "info.json").writeText(
            json.encodeToString(ChapterInfo(task.sourceId, task.mangaUrl, task.chapterUrl, task.chapterName, pages.size)),
        )
        _done.update { it + task.id }
    }
}
