package app.yomu.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yomu.Yomu
import app.yomu.core.ChapterCache
import app.yomu.core.Errors
import app.yomu.core.LibrarySearch
import app.yomu.core.SavedManga
import app.yomu.ui.LocalNavigator
import app.yomu.ui.MangaCard
import app.yomu.ui.Navigator
import app.yomu.ui.Screen
import app.yomu.ui.langName
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Moves a comic to another source (when its site is dead or slow): searches the title on
 * every other source, and moves favourite, read chapters, hashtags and categories over.
 */
class MigrateScreen(private val fromSourceId: Long, private val from: SManga) : Screen() {

    private val sources = Yomu.extensions.allSources().filter { s ->
        val langs = Yomu.prefs.languages.get()
        s.id != fromSourceId && (langs.isEmpty() || s.lang in langs)
    }
    private val results = mutableStateMapOf<Long, List<SManga>>()
    private var done by mutableIntStateOf(0)
    private var confirm by mutableStateOf<Pair<CatalogueSource, SManga>?>(null)
    private var moving by mutableStateOf<String?>(null)

    init {
        val limit = Semaphore(5)
        sources.forEach { source ->
            scope.launch {
                try {
                    val found = limit.withPermit {
                        withContext(Dispatchers.IO) { source.getSearchManga(1, from.title, source.getFilterList()).mangas }
                    }
                    // Closest titles first.
                    val key = LibrarySearch.fold(from.title)
                    results[source.id] = found.distinctBy { it.url }.sortedByDescending { similarity(LibrarySearch.fold(it.title), key) }
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                } finally {
                    done++
                }
            }
        }
    }

    private fun similarity(a: String, b: String): Int = when {
        a == b -> 3
        a.startsWith(b) || b.startsWith(a) -> 2
        a.contains(b) || b.contains(a) -> 1
        else -> 0
    }

    /** "Chapter 12.5", "Ch. 12.5 - Title" → 12.5; used to carry read marks over. */
    private fun number(ch: SChapter): Float? {
        if (ch.chapter_number >= 0f) return ch.chapter_number
        return Regex("""(?i)(?:ch(?:apter)?|kapitel|ep(?:isode)?)\.?\s*(\d+(?:\.\d+)?)""").find(ch.name)?.groupValues?.get(1)?.toFloatOrNull()
            ?: Regex("""(\d+(?:\.\d+)?)""").find(ch.name)?.groupValues?.get(1)?.toFloatOrNull()
    }

    private fun migrate(nav: Navigator, target: CatalogueSource, manga: SManga) {
        moving = "Lade Kapitel von ${target.name} …"
        scope.launch {
            try {
                val update = withContext(Dispatchers.IO) {
                    target.getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = true)
                }
                val details = update.manga.also {
                    if (it.url.isBlank()) it.url = manga.url
                    if (it.title.isBlank()) it.title = manga.title
                    if (it.thumbnail_url.isNullOrBlank()) it.thumbnail_url = manga.thumbnail_url
                }
                // Read chapters: matched by chapter number, else by name.
                val oldChapters = withContext(Dispatchers.IO) { ChapterCache.read(fromSourceId, from.url) }.orEmpty()
                val oldRead = Yomu.library.progressOf(fromSourceId, from.url).read
                val readOld = oldChapters.filter { it.url in oldRead }
                val readNumbers = readOld.mapNotNull { number(it) }.toSet()
                val readNames = readOld.map { LibrarySearch.fold(it.name) }.toSet()
                val readNew = update.chapters.filter { c ->
                    number(c)?.let { it in readNumbers } ?: (LibrarySearch.fold(c.name) in readNames)
                }.map { it.url }.toSet()

                val old = Yomu.library.favorite(fromSourceId, from.url)
                val saved = SavedManga(
                    sourceId = target.id,
                    url = details.url,
                    title = details.title,
                    thumbnail = details.thumbnail_url,
                    author = details.author ?: old?.author,
                    artist = details.artist ?: old?.artist,
                    description = details.description ?: old?.description,
                    genre = details.genre ?: old?.genre,
                    detailsAt = System.currentTimeMillis(),
                )
                Yomu.library.moveComic(fromSourceId, from.url, saved, readNew)
                withContext(Dispatchers.IO) { ChapterCache.store(target.id, details.url, update.chapters) }
                moving = null
                // Close this screen and the old comic page, open the comic on its new source.
                nav.pop()
                nav.replace(MangaScreen(target.id, details))
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                moving = "Umzug fehlgeschlagen: ${Errors.friendly(e)}"
            }
        }
    }

    @Composable
    override fun Content() {
        val nav = LocalNavigator.current
        val ordered = sources.filter { !results[it.id].isNullOrEmpty() }

        confirm?.let { (target, manga) ->
            AlertDialog(
                onDismissRequest = { confirm = null },
                title = { Text("Nach ${target.name} umziehen?") },
                text = {
                    Text(
                        "„${from.title}“ wird durch „${manga.title}“ (${target.name}) ersetzt. " +
                            "Gelesene Kapitel, Hashtags und Kategorien werden übernommen.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirm = null
                        migrate(nav, target, manga)
                    }) { Text("Umziehen") }
                },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text("Abbrechen") } },
            )
        }
        moving?.let { msg ->
            AlertDialog(
                onDismissRequest = { if (!msg.startsWith("Lade")) moving = null },
                title = { Text("Umziehen") },
                text = { Text(msg) },
                confirmButton = {
                    if (!msg.startsWith("Lade")) TextButton(onClick = { moving = null }) { Text("OK") }
                },
            )
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Umziehen: ${from.title}", maxLines = 1) },
                    navigationIcon = {
                        IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                    },
                )
            },
        ) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    Text(
                        if (done < sources.size) "Suche auf anderen Quellen … $done / ${sources.size}" else "Wähle die neue Quelle:",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp),
                    )
                }
                if (done >= sources.size && ordered.isEmpty()) {
                    item {
                        Text(
                            "Auf keiner anderen Quelle gefunden. Installiere weitere Erweiterungen und versuch es nochmal.",
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                items(ordered, key = { it.id }) { source ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Text(
                            "${source.name} · ${langName(source.lang)}",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(results[source.id].orEmpty(), key = { it.url }) { manga ->
                                Column(Modifier.width(120.dp)) {
                                    MangaCard(manga.title, manga.thumbnail_url, source) { confirm = source to manga }
                                }
                            }
                        }
                    }
                }
                if (done < sources.size) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                    }
                }
            }
        }
    }
}
