package app.yomu.ui.screens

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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.yomu.Yomu
import app.yomu.core.SourceHashtags
import eu.kanade.tachiyomi.source.model.FilterList
import app.yomu.core.Domains
import app.yomu.ui.ErrorBox
import app.yomu.ui.FilterSheet
import app.yomu.ui.LocalNavigator
import app.yomu.ui.MangaCard
import app.yomu.ui.Screen
import app.yomu.ui.WebViewActivity
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private enum class Listing { POPULAR, LATEST, SEARCH }

class SourceScreen(private val sourceId: Long) : Screen() {

    private val source: CatalogueSource? = Yomu.extensions.source(sourceId)

    private var listing by mutableStateOf(Listing.POPULAR)
    private var query by mutableStateOf("")
    private val items = mutableStateListOf<SManga>()
    private var page = 0
    private var hasNext by mutableStateOf(true)
    private var loading by mutableStateOf(false)
    private var error by mutableStateOf<String?>(null)
    private var job: Job? = null
    private var showAddressDialog by mutableStateOf(false)
    /** The current search with its hashtags turned into the source's genre filters. */
    private var search: SourceHashtags.Prepared? = null
    private var searchNote by mutableStateOf<String?>(null)
    /** Lives with the screen, so coming back from a comic keeps the scroll position. */
    private var gridState by mutableStateOf(LazyGridState())
    /** The source's filters as set in the filter sheet; null = untouched. */
    private var userFilters: FilterList? = null
    private var filterSheet by mutableStateOf(false)
    private var filtersActive by mutableStateOf(false)

    private fun filtersForEditing(): FilterList =
        userFilters ?: runCatching { source?.getFilterList() }.getOrNull()?.also { userFilters = it } ?: FilterList()

    init {
        Yomu.prefs.lastUsedSource.set(sourceId)
        loadMore()
    }

    private fun reset(newListing: Listing) {
        job?.cancel()
        listing = newListing
        val src = source
        search = if (newListing == Listing.SEARCH && src != null) {
            val base = if (filtersActive) userFilters else null
            SourceHashtags.prepare(query, base ?: runCatching { src.getFilterList() }.getOrElse { FilterList() })
        } else {
            null
        }
        searchNote = search?.note()
        items.clear()
        gridState = LazyGridState() // new list starts at the top
        page = 0
        hasNext = true
        error = null
        loading = false
        loadMore()
    }

    private fun loadMore() {
        val src = source ?: return
        if (loading || !hasNext) return
        loading = true
        error = null
        job = scope.launch {
            try {
                val next = page + 1
                val result = when (listing) {
                    Listing.POPULAR -> src.getPopularManga(next)
                    Listing.LATEST -> src.getLatestUpdates(next)
                    Listing.SEARCH -> {
                        val s = search ?: SourceHashtags.prepare(query, src.getFilterList()).also { search = it }
                        src.getSearchManga(next, s.text, s.filters)
                    }
                }
                val known = items.map { it.url }.toHashSet()
                items.addAll(result.mangas.filter { known.add(it.url) })
                page = next
                hasNext = result.hasNextPage && result.mangas.isNotEmpty()
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                error = app.yomu.core.Errors.friendly(e)
            } finally {
                loading = false
            }
        }
    }

