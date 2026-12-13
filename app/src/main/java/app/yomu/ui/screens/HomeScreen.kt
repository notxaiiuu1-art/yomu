package app.yomu.ui.screens

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.remember
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.yomu.Yomu
import app.yomu.core.AuthorSearch
import app.yomu.core.Downloads
import app.yomu.core.LibrarySearch
import app.yomu.core.LibrarySort
import app.yomu.core.SavedManga
import app.yomu.ui.CoverImage
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.yomu.ui.LocalNavigator
import app.yomu.ui.MangaCard
import app.yomu.ui.Screen
import eu.kanade.tachiyomi.source.model.SManga

class HomeScreen : Screen() {

    private var tab by mutableIntStateOf(0)
    private val browse = BrowseTab()
    private val extensions = ExtensionsTab()
    // Scroll positions live here, so they survive opening a comic and switching tabs.
    private val libraryGrid = LazyGridState()
    private val settingsScroll = ScrollState(0)

    @Composable
    override fun Content() {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    val items = listOf(
                        "Bibliothek" to Icons.Filled.Favorite,
                        "Entdecken" to Icons.Filled.Search,
                        "Erweiterungen" to Icons.Filled.Build,
                        "Einstellungen" to Icons.Filled.Settings,
                    )
                    items.forEachIndexed { index, (label, icon) ->
                        NavigationBarItem(
                            selected = tab == index,
                            onClick = { tab = index },
                            icon = { Icon(icon, null) },
                            label = { Text(label, maxLines = 1) },
                        )
                    }
                }
            },
        ) { padding ->
            Box(Modifier.padding(padding)) {
                when (tab) {
                    0 -> LibraryTab(onBrowse = { tab = 1 }, gridState = libraryGrid)
                    1 -> browse.Content(scope)
                    2 -> extensions.Content(scope)
                    else -> SettingsTab(settingsScroll)
                }
            }
        }
    }
}

/** A comic from the reading history, newest first. */
private class RecentRead(
    val sourceId: Long,
    val url: String,
    val title: String,
    val thumbnail: String?,
    val chapterName: String?,
    val page: Int,
)

