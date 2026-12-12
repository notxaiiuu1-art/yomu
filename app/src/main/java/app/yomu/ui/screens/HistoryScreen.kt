package app.yomu.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.yomu.Yomu
import app.yomu.ui.CoverImage
import app.yomu.ui.LocalNavigator
import app.yomu.ui.Screen
import eu.kanade.tachiyomi.source.model.SManga
import java.text.DateFormat
import java.util.Date

/** Everything read, newest first, without a limit. Single entries can be removed. */
class HistoryScreen : Screen() {

    private val listState = LazyListState()
    private var confirmClear by mutableStateOf(false)

    private class Entry(val key: String, val sourceId: Long, val url: String, val title: String, val thumbnail: String?, val chapter: String?, val page: Int, val at: Long)

    @Composable
    override fun Content() {
        val nav = LocalNavigator.current
        val progress by Yomu.library.progress.collectAsState()
        val favorites by Yomu.library.favorites.collectAsState()
        val entries = remember(progress, favorites) {
            val byKey = favorites.associateBy { Yomu.library.key(it.sourceId, it.url) }
            progress.entries
                .filter { it.value.lastReadAt > 0 }
                .sortedByDescending { it.value.lastReadAt }
                .mapNotNull { (key, p) ->
                    val sourceId = key.substringBefore('|').toLongOrNull() ?: return@mapNotNull null
                    val saved = byKey[key]
                    val title = p.title ?: saved?.title ?: return@mapNotNull null
                    Entry(key, sourceId, key.substringAfter('|'), title, p.thumbnail ?: saved?.thumbnail, p.lastChapterName, p.lastPage, p.lastReadAt)
                }
        }
        val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text("Verlauf leeren?") },
                text = { Text("Gelesene Kapitel bleiben markiert, nur die Liste wird geleert.") },
                confirmButton = {
                    TextButton(onClick = {
                        Yomu.library.clearHistory()
                        confirmClear = false
                    }) { Text("Leeren") }
                },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Abbrechen") } },
            )
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Verlauf") },
                    navigationIcon = {
                        IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                    },
                    actions = {
                        if (entries.isNotEmpty()) {
                            IconButton(onClick = { confirmClear = true }) { Icon(Icons.Filled.Delete, "Verlauf leeren") }
                        }
                    },
                )
            },
        ) { padding ->
            if (entries.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    Text("Noch nichts gelesen.")
                }
                return@Scaffold
            }
            LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState) {
                items(entries, key = { it.key }) { e ->
                    ListItem(
                        leadingContent = {
                            CoverImage(
                                e.thumbnail,
                                Yomu.extensions.source(e.sourceId),
                                Modifier.width(44.dp).height(64.dp).clip(RoundedCornerShape(6.dp)),
                            )
                        },
                        headlineContent = { Text(e.title, maxLines = 1) },
                        supportingContent = {
                            Text(
                                listOfNotNull(e.chapter, "S. ${e.page + 1}", format.format(Date(e.at))).joinToString(" · "),
                                maxLines = 2,
                            )
                        },
                        trailingContent = {
                            IconButton(onClick = { Yomu.library.removeFromHistory(e.key) }) {
                                Icon(Icons.Filled.Close, "Aus dem Verlauf entfernen")
                            }
                        },
                        modifier = Modifier.clickable {
                            val manga = SManga.create().apply {
                                url = e.url
                                title = e.title
                                thumbnail_url = e.thumbnail
                            }
                            nav.push(MangaScreen(e.sourceId, manga, resume = true))
                        },
                    )
                }
            }
        }
    }
}
