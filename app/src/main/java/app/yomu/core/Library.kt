package app.yomu.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate

@Serializable
data class SavedManga(
    val sourceId: Long,
    val url: String,
    val title: String,
    val thumbnail: String? = null,
    val addedAt: Long = System.currentTimeMillis(),
    // Details for the library search; filled when the comic's page is opened.
    val author: String? = null,
    val artist: String? = null,
    val description: String? = null,
    val genre: String? = null,
    /** When the details above were last loaded from the source, 0 = never. */
    val detailsAt: Long = 0,
    /** Categories (folders) this comic is in; empty = only in "Alle". */
    val categories: Set<String> = emptySet(),
    /** Number of chapters the last time the chapter list was loaded (for the unread counter). */
    val totalChapters: Int = 0,
    /** When a new chapter was last seen (upload date or when it was found), for sorting. */
    val lastChapterAt: Long = 0,
)

@Serializable
data class Progress(
    val lastChapterUrl: String? = null,
    val lastChapterName: String? = null,
    val lastPage: Int = 0,
    val lastReadAt: Long = 0,
    val read: Set<String> = emptySet(),
    // So "Zuletzt gelesen" can show comics that aren't saved in the library.
    val title: String? = null,
    val thumbnail: String? = null,
)

@Serializable
data class LibraryFile(
    val favorites: List<SavedManga> = emptyList(),
    val progress: Map<String, Progress> = emptyMap(),
    /** Own hashtags per comic (key = [Library.key]); kept even when a comic is removed from the library. */
    val tags: Map<String, List<String>> = emptyMap(),
    /** Category names in the order shown. */
    val categories: List<String> = emptyList(),
    /** Reading mode per comic (key = [Library.key], value = [ReaderMode] name). */
    val readerModes: Map<String, String> = emptyMap(),
    /** Chapters finished per day ("2026-12-12" → 4), for the statistics. */
    val readLog: Map<String, Int> = emptyMap(),
)

/**
 * Favourites, reading progress, hashtags, categories and statistics, kept in one JSON file.
 *
 * Changes are written a moment later in one go (and immediately when the app goes to the
 * background), not on every page turn.
 */
class Library(context: Context) {

    private val file = File(context.filesDir, "library.json")
    private val json = Json { ignoreUnknownKeys = true }

    private val initial = runCatching { json.decodeFromString<LibraryFile>(file.readText()) }.getOrElse { LibraryFile() }

    private val _favorites = MutableStateFlow(initial.favorites)
    val favorites: StateFlow<List<SavedManga>> = _favorites.asStateFlow()

    private val _progress = MutableStateFlow(initial.progress)
    val progress: StateFlow<Map<String, Progress>> = _progress.asStateFlow()

    private val _tags = MutableStateFlow(initial.tags)
    val tags: StateFlow<Map<String, List<String>>> = _tags.asStateFlow()

    private val _categories = MutableStateFlow(initial.categories)
    val categories: StateFlow<List<String>> = _categories.asStateFlow()

    private val _readerModes = MutableStateFlow(initial.readerModes)

    private val _readLog = MutableStateFlow(initial.readLog)
    val readLog: StateFlow<Map<String, Int>> = _readLog.asStateFlow()

    fun key(sourceId: Long, url: String) = "$sourceId|$url"

    // ------------------------------------------------------------------ hashtags

    fun tagsOf(sourceId: Long, url: String): List<String> = _tags.value[key(sourceId, url)].orEmpty()

    fun setTags(sourceId: Long, url: String, tags: List<String>) {
        val k = key(sourceId, url)
        _tags.update { map -> if (tags.isEmpty()) map - k else map + (k to tags) }
        save()
    }

    // ------------------------------------------------------------------ favourites

    fun isFavorite(sourceId: Long, url: String) = _favorites.value.any { it.sourceId == sourceId && it.url == url }

    fun favorite(sourceId: Long, url: String): SavedManga? =
        _favorites.value.firstOrNull { it.sourceId == sourceId && it.url == url }

    fun toggleFavorite(manga: SavedManga) {
        _favorites.update { list ->
            if (list.any { it.sourceId == manga.sourceId && it.url == manga.url }) {
                list.filterNot { it.sourceId == manga.sourceId && it.url == manga.url }
            } else {
                list + manga
            }
        }
        save()
    }

    fun removeFavorite(sourceId: Long, url: String) {
        _favorites.update { list -> list.filterNot { it.sourceId == sourceId && it.url == url } }
        save()
    }

