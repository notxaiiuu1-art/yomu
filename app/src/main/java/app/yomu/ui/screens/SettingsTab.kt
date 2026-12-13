package app.yomu.ui.screens

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.yomu.BuildConfig
import app.yomu.Yomu
import app.yomu.core.Downloads
import app.yomu.core.Errors
import app.yomu.core.Images
import app.yomu.core.Pref
import app.yomu.core.ReaderMode
import app.yomu.core.ThemeMode
import app.yomu.core.Updates
import app.yomu.ui.LocalNavigator
import app.yomu.ui.NsfwChips
import app.yomu.ui.langName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LANGS = listOf("de", "en", "all", "ja", "ko", "zh", "es", "fr", "it", "pt-BR", "ru", "tr", "id", "vi")

private fun mb(bytes: Long) = if (bytes >= 1024L * 1024 * 1024) {
    "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
} else {
    "${bytes / (1024 * 1024)} MB"
}

@Composable
fun SettingsTab(scroll: androidx.compose.foundation.ScrollState = rememberScrollState()) {
    val prefs = Yomu.prefs
    val context = LocalContext.current
    val nav = LocalNavigator.current
    val scope = rememberCoroutineScope()
    Scaffold(topBar = { TopAppBar(title = { Text("Einstellungen") }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll),
        ) {
            // ---------------------------------------------------------------- reading
            Header("Lesen")
            val readerMode by prefs.readerMode.flow.collectAsState()
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("Standard-Lesemodus", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Wechselst du im Reader den Modus, merkt sich jeder Comic seinen eigenen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReaderMode.entries.forEach { mode ->
                        FilterChip(
                            selected = readerMode == mode,
                            onClick = { prefs.readerMode.set(mode) },
                            label = { Text(mode.label) },
                        )
                    }
                }
            }
            Toggle("Lautstärketasten blättern", prefs.volumeKeys)
            Toggle("Bildschirm beim Lesen anlassen", prefs.keepScreenOn)
            Toggle("Seitenzahl anzeigen", prefs.showPageNumber)
            Toggle("Tippzonen umkehren", prefs.invertTapZones)
            Toggle("Blätter-Animation (Würfel)", prefs.pageTurnAnimation)
            Toggle("Vibrieren beim Umblättern", prefs.hapticFeedback)
            Toggle("Kapitel am Ende als gelesen markieren", prefs.markReadOnFinish)
            IntSlider("Seiten vorladen", prefs.preloadPages, 2..15)
            IntSlider("Webtoon: Abstand zwischen Seiten", prefs.webtoonGapDp, 0..24, unit = " dp")
            IntSlider("Webtoon: Rand links/rechts", prefs.webtoonSidePadding, 0..48, unit = " dp")

            // ---------------------------------------------------------------- library & updates
            Header("Bibliothek & neue Kapitel")
            val interval by prefs.updateIntervalHours.flow.collectAsState()
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("Automatisch nach neuen Kapiteln suchen", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "Aus", 6 to "6 Std", 12 to "12 Std", 24 to "Täglich", 48 to "2 Tage").forEach { (h, label) ->
                        FilterChip(
                            selected = interval == h,
                            onClick = {
                                prefs.updateIntervalHours.set(h)
                                Updates.schedule(context)
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }
            Toggle("Nur über WLAN suchen", prefs.updateOnlyWifi) { Updates.schedule(context) }
            Toggle("Neue Kapitel automatisch herunterladen", prefs.autoDownloadNew)
            Toggle("Ungelesen-Zähler auf den Covern", prefs.showUnreadBadge)
            val running by Updates.running.collectAsState()
            val status by Updates.status.collectAsState()
            ListItem(
                headlineContent = { Text(if (running) "Suche läuft … ${status.orEmpty()}" else "Jetzt nach neuen Kapiteln suchen") },
                supportingContent = { Text("Prüft alle Comics in der Bibliothek") },
                modifier = Modifier.clickable(enabled = !running) {
                    // App scope: keeps running when you leave the settings.
                    Yomu.scope.launch(Dispatchers.Main) {
                        val found = Updates.checkAll(notify = true)
                        Toast.makeText(
                            context,
                            if (found == 0) "Keine neuen Kapitel" else "$found neue Kapitel gefunden",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                },
            )
            ListItem(
                headlineContent = { Text("Statistik") },
                supportingContent = { Text("Kapitel pro Tag, Serie, Lieblings-Comics") },
                modifier = Modifier.clickable { nav.push(StatsScreen()) },
            )
            ListItem(
                headlineContent = { Text("Verlauf") },
                supportingContent = { Text("Alles, was du gelesen hast") },
                modifier = Modifier.clickable { nav.push(HistoryScreen()) },
            )

            // ---------------------------------------------------------------- downloads
            Header("Downloads")
            ListItem(
                headlineContent = { Text("Downloads verwalten") },
                supportingContent = { Text("Heruntergeladene Kapitel und Warteschlange") },
                modifier = Modifier.clickable { nav.push(DownloadsScreen()) },
            )
            Toggle("Nur über WLAN herunterladen", prefs.downloadOnlyWifi)
            Toggle("Nach dem Lesen löschen", prefs.deleteAfterRead)
            IntSlider("Beim Lesen vorausladen (Kapitel, 0 = aus)", prefs.downloadAhead, 0..5)

            // ---------------------------------------------------------------- AI
            Header("KI-Vorlesen (Gemini)")
            AiSettingsSection()

            // ---------------------------------------------------------------- AniList
            Header("AniList")
            AniListSection()

            // ---------------------------------------------------------------- look
            Header("Aussehen")
            val theme by prefs.themeMode.flow.collectAsState()
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(ThemeMode.SYSTEM to "System", ThemeMode.DARK to "Dunkel", ThemeMode.LIGHT to "Hell").forEach { (m, l) ->
                    FilterChip(selected = theme == m, onClick = { prefs.themeMode.set(m) }, label = { Text(l) })
                }
            }
            Toggle("Echtes Schwarz (OLED)", prefs.amoledBlack)
            Toggle("Farben vom Hintergrundbild (Material You)", prefs.dynamicColor)
            Toggle("Immer 120 Hz (flüssiger, minimal mehr Akku)", prefs.force120Hz)
            Toggle("Farben vom Cover auf der Comic-Seite", prefs.coverColors)
            Toggle("Y-Animation beim Start", prefs.introAnimation)
            IntSlider("Spalten in der Bibliothek", prefs.gridColumns, 2..5)

            // ---------------------------------------------------------------- sources
            Header("Quellen")
            val langs by prefs.languages.flow.collectAsState()
            Text("Sprachen", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = 16.dp))
            FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LANGS.forEach { code ->
                    FilterChip(
                        selected = code in langs,
                        onClick = { prefs.languages.set(if (code in langs) langs - code else langs + code) },
                        label = { Text(langName(code)) },
                    )
                }
            }
            Text("18+ Inhalte", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp, top = 12.dp))
            NsfwChips(Modifier.padding(horizontal = 16.dp))
            Toggle(
                "Nur Uncensored",
                prefs.uncensoredOnly,
                subtitle = "Auf Autor-Seiten nur unzensierte Versionen zeigen (Autor auf einer Comic-Seite antippen)",
            )

            // ---------------------------------------------------------------- storage
            Header("Speicher")
            var cacheBytes by remember { mutableLongStateOf(-1L) }
            var downloadBytes by remember { mutableLongStateOf(-1L) }
            LaunchedEffect(Unit) {
                withContext(Dispatchers.IO) {
                    cacheBytes = Images.pageCacheBytes()
                    downloadBytes = Downloads.totalBytes()
                }
            }
            val cacheMb by prefs.pageCacheMb.flow.collectAsState()
            Column(Modifier.padding(horizontal = 16.dp)) {
                Text("Größe des Seiten-Caches", style = MaterialTheme.typography.bodyLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(250, 500, 1000, 2000, 4000).forEach { size ->
                        FilterChip(
                            selected = cacheMb == size,
                            onClick = {
                                prefs.pageCacheMb.set(size)
                                scope.launch(Dispatchers.IO) {
                                    Images.trimCaches()
                                    cacheBytes = Images.pageCacheBytes()
                                }
                            },
                            label = { Text(if (size >= 1000) "${size / 1000} GB" else "$size MB") },
                        )
                    }
                }
            }
            ListItem(
                headlineContent = { Text("Seiten-Cache leeren") },
                supportingContent = {
                    Text(if (cacheBytes < 0) "…" else "Belegt: ${mb(cacheBytes)} · Downloads: ${mb(downloadBytes.coerceAtLeast(0))}")
                },
                modifier = Modifier.clickable {
                    Images.clearPageCache()
                    cacheBytes = 0
                    Toast.makeText(context, "Cache geleert", Toast.LENGTH_SHORT).show()
                },
            )

            // ---------------------------------------------------------------- backup
            Header("Backup")
            val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            context.contentResolver.openOutputStream(uri)?.use { it.write(Yomu.library.exportJson().toByteArray()) }
                                ?: error("Datei kann nicht geschrieben werden")
                        }
                    }
                    Toast.makeText(
                        context,
                        result.fold({ "Backup gespeichert" }, { "Backup fehlgeschlagen: ${Errors.friendly(it)}" }),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri == null) return@rememberLauncherForActivityResult
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                                ?: error("Datei kann nicht gelesen werden")
                            Yomu.library.importJson(text)
                        }
                    }
                    Toast.makeText(
                        context,
                        result.fold(
                            { "Backup geladen: $it neue Comics (nichts wurde überschrieben)" },
                            { "Das ist kein gültiges Yomu-Backup" },
                        ),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
            ListItem(
                headlineContent = { Text("Backup speichern") },
                supportingContent = { Text("Bibliothek, Fortschritt, Hashtags, Kategorien als Datei") },
                modifier = Modifier.clickable {
                    exportLauncher.launch("yomu-backup-${java.time.LocalDate.now()}.json")
                },
            )
            ListItem(
                headlineContent = { Text("Backup laden") },
                supportingContent = { Text("Wird mit der jetzigen Bibliothek zusammengeführt") },
                modifier = Modifier.clickable { importLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
            )

            Header("App")
            val updateState by app.yomu.core.AppUpdate.state.collectAsState()
            ListItem(
                headlineContent = { Text("Nach Update suchen") },
                supportingContent = {
                    Text(if (updateState is app.yomu.core.AppUpdate.State.Checking) "Suche …" else "Neue Versionen direkt in der App installieren")
                },
                modifier = Modifier.clickable { scope.launch { app.yomu.core.AppUpdate.check() } },
            )
            Toggle("Beim Start nach Updates schauen", prefs.autoUpdateCheck)
            ListItem(
                headlineContent = { Text("Yomu ${BuildConfig.VERSION_NAME}") },
                supportingContent = { Text("Erweiterungen von Keiyoushi · für Pixel 8a optimiert") },
            )
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(start = 16.dp, top = 24.dp, bottom = 8.dp),
    )
}