@Composable
private fun LibraryTab(onBrowse: () -> Unit, gridState: LazyGridState) {
    val nav = LocalNavigator.current
    val prefs = Yomu.prefs
    val favorites by Yomu.library.favorites.collectAsState()
    val progress by Yomu.library.progress.collectAsState()
    val categories by Yomu.library.categories.collectAsState()
    val installed by Yomu.extensions.installed.collectAsState()
    val columns by prefs.gridColumns.flow.collectAsState()
    val sort by prefs.librarySort.flow.collectAsState()
    val ascending by prefs.librarySortAscending.flow.collectAsState()
    val unreadOnly by prefs.libraryUnreadOnly.flow.collectAsState()
    val downloadedOnly by prefs.libraryDownloadedOnly.flow.collectAsState()
    val uncensoredOnly by prefs.uncensoredOnly.flow.collectAsState()
    val showUnread by prefs.showUnreadBadge.flow.collectAsState()
    val done by Downloads.done.collectAsState()
    var downloadedComics by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(done) {
        downloadedComics = withContext(Dispatchers.IO) {
            Downloads.comics().map { Yomu.library.key(it.sourceId, it.mangaUrl) }.toSet()
        }
    }
    var category by remember { mutableStateOf<String?>(null) }
    if (category != null && category !in categories) category = null
    var sortMenu by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SavedManga?>(null) }

    fun lastRead(m: SavedManga) = progress[Yomu.library.key(m.sourceId, m.url)]?.lastReadAt ?: 0L

    val shown = remember(favorites, progress, sort, ascending, unreadOnly, downloadedOnly, uncensoredOnly, category, downloadedComics) {
        val filtered = favorites.filter { m ->
            (category == null || category in m.categories) &&
                (!unreadOnly || Yomu.library.unreadCount(m) > 0) &&
                (!downloadedOnly || Yomu.library.key(m.sourceId, m.url) in downloadedComics) &&
                (!uncensoredOnly || AuthorSearch.isUncensored(m.title, m.genre, m.description))
        }
        val sorted = when (sort) {
            LibrarySort.LAST_READ -> filtered.sortedByDescending { maxOf(lastRead(it), it.addedAt) }
            LibrarySort.UNREAD -> filtered.sortedByDescending { Yomu.library.unreadCount(it) }
            LibrarySort.TITLE -> filtered.sortedBy { LibrarySearch.fold(it.title) }
            LibrarySort.ADDED -> filtered.sortedByDescending { it.addedAt }
            LibrarySort.UPDATED -> filtered.sortedByDescending { it.lastChapterAt }
        }
        if (ascending) sorted.reversed() else sorted
    }

    // Last read comics, saved or not. Older history entries only have a title if the comic is saved.
    val recent = remember(progress, favorites) {
        val byKey = favorites.associateBy { Yomu.library.key(it.sourceId, it.url) }
        progress.entries
            .filter { it.value.lastReadAt > 0 && it.value.lastChapterUrl != null }
            .sortedByDescending { it.value.lastReadAt }
            .mapNotNull { (key, p) ->
                val sourceId = key.substringBefore('|').toLongOrNull() ?: return@mapNotNull null
                val url = key.substringAfter('|')
                val saved = byKey[key]
                val title = p.title ?: saved?.title ?: return@mapNotNull null
                RecentRead(sourceId, url, title, p.thumbnail ?: saved?.thumbnail, p.lastChapterName, p.lastPage)
            }
            .take(20)
    }

    fun sourceOf(id: Long) = installed.firstNotNullOfOrNull { ext -> ext.sources.firstOrNull { it.id == id } }

    fun openComic(sourceId: Long, url: String, title: String, thumbnail: String?, resume: Boolean = false) {
        val manga = SManga.create().apply {
            this.url = url
            this.title = title
            thumbnail_url = thumbnail
        }
        nav.push(MangaScreen(sourceId, manga, resume = resume))
    }

    editing?.let { m -> CategoryDialog(m, categories) { editing = null } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Bibliothek") },
                actions = {
                    if (favorites.isNotEmpty()) {
                        IconButton(onClick = { nav.push(LibrarySearchScreen()) }) {
                            Icon(Icons.Filled.Search, "Bibliothek durchsuchen")
                        }
                        Box {
                            IconButton(onClick = { sortMenu = true }) { Icon(Icons.AutoMirrored.Filled.List, "Sortieren") }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                LibrarySort.entries.forEach { s ->
                                    DropdownMenuItem(
                                        text = { Text(s.label) },
                                        leadingIcon = { if (s == sort) Icon(Icons.Filled.Check, null) },
                                        onClick = {
                                            prefs.librarySort.set(s)
                                            sortMenu = false
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Umgekehrt") },
                                    leadingIcon = { if (ascending) Icon(Icons.Filled.Check, null) },
                                    onClick = { prefs.librarySortAscending.set(!ascending) },
                                )
                            }
                        }
                    }
                    IconButton(onClick = { nav.push(HistoryScreen()) }) { Icon(Icons.Filled.DateRange, "Verlauf") }
                },
            )
        },
    ) { padding ->
        if (favorites.isEmpty() && recent.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(padding).padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "Noch nichts gespeichert.\n\n1. Unter „Erweiterungen“ eine Quelle installieren\n2. Unter „Entdecken“ einen Manga suchen\n3. Mit ♥ zur Bibliothek hinzufügen",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Button(onClick = onBrowse) { Text("Manga entdecken") }
            }
            return@Scaffold
        }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(columns),
            contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(padding),
        ) {
            recent.firstOrNull()?.let { r ->
                item(key = "continue", span = { GridItemSpan(maxLineSpan) }) {
                    ContinueCard(r, sourceOf(r.sourceId)) { openComic(r.sourceId, r.url, r.title, r.thumbnail, resume = true) }
                }
            }
            if (recent.size > 1) {
                item(key = "recent", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Zuletzt gelesen", style = MaterialTheme.typography.titleMedium)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(recent.drop(1), key = { "${it.sourceId}|${it.url}" }) { r ->
                                Column(Modifier.width(112.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    // Tapping continues reading right where you stopped.
                                    MangaCard(title = r.title, cover = r.thumbnail, source = sourceOf(r.sourceId), badge = "▶", shared = false) {
                                        openComic(r.sourceId, r.url, r.title, r.thumbnail, resume = true)
                                    }
                                    Text(
                                        listOfNotNull(r.chapterName, "S. ${r.page + 1}").joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (favorites.isNotEmpty()) {
                item(key = "filters", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Gespeichert", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                FilterChip(
                                    selected = uncensoredOnly,
                                    onClick = { prefs.uncensoredOnly.set(!uncensoredOnly) },
                                    label = { Text("Nur Uncensored") },
                                )
                            }
                            item {
                                FilterChip(
                                    selected = unreadOnly,
                                    onClick = { prefs.libraryUnreadOnly.set(!unreadOnly) },
                                    label = { Text("Ungelesen") },
                                )
                            }
                            item {
                                FilterChip(
                                    selected = downloadedOnly,
                                    onClick = { prefs.libraryDownloadedOnly.set(!downloadedOnly) },
                                    label = { Text("Heruntergeladen") },
                                )
                            }
                        }
                        if (categories.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                item {
                                    FilterChip(selected = category == null, onClick = { category = null }, label = { Text("Alle") })
                                }
                                items(categories, key = { "cat-$it" }) { c ->
                                    FilterChip(
                                        selected = category == c,
                                        onClick = { category = if (category == c) null else c },
                                        label = { Text(c) },
                                    )
                                }
                            }
                        }
                        if (shown.isEmpty()) {
                            Text(
                                if (uncensoredOnly) "Kein Comic in der Bibliothek ist als „Uncensored“ markiert." else "Nichts passt zu den Filtern.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 16.dp),
                            )
                        }
                    }
                }
            }
            items(shown, key = { "${it.sourceId}|${it.url}" }) { saved ->
                val unread = if (showUnread) Yomu.library.unreadCount(saved) else 0
                MangaCard(
                    title = saved.title,
                    cover = saved.thumbnail,
                    source = sourceOf(saved.sourceId),
                    badge = if (unread > 0) "$unread" else null,
                    onLongClick = { editing = saved },
                    onClick = { openComic(saved.sourceId, saved.url, saved.title, saved.thumbnail) },
                )
            }
            if (favorites.isNotEmpty()) {
                item(key = "hint", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        "Lange drücken: Kategorien",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        }
    }
}