    fun addFavorite(manga: SavedManga) {
        _favorites.update { list ->
            if (list.any { it.sourceId == manga.sourceId && it.url == manga.url }) list else list + manga
        }
        save()
    }

    fun updateFavorite(manga: SavedManga) {
        _favorites.update { list ->
            list.map { old ->
                if (old.sourceId == manga.sourceId && old.url == manga.url) {
                    // Never lose details we already have because one refresh came back thin.
                    manga.copy(
                        addedAt = old.addedAt,
                        author = manga.author ?: old.author,
                        artist = manga.artist ?: old.artist,
                        description = manga.description ?: old.description,
                        genre = manga.genre ?: old.genre,
                        detailsAt = maxOf(manga.detailsAt, old.detailsAt),
                        categories = old.categories,
                        totalChapters = if (manga.totalChapters > 0) manga.totalChapters else old.totalChapters,
                        lastChapterAt = maxOf(manga.lastChapterAt, old.lastChapterAt),
                    )
                } else {
                    old
                }
            }
        }
        save()
    }

    /** After a chapter list was loaded: remembers the count and when something new appeared. */
    fun updateChapterInfo(sourceId: Long, url: String, total: Int, newestUpload: Long) {
        var changed = false
        _favorites.update { list ->
            list.map { old ->
                if (old.sourceId == sourceId && old.url == url) {
                    val grew = total > old.totalChapters && old.totalChapters > 0
                    val latest = maxOf(old.lastChapterAt, newestUpload, if (grew) System.currentTimeMillis() else 0L)
                    if (old.totalChapters != total || old.lastChapterAt != latest) changed = true
                    old.copy(totalChapters = total, lastChapterAt = latest)
                } else {
                    old
                }
            }
        }
        if (changed) save()
    }

    fun unreadCount(m: SavedManga): Int {
        if (m.totalChapters <= 0) return 0
        val read = _progress.value[key(m.sourceId, m.url)]?.read?.size ?: 0
        return (m.totalChapters - read).coerceAtLeast(0)
    }

    // ------------------------------------------------------------------ categories

    fun addCategory(name: String) {
        val n = name.trim()
        if (n.isEmpty() || n in _categories.value) return
        _categories.update { it + n }
        save()
    }

    fun renameCategory(old: String, new: String) {
        val n = new.trim()
        if (n.isEmpty() || n == old || n in _categories.value) return
        _categories.update { list -> list.map { if (it == old) n else it } }
        _favorites.update { list -> list.map { m -> if (old in m.categories) m.copy(categories = m.categories - old + n) else m } }
        save()
    }

    fun deleteCategory(name: String) {
        _categories.update { it - name }
        _favorites.update { list -> list.map { m -> if (name in m.categories) m.copy(categories = m.categories - name) else m } }
        save()
    }

    fun setCategories(sourceId: Long, url: String, categories: Set<String>) {
        _favorites.update { list ->
            list.map { if (it.sourceId == sourceId && it.url == url) it.copy(categories = categories) else it }
        }
        save()
    }

    // ------------------------------------------------------------------ reader mode per comic

    fun readerModeOf(sourceId: Long, url: String): ReaderMode? =
        _readerModes.value[key(sourceId, url)]?.let { name -> ReaderMode.entries.firstOrNull { it.name == name } }

    fun setReaderMode(sourceId: Long, url: String, mode: ReaderMode) {
        val k = key(sourceId, url)
        if (_readerModes.value[k] == mode.name) return
        _readerModes.update { it + (k to mode.name) }
        save()
    }

    // ------------------------------------------------------------------ progress & history

    fun progressOf(sourceId: Long, url: String): Progress = _progress.value[key(sourceId, url)] ?: Progress()

    fun saveProgress(
        sourceId: Long,
        mangaUrl: String,
        chapterUrl: String,
        chapterName: String,
        page: Int,
        finished: Boolean,
        title: String? = null,
        thumbnail: String? = null,
    ) {
        val k = key(sourceId, mangaUrl)
        var newlyFinished = false
        _progress.update { map ->
            val old = map[k] ?: Progress()
            newlyFinished = finished && chapterUrl !in old.read
            map + (
                k to old.copy(
                    lastChapterUrl = chapterUrl,
                    lastChapterName = chapterName,
                    lastPage = page,
                    lastReadAt = System.currentTimeMillis(),
                    read = if (finished) old.read + chapterUrl else old.read,
                    title = title?.takeIf { it.isNotBlank() } ?: old.title,
                    thumbnail = thumbnail?.takeIf { it.isNotBlank() } ?: old.thumbnail,
                )
                )
        }
        if (newlyFinished) {
            val day = LocalDate.now().toString()
            _readLog.update { it + (day to ((it[day] ?: 0) + 1)) }
        }
        save()
    }

