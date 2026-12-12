package app.yomu.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.yomu.Yomu
import app.yomu.core.Downloads
import app.yomu.ui.CoverImage
import app.yomu.ui.LocalNavigator
import app.yomu.ui.Screen
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The download queue and every comic that has chapters on the phone. */
class DownloadsScreen : Screen() {

    private var comics by mutableStateOf<List<Downloads.ComicInfo>>(emptyList())
    private var confirmDelete by mutableStateOf<Downloads.ComicInfo?>(null)

    @Composable
    override fun Content() {
        val nav = LocalNavigator.current
        val queue by Downloads.queue.collectAsState()
        val progress by Downloads.progress.collectAsState()
        val done by Downloads.done.collectAsState()
        val error by Downloads.error.collectAsState()

        LaunchedEffect(done) { comics = withContext(Dispatchers.IO) { Downloads.comics() } }

        confirmDelete?.let { c ->
            AlertDialog(
                onDismissRequest = { confirmDelete = null },
                title = { Text("Downloads löschen?") },
                text = { Text("Alle heruntergeladenen Kapitel von „${c.title}“ werden vom Handy gelöscht.") },
                confirmButton = {
                    TextButton(onClick = {
                        Downloads.deleteComic(c.sourceId, c.mangaUrl)
                        confirmDelete = null
                    }) { Text("Löschen") }
                },
                dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Abbrechen") } },
            )
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Downloads") },
                    navigationIcon = {
                        IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                    },
                    actions = {
                        if (queue.isNotEmpty()) TextButton(onClick = Downloads::cancelAll) { Text("Alle abbrechen") }
                    },
                )
            },
        ) { padding ->
            if (queue.isEmpty() && comics.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                    Text("Noch nichts heruntergeladen.\nAuf einer Comic-Seite kannst du Kapitel zum Offline-Lesen speichern.")
                }
                return@Scaffold
            }
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                if (error != null) {
                    item {
                        Text(
                            error!!,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }
                if (queue.isNotEmpty()) {
                    item { Section("Warteschlange (${queue.size})") }
                    items(queue, key = { "q" + it.id }) { task ->
                        ListItem(
                            headlineContent = { Text(task.mangaTitle, maxLines = 1) },
                            supportingContent = {
                                Column {
                                    Text(task.chapterName, maxLines = 1)
                                    val p = progress[task.id]
                                    if (p != null) {
                                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                                    }
                                }
                            },
                            trailingContent = {
                                IconButton(onClick = { Downloads.cancel(task) }) { Icon(Icons.Filled.Close, "Abbrechen") }
                            },
                        )
                    }
                }
                if (comics.isNotEmpty()) {
                    item { Section("Auf dem Handy") }
                    items(comics, key = { "c${it.sourceId}|${it.mangaUrl}" }) { c ->
                        ListItem(
                            leadingContent = {
                                CoverImage(
                                    c.thumbnail,
                                    Yomu.extensions.source(c.sourceId),
                                    Modifier.width(44.dp).height(64.dp).clip(RoundedCornerShape(6.dp)),
                                )
                            },
                            headlineContent = { Text(c.title, maxLines = 1) },
                            supportingContent = { Text("Heruntergeladen") },
                            trailingContent = {
                                IconButton(onClick = { confirmDelete = c }) { Icon(Icons.Filled.Delete, "Löschen") }
                            },
                            modifier = Modifier.clickable {
                                val manga = SManga.create().apply {
                                    url = c.mangaUrl
                                    title = c.title
                                    thumbnail_url = c.thumbnail
                                }
                                nav.push(MangaScreen(c.sourceId, manga))
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun Section(text: String) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
        )
    }
}