/** Big card for the comic read last: one tap and you're back on the page. */
@Composable
private fun ContinueCard(r: RecentRead, source: eu.kanade.tachiyomi.source.Source?, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            CoverImage(r.thumbnail, source, Modifier.width(64.dp).height(96.dp).clip(RoundedCornerShape(8.dp)))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Weiterlesen", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                Text(r.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    listOfNotNull(r.chapterName, "Seite ${r.page + 1}").joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                // How far through the whole comic (only known for saved comics).
                val saved = Yomu.library.favorite(r.sourceId, r.url)
                val total = saved?.totalChapters ?: 0
                if (total > 0) {
                    val read = (total - Yomu.library.unreadCount(saved!!)).coerceIn(0, total)
                    LinearProgressIndicator(
                        progress = { read.toFloat() / total },
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    )
                    Text(
                        "$read / $total Kapitel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Icon(Icons.Filled.PlayArrow, "Weiterlesen", tint = MaterialTheme.colorScheme.primary)
        }
    }
}

/** Put a comic into categories (folders), or make a new one. */
@Composable
private fun CategoryDialog(m: SavedManga, categories: List<String>, onDismiss: () -> Unit) {
    var chosen by remember { mutableStateOf(m.categories) }
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Kategorien") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(m.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                categories.forEach { c ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = c in chosen, onCheckedChange = { chosen = if (it) chosen + c else chosen - c })
                        Text(c, modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            Yomu.library.deleteCategory(c)
                            chosen = chosen - c
                        }) { Icon(Icons.Filled.Delete, "Kategorie löschen") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("Neue Kategorie") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = {
                        val n = newName.trim()
                        if (n.isNotEmpty()) {
                            Yomu.library.addCategory(n)
                            chosen = chosen + n
                            newName = ""
                        }
                    }) { Icon(Icons.Filled.Add, "Hinzufügen") }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val n = newName.trim()
                val final = if (n.isNotEmpty()) {
                    Yomu.library.addCategory(n)
                    chosen + n
                } else {
                    chosen
                }
                Yomu.library.setCategories(m.sourceId, m.url, final)
                onDismiss()
            }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