    @Composable
    override fun Content() {
        val nav = LocalNavigator.current
        val context = LocalContext.current
        val columns by Yomu.prefs.gridColumns.flow.collectAsState()
        val uncensoredOnly by Yomu.prefs.uncensoredOnly.flow.collectAsState()
        val src = source

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(src?.name ?: "Quelle fehlt") },
                    navigationIcon = {
                        IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                    },
                    actions = {
                        if (src is HttpSource) {
                            TextButton(onClick = { showAddressDialog = true }) { Text("Adresse") }
                            TextButton(onClick = {
                                context.startActivity(WebViewActivity.intent(context, Domains.rewrite(src.baseUrl)))
                            }) { Text("Web") }
                        }
                    },
                )
            },
        ) { padding ->
            if (src == null) {
                ErrorBox("Diese Quelle ist nicht installiert.", modifier = Modifier.padding(padding))
                return@Scaffold
            }
            if (showAddressDialog && src is HttpSource) {
                AddressDialog(src.baseUrl) { changed ->
                    showAddressDialog = false
                    if (changed) reset(listing)
                }
            }
            if (filterSheet) {
                FilterSheet(
                    filters = filtersForEditing(),
                    onApply = {
                        filterSheet = false
                        filtersActive = true
                        reset(Listing.SEARCH)
                    },
                    onReset = {
                        userFilters = runCatching { src.getFilterList() }.getOrNull()
                        filterSheet = false
                        filtersActive = false
                        reset(if (query.isNotBlank()) Listing.SEARCH else Listing.POPULAR)
                    },
                    onDismiss = { filterSheet = false },
                )
            }
            Column(Modifier.fillMaxSize().padding(padding)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("In ${src.name} suchen … oder #Genre") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { if (query.isNotBlank() || filtersActive) reset(Listing.SEARCH) }),
                    trailingIcon = {
                        TextButton(onClick = { filterSheet = true }) {
                            Text(if (filtersActive) "Filter ●" else "Filter")
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
                if (listing == Listing.SEARCH) {
                    searchNote?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                        )
                    }
                }
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = listing == Listing.POPULAR,
                        onClick = { reset(Listing.POPULAR) },
                        label = { Text("Beliebt") },
                    )
                    if (src.supportsLatest) {
                        FilterChip(
                            selected = listing == Listing.LATEST,
                            onClick = { reset(Listing.LATEST) },
                            label = { Text("Neu") },
                        )
                    }
                    FilterChip(
                        selected = uncensoredOnly,
                        onClick = { Yomu.prefs.uncensoredOnly.set(!uncensoredOnly) },
                        label = { Text("Nur Uncensored") },
                    )
                }
                // Lists only have titles (sometimes genres), so this goes by what they say.
                val visible = if (uncensoredOnly) {
                    items.filter { app.yomu.core.AuthorSearch.isUncensored(it.title, it.genre) }
                } else {
                    items
                }

                if (items.isEmpty() && error != null) {
                    ErrorBox(
                        error!!,
                        onRetry = { hasNext = true; loadMore() },
                        webUrl = (src as? HttpSource)?.baseUrl?.let(Domains::rewrite),
                    )
                    return@Column
                }
                if (items.isEmpty() && loading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    return@Column
                }

                val gridState = gridState
                val nearEnd by remember(gridState) {
                    derivedStateOf {
                        val last = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
                        last >= gridState.layoutInfo.totalItemsCount - 6
                    }
                }
                // With the uncensored filter few results stay visible; don't page through the whole site on its own.
                LaunchedEffect(nearEnd, items.size) { if (nearEnd && (!uncensoredOnly || page < 6)) loadMore() }

                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Fixed(columns),
                    contentPadding = PaddingValues(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (uncensoredOnly && visible.isEmpty() && !loading) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                "Unter den ${items.size} geladenen Comics ist keiner als „Uncensored“ markiert.",
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                    itemsIndexed(visible, key = { _, m -> m.url }) { _, manga ->
                        MangaCard(
                            title = manga.title,
                            cover = manga.thumbnail_url,
                            source = src,
                            badge = if (Yomu.library.isFavorite(sourceId, manga.url)) "♥" else null,
                            onClick = { nav.push(MangaScreen(sourceId, manga)) },
                        )
                    }
                    if (uncensoredOnly && hasNext && !loading && error == null && page >= 6) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                TextButton(onClick = { loadMore() }) { Text("Weiter suchen") }
                            }
                        }
                    }
                    if (loading || error != null) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                if (loading) CircularProgressIndicator() else TextButton(onClick = { loadMore() }) {
                                    Text("Fehler – nochmal laden")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Lets the user point a source at a new domain when its site has moved. */
@Composable
private fun AddressDialog(originalBaseUrl: String, onDone: (changed: Boolean) -> Unit) {
    val current = Domains.overrideFor(originalBaseUrl)
    var text by remember { mutableStateOf(current ?: "") }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onDone(false) },
        title = { Text("Adresse der Quelle") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Original: $originalBaseUrl")
                Text("Ist die Seite umgezogen? Trag hier die neue Adresse ein, z. B. neueseite.net. Leer lassen = Original benutzen.")
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    placeholder = { Text("neue-adresse.com") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                Domains.set(originalBaseUrl, text)
                onDone(true)
            }) { Text("Speichern") }
        },
        dismissButton = {
            TextButton(onClick = {
                Domains.set(originalBaseUrl, null)
                onDone(true)
            }) { Text("Zurücksetzen") }
        },
    )
}