@Composable
private fun Toggle(title: String, pref: Pref<Boolean>, subtitle: String? = null, onChange: (() -> Unit)? = null) {
    val value by pref.flow.collectAsState()
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = subtitle?.let { { Text(it) } },
        trailingContent = {
            Switch(checked = value, onCheckedChange = {
                pref.set(it)
                onChange?.invoke()
            })
        },
        modifier = Modifier.clickable {
            pref.set(!value)
            onChange?.invoke()
        },
    )
}

@Composable
private fun IntSlider(title: String, pref: Pref<Int>, range: IntRange, unit: String = "") {
    val value by pref.flow.collectAsState()
    Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        Text("$title: $value$unit", style = MaterialTheme.typography.bodyLarge)
        Slider(
            value = value.toFloat(),
            onValueChange = { pref.set(it.toInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first - 1).coerceAtLeast(0),
        )
    }
}

@Composable
private fun AniListSection() {
    val prefs = Yomu.prefs
    val context = LocalContext.current
    val clientId by prefs.anilistClientId.flow.collectAsState()
    val token by prefs.anilistToken.flow.collectAsState()
    val user by app.yomu.core.AniList.user.collectAsState()
    val message by app.yomu.core.AniList.message.collectAsState()
    LaunchedEffect(token) { if (token.isNotBlank() && user == null) app.yomu.core.AniList.refreshUser() }
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (token.isBlank()) {
            Text(
                "Gelesene Kapitel automatisch auf AniList eintragen. Einmalig: auf anilist.co/settings/developer " +
                    "einen Client anlegen, als Redirect URL  ${app.yomu.core.AniList.REDIRECT}  eintragen und die ID hier einfügen.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            androidx.compose.material3.OutlinedTextField(
                value = clientId,
                onValueChange = { prefs.anilistClientId.set(it.trim()) },
                label = { Text("Client-ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            androidx.compose.material3.Button(
                onClick = { app.yomu.core.AniList.login(context) },
                enabled = clientId.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Mit AniList verbinden") }
        } else {
            Text("Verbunden${user?.let { " als $it" } ?: ""}", style = MaterialTheme.typography.bodyLarge)
            androidx.compose.material3.OutlinedButton(
                onClick = { app.yomu.core.AniList.logout() },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Trennen") }
        }
        message?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
    if (token.isNotBlank()) Toggle("Fortschritt automatisch eintragen", prefs.anilistSync)
}