    fun setRead(sourceId: Long, mangaUrl: String, chapterUrls: Collection<String>, read: Boolean) {
        val k = key(sourceId, mangaUrl)
        _progress.update { map ->
            val old = map[k] ?: Progress()
            map + (k to old.copy(read = if (read) old.read + chapterUrls else old.read - chapterUrls.toSet()))
        }
        save()
    }

    /** Takes a comic out of the history; read chapters stay marked. */
    fun removeFromHistory(key: String) {
        _progress.update { map -> map[key]?.let { map + (key to it.copy(lastReadAt = 0)) } ?: map }
        save()
    }

    fun clearHistory() {
        _progress.update { map -> map.mapValues { it.value.copy(lastReadAt = 0) } }
        save()
    }

    /** Moves everything known about one comic to another (used when a comic moves to another source). */
    fun moveComic(fromSource: Long, fromUrl: String, to: SavedManga, readOnNew: Set<String>) {
        val fromKey = key(fromSource, fromUrl)
        val toKey = key(to.sourceId, to.url)
        val old = favorite(fromSource, fromUrl)
        _favorites.update { list ->
            val without = list.filterNot { (it.sourceId == fromSource && it.url == fromUrl) || (it.sourceId == to.sourceId && it.url == to.url) }
            without + to.copy(addedAt = old?.addedAt ?: to.addedAt, categories = old?.categories ?: to.categories)
        }
        _progress.update { map ->
            val p = map[fromKey] ?: Progress()
            (map - fromKey) + (toKey to p.copy(read = readOnNew, lastChapterUrl = null, lastChapterName = null, lastPage = 0, title = to.title, thumbnail = to.thumbnail))
        }
        _tags.update { map -> map[fromKey]?.let { (map - fromKey) + (toKey to it) } ?: map }
        _readerModes.update { map -> map[fromKey]?.let { (map - fromKey) + (toKey to it) } ?: map }
        save()
    }

    // ------------------------------------------------------------------ backup

    fun snapshot(): LibraryFile =
        LibraryFile(_favorites.value, _progress.value, _tags.value, _categories.value, _readerModes.value, _readLog.value)

    fun exportJson(): String = json.encodeToString(LibraryFile.serializer(), snapshot())

    /**
     * Merges a backup into the library: nothing that is already here gets lost. Returns how
     * many comics were added.
     */
    fun importJson(text: String): Int {
        val b = json.decodeFromString(LibraryFile.serializer(), text)
        var added = 0
        _favorites.update { list ->
            val have = list.associateBy { key(it.sourceId, it.url) }
            val extra = b.favorites.filter { key(it.sourceId, it.url) !in have }
            added = extra.size
            list + extra
        }
        _progress.update { map ->
            val merged = map.toMutableMap()
            for ((k, p) in b.progress) {
                val mine = merged[k]
                merged[k] = if (mine == null) {
                    p
                } else {
                    val newer = if (p.lastReadAt > mine.lastReadAt) p else mine
                    newer.copy(read = mine.read + p.read, title = newer.title ?: mine.title ?: p.title, thumbnail = newer.thumbnail ?: mine.thumbnail ?: p.thumbnail)
                }
            }
            merged
        }
        _tags.update { map ->
            val merged = map.toMutableMap()
            for ((k, t) in b.tags) merged[k] = (merged[k].orEmpty() + t).distinct()
            merged
        }
        _categories.update { (it + b.categories).distinct() }
        _readerModes.update { b.readerModes + it }
        _readLog.update { map ->
            val merged = map.toMutableMap()
            for ((d, n) in b.readLog) merged[d] = maxOf(merged[d] ?: 0, n)
            merged
        }
        save()
        return added
    }

    // ------------------------------------------------------------------ saving

    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pending: Job? = null
    private val pendingLock = Any()

    /** Writes about a second later; many changes in a row become one write. */
    private fun save() {
        synchronized(pendingLock) {
            pending?.cancel()
            pending = writer.launch {
                delay(1_000)
                writeNow()
            }
        }
    }

    /** Writes right away (the app is going to the background). */
    fun flush() {
        synchronized(pendingLock) { pending?.cancel() }
        writeNow()
    }

    @Synchronized
    private fun writeNow() {
        runCatching {
            val tmp = File(file.parentFile, "library.json.tmp")
            tmp.writeText(json.encodeToString(LibraryFile.serializer(), snapshot()))
            tmp.renameTo(file)
        }
    }
}
