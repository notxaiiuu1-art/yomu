package app.yomu.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yomu.Yomu
import app.yomu.ui.LocalNavigator
import app.yomu.ui.Screen
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/** Reading statistics: chapters per day, streak, favourite comics. */
class StatsScreen : Screen() {

    @Composable
    override fun Content() {
        val nav = LocalNavigator.current
        val log by Yomu.library.readLog.collectAsState()
        val progress by Yomu.library.progress.collectAsState()
        val favorites by Yomu.library.favorites.collectAsState()

        val today = LocalDate.now()
        val last14 = remember(log) { (13 downTo 0).map { today.minusDays(it.toLong()) }.map { it to (log[it.toString()] ?: 0) } }
        val week = last14.takeLast(7).sumOf { it.second }
        val month = remember(log) { (0 until 30).sumOf { log[today.minusDays(it.toLong()).toString()] ?: 0 } }
        val streak = remember(log) {
            // Today may still be empty without breaking the streak.
            var day = if ((log[today.toString()] ?: 0) > 0) today else today.minusDays(1)
            var n = 0
            while ((log[day.toString()] ?: 0) > 0) {
                n++
                day = day.minusDays(1)
            }
            n
        }
        val best = remember(log) { log.maxByOrNull { it.value } }
        val totalRead = progress.values.sumOf { it.read.size }
        val started = progress.values.count { it.read.isNotEmpty() || it.lastChapterUrl != null }
        val titles = remember(favorites) { favorites.associate { Yomu.library.key(it.sourceId, it.url) to it.title } }
        val top = remember(progress) {
            progress.entries
                .filter { it.value.read.isNotEmpty() }
                .sortedByDescending { it.value.read.size }
                .take(5)
                .mapNotNull { (k, p) -> (p.title ?: titles[k])?.let { it to p.read.size } }
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("Statistik") },
                    navigationIcon = {
                        IconButton(onClick = { nav.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") }
                    },
                )
            },
        ) { padding ->
            Column(
                Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Tile("🔥 $streak", if (streak == 1) "Tag am Stück" else "Tage am Stück", Modifier.weight(1f))
                    Tile("$week", "Kapitel diese Woche", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Tile("$month", "Kapitel in 30 Tagen", Modifier.weight(1f))
                    Tile("$totalRead", "Kapitel insgesamt", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Tile("$started", "Comics angefangen", Modifier.weight(1f))
                    Tile("${favorites.size}", "in der Bibliothek", Modifier.weight(1f))
                }

                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Letzte 14 Tage", style = MaterialTheme.typography.titleMedium)
                        val max = (last14.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
                        Row(
                            Modifier.fillMaxWidth().height(140.dp).padding(top = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            last14.forEach { (day, n) ->
                                Column(
                                    Modifier.weight(1f).fillMaxHeight(),
                                    verticalArrangement = Arrangement.Bottom,
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    if (n > 0) Text("$n", style = MaterialTheme.typography.labelSmall)
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .height((96f * n / max).dp.coerceAtLeast(3.dp))
                                            .background(
                                                if (n > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                                RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp),
                                            ),
                                    )
                                    Text(
                                        day.dayOfWeek.getDisplayName(TextStyle.NARROW, Locale.GERMAN),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (day == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        best?.takeIf { it.value > 0 }?.let {
                            Text(
                                "Rekord: ${it.value} Kapitel am ${LocalDate.parse(it.key).let { d -> "${d.dayOfMonth}.${d.monthValue}.${d.year}" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp),
                            )
                        }
                    }
                }

                if (top.isNotEmpty()) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Am meisten gelesen", style = MaterialTheme.typography.titleMedium)
                            top.forEachIndexed { i, (title, n) ->
                                Row {
                                    Text("${i + 1}.", modifier = Modifier.padding(end = 8.dp), fontWeight = FontWeight.Bold)
                                    Text(title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("$n Kap.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                Text(
                    "Gezählt wird jedes Kapitel, das du bis zum Ende liest (ab diesem Update).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    @Composable
    private fun Tile(value: String, label: String, modifier: Modifier = Modifier) {
        Card(modifier) {
            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
