package app.yomu.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.yomu.Yomu
import app.yomu.core.AuthorSearch
import app.yomu.ui.LocalNavigator
import app.yomu.ui.MangaCard
import app.yomu.ui.Screen
import app.yomu.ui.langName
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Every work of one author on every installed source (in the chosen languages). The same comic
 * found on several sources is shown once; a censored and an uncensored version stay apart.
 */
class AuthorScreen(private val author: String) : Screen() {

    private class Hit(val source: CatalogueSource, val manga: SManga)

    private val found = mutableStateListOf<AuthorSearch.Found<Hit>>()
    private var sourcesDone by mutableIntStateOf(0)
    private var sourcesTotal by mutableIntStateOf(0)
    private var chooser by mutableStateOf<AuthorSearch.Group<Hit>?>(null)
    private val gridState = LazyGridState()

    init {
        search()
    }

    private fun search() {
        val languages = Yomu.prefs.languages.get()
        val sources = Yomu.extensions.allSources()
            .filter { languages.isEmpty() || it.lang in languages }
        sourcesTotal = sources.size
        val limit = Semaphore(5)
        // Checking an author needs the comic's details; keep that from flooding the sites.
        val detailLimit = Semaphore(6)
        sources.forEach { source ->
            scope.launch {
                try {
                    limit.withPermit {
                        withContext(Dispatchers.IO) { searchSource(source, detailLimit) }
                    }
                } catch (e: Throwable) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // A source failing (offline, blocked) just contributes nothing.
                } finally {
                    sourcesDone++
                }
            }
        }
    }

    private suspend fun searchSource(source: CatalogueSource, detailLimit: Semaphore) {
        val filters = source.getFilterList()
        // Best case: the source has an author field, so its results are by this author.
        val authorField = filters.flatMap { f -> if (f is Filter.Group<*>) f.state.filterIsInstance<Filter<*>>() else listOf(f) }
            .filterIsInstance<Filter.Text>()
            .firstOrNull { f ->
                val n = app.yomu.core.LibrarySearch.fold(f.name)
                listOf("author", "autor", "artist", "künstler", "kunstler").any { it in n }
            }
        val trusted: Boolean
        val results = if (authorField != null) {
            authorField.state = author
            trusted = true
            source.getSearchManga(1, "", filters).mangas
        } else {
            trusted = false
            source.getSearchManga(1, author, source.getFilterList()).mangas
        }
        coroutineScope {
            results.take(if (trusted) 40 else 12).map { manga ->
                async {
                    // Results usually lack the author; load the details to check (and to spot "uncensored").
                    val details = if (manga.author.isNullOrBlank() || !trusted) {
                        detailLimit.withPermit {
                            runCatching {
                                source.getMangaUpdate(manga, emptyList(), fetchDetails = true, fetchChapters = false).manga
                            }.getOrNull()
                        }
                    } else {
                        null
                    }
                    val m = details?.also {
                        if (it.url.isBlank()) it.url = manga.url
                        if (it.title.isBlank()) it.title = manga.title
                        if (it.thumbnail_url.isNullOrBlank()) it.thumbnail_url = manga.thumbnail_url
                    } ?: manga
                    val byAuthor = AuthorSearch.authorMatches(m.author, author) || AuthorSearch.authorMatches(m.artist, author)
                    if (byAuthor || (trusted && m.author.isNullOrBlank() && m.artist.isNullOrBlank())) {
                        val uncensored = AuthorSearch.isUncensored(m.title, m.genre, m.description?.take(400), source.name)
                        withContext(Dispatchers.Main) { found += AuthorSearch.Found(Hit(source, m), m.title, uncensored) }
                    }
                }
            }.awaitAll()
        }
    }

    private fun open(nav: app.yomu.ui.Navigator, hit: Hit) {
        nav.push(MangaScreen(hit.source.id, hit.manga))
    }

    @Composable
    override fun Content() {
        val nav = LocalNavigator.current
        val onlyUncensored by Yomu.prefs.uncensoredOnly.flow.collectAsState()
        val columns by Yomu.prefs.gridColumns.flow.collectAsState()
        val groups = remember(found.size, onlyUncensored) {
            AuthorSearch.group(found.toList())
                .filter { !onlyUncensored || it.uncensored }
                .sortedBy { app.yomu.core.LibrarySearch.fold(it.title) }
        }

        chooser?.let { group ->
            AlertDialog(
                onDismissRequest = { chooser = null },
                title = { Text(group.title) },
                text = {
                    Column {
                        Text("Auf ${group.copies.size} Seiten gefunden – wo lesen?", style = MaterialTheme.typography.bodyMedium)
                        group.copies.forEach { hit ->
                            ListItem(
                                headlineContent = { Text(hit.source.name) },
                                supportingContent = { Text(langName(hit.source.lang)) },
                                modifier = Modifier.clickable { chooser = null; open(nav, hit) },
                            )
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { chooser = null }) { Text("Abbrechen") } },
            )
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(author) },
                    navigationIcon = {
                        IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Nur Uncensored", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Switch(checked = onlyUncensored, onCheckedChange = { Yomu.prefs.uncensoredOnly.set(it) })
                }
                if (sourcesDone < sourcesTotal) {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                        Text(
                            "Durchsuche Quellen: $sourcesDone / $sourcesTotal",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        LinearProgressIndicator(
                            progress = { if (sourcesTotal == 0) 0f else sourcesDone.toFloat() / sourcesTotal },
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                }
                if (groups.isEmpty()) {
                    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                        Text(
                            when {
                                sourcesTotal == 0 -> "Keine Quellen installiert."
                                sourcesDone < sourcesTotal -> "Suche läuft …"
                                onlyUncensored && found.isNotEmpty() ->
                                    "${found.size} Werke gefunden, aber keins ist als „Uncensored“ markiert."
                                else -> "Keine Werke von $author gefunden."
                            },
                            textAlign = TextAlign.Center,
                        )
                    }
                } else LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(columns),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            "${groups.size} Werke",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(groups, key = { it.key }) { group ->
                        val first = group.copies.first()
                        val badge = listOfNotNull(
                            "Uncensored".takeIf { group.uncensored },
                            "${group.copies.size} Seiten".takeIf { group.copies.size > 1 },
                        ).joinToString(" · ").ifEmpty { null }
                        MangaCard(group.title, first.manga.thumbnail_url, first.source, badge = badge) {
                            if (group.copies.size == 1) open(nav, first) else chooser = group
                        }
                    }
                }
            }
        }
    }
}
