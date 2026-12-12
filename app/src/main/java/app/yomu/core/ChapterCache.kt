package app.yomu.core

import app.yomu.Yomu
import eu.kanade.tachiyomi.source.model.SChapter
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

/**
 * The last loaded chapter list of each comic, on disk. A comic's page shows it at once (and
 * offline), the update check compares against it, and the unread counter is based on it.
 */
object ChapterCache {

    @Serializable
    private data class Entry(
        val url: String,
        val name: String,
        val date: Long = 0,
        val number: Float = -1f,
        val scanlator: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val dir by lazy { File(Yomu.app.filesDir, "chapters").apply { mkdirs() } }

    private fun fileFor(sourceId: Long, mangaUrl: String): File {
        val hash = MessageDigest.getInstance("SHA-1").digest("$sourceId|$mangaUrl".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.json")
    }

    fun read(sourceId: Long, mangaUrl: String): List<SChapter>? = runCatching {
        val file = fileFor(sourceId, mangaUrl)
        if (!file.exists()) return null
        json.decodeFromString<List<Entry>>(file.readText()).map { e ->
            SChapter.create().apply {
                url = e.url
                name = e.name
                date_upload = e.date
                chapter_number = e.number
                scanlator = e.scanlator
            }
        }
    }.getOrNull()

    @Synchronized
    fun write(sourceId: Long, mangaUrl: String, chapters: List<SChapter>) {
        runCatching {
            val entries = chapters.map { Entry(it.url, it.name, it.date_upload, it.chapter_number, it.scanlator) }
            val file = fileFor(sourceId, mangaUrl)
            val tmp = File(dir, file.name + ".tmp")
            tmp.writeText(json.encodeToString(entries))
            tmp.renameTo(file)
        }
    }

    /** Stores a freshly loaded list and updates the library's counter; returns the chapters that are new. */
    fun store(sourceId: Long, mangaUrl: String, chapters: List<SChapter>): List<SChapter> {
        val before = read(sourceId, mangaUrl)
        write(sourceId, mangaUrl, chapters)
        val newest = chapters.maxOfOrNull { it.date_upload } ?: 0L
        Yomu.library.updateChapterInfo(sourceId, mangaUrl, chapters.size, newest)
        if (before == null) return emptyList()
        val known = before.map { it.url }.toHashSet()
        return chapters.filter { it.url !in known }
    }
}
