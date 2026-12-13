package app.yomu.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yomu.Yomu
import app.yomu.ai.Gemini
import app.yomu.ai.PageScript
import app.yomu.ai.Speaker
import app.yomu.ai.SpokenLine
import app.yomu.ai.VoiceCasting
import app.yomu.core.Downloads
import app.yomu.core.Errors
import app.yomu.core.Images
import app.yomu.core.Panels
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import app.yomu.core.ReaderMode
import app.yomu.ui.LocalNavigator
import app.yomu.ui.MainActivity
import app.yomu.ui.Screen
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ReaderScreen(
    private val source: HttpSource,
    private val manga: SManga,
    private val chapters: List<SChapter>,
    startIndex: Int,
    private val startPage: Int,
) : Screen() {

    override val immersive = true

    private var index by mutableIntStateOf(startIndex)
    private var pages by mutableStateOf<List<Page>>(emptyList())
    private var loading by mutableStateOf(true)
    private var error by mutableStateOf<String?>(null)
    private var menu by mutableStateOf(false)
    // Each comic remembers its own reading mode; new comics start with the default.
    private var mode by mutableStateOf(Yomu.library.readerModeOf(source.id, manga.url) ?: Yomu.prefs.readerMode.get())
    private var autoScrolling by mutableStateOf(false)
    /** Paged modes: zoom from panel to panel instead of showing whole pages. */
    private var panelMode by mutableStateOf(false)
    /** Chapters already reported to AniList in this session. */
    private val synced = HashSet<String>()

    private fun reportFinished(ch: SChapter) {
        if (!synced.add(ch.url)) return
        val readCount = Yomu.library.progressOf(source.id, manga.url).read.size
        app.yomu.core.AniList.chapterRead(source.id, manga.url, manga.title, ch.chapter_number, readCount)
    }

    /** Going back a page in panel mode starts at that page's last panel. */
    private var enterAtEnd = false
    private var current by mutableIntStateOf(0)
    private var initialPage = startPage
    private var preloadJob: Job? = null
    private var reloadKey by mutableIntStateOf(0)

    // AI read-aloud
    private var aiOn by mutableStateOf(false)
    private var aiStatus by mutableStateOf<String?>(null)
    private var caption by mutableStateOf<SpokenLine?>(null)
    private var aiJob: Job? = null
    private val scripts = HashMap<String, Deferred<PageScript>>()

    /** Where read-aloud wants the reader to be: a page, and optionally a spot on it (0 = top, 1 = bottom). */
    private data class ScrollCommand(val chapterIndex: Int, val pageIndex: Int, val y: Float = -1f)

    private val pageCommands = MutableSharedFlow<ScrollCommand>(extraBufferCapacity = 8)

    /** Key for this comic's voice casting. */
    private val castKey = Yomu.library.key(source.id, manga.url)
    private var castDialog by mutableStateOf(false)
    private var castNames by mutableStateOf<List<String>>(emptyList())
    private var castWaiter: CompletableDeferred<Unit>? = null
    private var castAsked = false

    private val isWebtoon get() = mode == ReaderMode.WEBTOON || mode == ReaderMode.AUTO

    private val chapter get() = chapters[index]

    // Webtoon mode reads chapters as one endless strip: the next chapter is appended below.
    private class StripPage(val chapterIndex: Int, val pageIndex: Int, val page: Page)
    private val strip = mutableStateListOf<StripPage>()
    private val chapterPages = HashMap<Int, List<Page>>()
    private var appending by mutableStateOf(false)
    private var appendError by mutableStateOf<String?>(null)

    init {
        load()
    }

    /** Downloaded chapters are read from the phone; everything else from the site. */
    private suspend fun pageList(ch: SChapter): List<Page> =
        Downloads.localPages(source.id, manga.url, ch.url) ?: source.getPageList(ch)

    /** After leaving a chapter: optionally delete its download if it was read. */
    private fun leftChapter(i: Int) {
        if (!Yomu.prefs.deleteAfterRead.get() || i !in chapters.indices) return
        val ch = chapters[i]
        if (ch.url in Yomu.library.progressOf(source.id, manga.url).read && Downloads.isDownloaded(source.id, ch.url)) {
            Downloads.delete(source.id, manga.url, listOf(ch.url))
        }
    }

    /** "Download ahead" setting: while reading, keep the next few chapters on the phone. */
    private fun downloadAhead() {
        val n = Yomu.prefs.downloadAhead.get()
        if (n <= 0) return
        val next = chapters.drop(index + 1).take(n)
        if (next.isNotEmpty()) Downloads.enqueue(source, manga.url, manga.title, manga.thumbnail_url, next)
    }

    private fun load() {
        loading = true
        error = null
        pages = emptyList()
        val ch = chapter
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { pageList(ch) }
                check(list.isNotEmpty()) { "Dieses Kapitel hat keine Seiten" }
                pages = list
                current = initialPage.coerceIn(0, list.lastIndex)
                chapterPages.clear()
                chapterPages[index] = list
                strip.clear()
                strip.addAll(list.mapIndexed { i, page -> StripPage(index, i, page) })
                appendError = null
                if (mode == ReaderMode.AUTO) mode = guessMode(ch, list)
                preload(current)
                downloadAhead()
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                error = Errors.friendly(e)
            } finally {
                loading = false
            }
        }
    }

    /** Long-strip comics (manhwa / webtoons) read best vertically; everything else as pages. */
    private suspend fun guessMode(ch: SChapter, list: List<Page>): ReaderMode {
        val genre = manga.genre.orEmpty().lowercase()
        if (listOf("manhwa", "webtoon", "manhua", "long strip").any { it in genre }) return ReaderMode.WEBTOON
        val probe = runCatching { Images.pageFile(source, ch.url, list.first()) }.getOrNull()
            ?: return ReaderMode.PAGED_RTL
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(probe.absolutePath, opts)
        return if (opts.outWidth > 0 && opts.outHeight.toFloat() / opts.outWidth > 2.2f) ReaderMode.WEBTOON else ReaderMode.PAGED_RTL
    }

    private fun preload(from: Int) {
        preloadJob?.cancel()
        val list = pages
        // Taken now: the reader may move to the next chapter while this runs, and these pages
        // must still be stored under the chapter they belong to.
        val chapterUrl = chapter.url
        val ahead = Yomu.prefs.preloadPages.get()
        preloadJob = scope.launch {
            for (i in from..minOf(from + ahead, list.lastIndex)) {
                runCatching { Images.pageFile(source, chapterUrl, list[i]) }
            }
        }
    }

    /** Loads the chapter after the last one in the strip and appends its pages. */
    private fun appendNext() {
        val last = strip.lastOrNull()?.chapterIndex ?: return
        val next = last + 1
        if (appending || next > chapters.lastIndex || chapterPages.containsKey(next)) return
        appending = true
        appendError = null
        scope.launch {
            try {
                val nextChapter = chapters[next]
                val list = withContext(Dispatchers.IO) { pageList(nextChapter) }
                if (list.isNotEmpty()) {
                    chapterPages[next] = list
                    strip.addAll(list.mapIndexed { i, page -> StripPage(next, i, page) })
                    launch {
                        list.take(3).forEach { runCatching { Images.pageFile(source, nextChapter.url, it) } }
                    }
                }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                appendError = Errors.friendly(e)
            } finally {
                appending = false
            }
        }
    }

    /** Called with the first visible strip position; switches chapter when the reader crosses into the next one. */
    private fun onStripVisible(position: Int) {
        if (strip.isEmpty()) return
        val item = strip[position.coerceIn(0, strip.lastIndex)]
        if (item.chapterIndex != index) {
            // Crossing a chapter border: the previous chapter counts as read.
            if (item.chapterIndex > index) {
                Yomu.library.saveProgress(
                    source.id, manga.url, chapter.url, chapter.name, pages.lastIndex, Yomu.prefs.markReadOnFinish.get(),
                    manga.title, manga.thumbnail_url,
                )
                if (Yomu.prefs.markReadOnFinish.get()) reportFinished(chapter)
            }
            val left = index
            index = item.chapterIndex
            leftChapter(left)
            downloadAhead()
            pages = chapterPages[index].orEmpty()
        }
        onPageChanged(item.pageIndex)
    }

    private fun onPageChanged(page: Int) {
        if (pages.isEmpty()) return
        current = page
        preload(page)
        val finished = page >= pages.lastIndex && Yomu.prefs.markReadOnFinish.get()
        Yomu.library.saveProgress(
            source.id, manga.url, chapter.url, chapter.name, page, finished, manga.title, manga.thumbnail_url,
        )
        if (finished) reportFinished(chapter)
    }

    override fun onDispose() {
        leftChapter(index)
        aiJob?.cancel()
        Yomu.readAloud.stop()
        super.onDispose()
    }

    // ---------------------------------------------------------------- AI read-aloud

    private fun scriptKey(i: Int) = scriptKeyFor(chapter, i)

    private fun scriptKeyFor(ch: SChapter, i: Int) = "${ch.url}#$i"

    /**
     * Script for page [i]. Missing pages are requested in batches of up to six, so a chapter
     * costs only a few Gemini requests (the free tier allows very few per day).
     */
    private fun scriptFor(i: Int): Deferred<PageScript> {
        scripts[scriptKey(i)]?.let { return it }
        val ch = chapter
        val list = pages
        val rtl = mode == ReaderMode.PAGED_RTL
        val batch = (i..minOf(i + 5, list.lastIndex)).filter { scripts[scriptKeyFor(ch, it)] == null }
        val request = scope.async(Dispatchers.IO) {
            val files = batch.map { Images.pageFile(source, ch.url, list[it]) }
            Gemini.readPages(files, rtl).also { read ->
                // Remember what's said in the comic, so the library search can find it.
                app.yomu.core.ComicText.add(castKey, read.flatMap { s -> s.lines.map { it.text } })
            }
        }
        batch.forEachIndexed { n, page ->
            scripts[scriptKeyFor(ch, page)] = scope.async { request.await()[n] }
        }
        return scripts.getValue(scriptKey(i))
    }

    private fun toggleAi() {
        if (aiOn) {
            stopAi()
            return
        }
        if (Yomu.prefs.geminiKey.get().isBlank()) {
            aiStatus = "Kein Gemini-Key. Trag ihn unter Einstellungen → KI-Vorlesen ein."
            return
        }
        aiOn = true
        menu = false
        aiStatus = null
        aiJob = scope.launch { runAi() }
    }

    private fun stopAi(message: String? = null) {
        aiOn = false
        aiJob?.cancel()
        aiJob = null
        Yomu.readAloud.stop()
        caption = null
        aiStatus = message
    }

    private suspend fun runAi() {
        val fallbackLang = if (Yomu.prefs.aiTranslateGerman.get()) "de" else "en"
        while (aiOn) {
            if (loading) snapshotFlow { loading }.first { !it }
            if (error != null || pages.isEmpty()) {
                stopAi("Kapitel konnte nicht geladen werden.")
                return
            }
            val i = current.coerceIn(0, pages.lastIndex)
            aiStatus = "KI liest Seite ${i + 1} …"
            val script = try {
                scriptFor(i).await()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                scripts.clear()
                stopAi(e.message ?: "KI-Fehler")
                return
            }
            // Analyse the next page while this one is being read out.
            if (i < pages.lastIndex) scriptFor(i + 1)

            // First time with Fish Audio in this comic: let the user give the main characters their voices.
            if (!castAsked && Yomu.readAloud.usesFish && !VoiceCasting.cast(castKey).setupDone) {
                castAsked = true
                aiStatus = "Figuren werden erkannt …"
                val names = collectNames(from = i)
                if (names.isNotEmpty()) {
                    val waiter = CompletableDeferred<Unit>()
                    castWaiter = waiter
                    castNames = names
                    castDialog = true
                    aiStatus = "Stimmen auswählen …"
                    waiter.await()
                }
                VoiceCasting.markDone(castKey)
            }
            aiStatus = null

            script.lines.firstOrNull()?.let { Yomu.readAloud.prefetch(it, castKey) }
            for ((n, line) in script.lines.withIndex()) {
                if (!aiOn || current != i) break
                caption = line
                // Generate the next line's audio while this one plays, so there is no pause.
                script.lines.getOrNull(n + 1)?.let { Yomu.readAloud.prefetch(it, castKey) }
                // Webtoon: glide to the bubble that is being read.
                if (isWebtoon && line.y >= 0f) pageCommands.emit(ScrollCommand(index, i, line.y))
                Yomu.readAloud.speak(line, script.language.ifBlank { fallbackLang }, castKey)
            }
            caption = null
            if (!aiOn) return
            if (current != i) continue // the user turned the page: read that one instead

            if (i >= pages.lastIndex) {
                if (index < chapters.lastIndex && isWebtoon) {
                    // Keep scrolling into the next chapter instead of reloading the reader.
                    val next = index + 1
                    appendNext()
                    withTimeoutOrNull(30_000) {
                        snapshotFlow { strip.any { it.chapterIndex == next } || appendError != null }.first { it }
                    }
                    if (strip.any { it.chapterIndex == next }) {
                        pageCommands.emit(ScrollCommand(next, 0))
                        withTimeoutOrNull(4_000) { snapshotFlow { index }.first { it == next } }
                    }
                    if (index != next) goTo(next)
                } else if (index < chapters.lastIndex) {
                    goTo(index + 1)
                } else {
                    stopAi("Fertig – das war das neueste Kapitel.")
                    return
                }
            } else {
                pageCommands.emit(ScrollCommand(index, i + 1))
                withTimeoutOrNull(4_000) { snapshotFlow { current }.first { it != i } }
                if (current == i) {
                    stopAi("Konnte nicht weiterblättern.")
                    return
                }
            }
        }
    }

    /** Character names Gemini found on the next pages (most frequent first) plus already cast ones. */
    private suspend fun collectNames(from: Int): List<String> {
        val counts = HashMap<String, Int>()
        for (p in from..minOf(from + 5, pages.lastIndex)) {
            val script = runCatching { scriptFor(p).await() }.getOrNull() ?: continue
            script.lines.map { it.name.trim() }.filter { it.length >= 2 }.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        }
        val known = VoiceCasting.cast(castKey).characters.keys
        return (counts.entries.sortedByDescending { it.value }.map { it.key } + known).distinct().take(12)
    }

    private fun openCasting() {
        menu = false
        scope.launch {
            val found = scripts.values
                .filter { it.isCompleted && !it.isCancelled }
                .mapNotNull { runCatching { it.getCompleted() }.getOrNull() }
                .flatMap { s -> s.lines.map { it.name.trim() } }
                .filter { it.length >= 2 }
            castNames = (found.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.map { it.key } +
                VoiceCasting.cast(castKey).characters.keys).distinct().take(12)
            castDialog = true
        }
    }

    private fun closeCasting() {
        castDialog = false
        castWaiter?.complete(Unit)
        castWaiter = null
    }

    @Composable
    private fun CastDialog() {
        val all by VoiceCasting.all.collectAsState()
        val cast = all[castKey] ?: app.yomu.ai.MangaCast()
        val presets = VoiceCasting.presets()
        var newName by remember { mutableStateOf("") }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = ::closeCasting,
            title = { Text("Stimmen für diesen Comic") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        if (castNames.isEmpty()) "Noch keine Figuren erkannt. Du kannst unten selbst welche hinzufügen."
                        else "Wähl für die Hauptfiguren eine Stimme. „Automatisch“ = Stimme nach Rolle.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    castNames.forEach { name ->
                        CastRow(name, cast.characters[name], presets)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            singleLine = true,
                            placeholder = { Text("Figur hinzufügen …") },
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = {
                            val n = newName.trim()
                            if (n.isNotEmpty() && n !in castNames) castNames = castNames + n
                            newName = ""
                        }) { Text("+") }
                    }
                }
            },
            confirmButton = { Button(onClick = ::closeCasting) { Text("Los geht's") } },
        )
    }

    @Composable
    private fun CastRow(name: String, selectedId: String?, presets: List<Pair<String, String>>) {
        var open by remember { mutableStateOf(false) }
        val label = presets.firstOrNull { it.second == selectedId }?.first ?: if (selectedId != null) "Eigene ID" else "Automatisch"
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Box {
                androidx.compose.material3.OutlinedButton(onClick = { open = true }) { Text(label) }
                androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Automatisch") },
                        onClick = {
                            VoiceCasting.setVoice(castKey, name, null)
                            open = false
                        },
                    )
                    presets.forEach { (presetLabel, id) ->
                        androidx.compose.material3.DropdownMenuItem(
                            text = { Text(presetLabel) },
                            onClick = {
                                VoiceCasting.setVoice(castKey, name, id)
                                open = false
                                scope.launch { runCatching { Yomu.readAloud.previewFish(id) } }
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun AiOverlay(modifier: Modifier = Modifier) {
        val status = aiStatus
        val line = caption
        val showCaptions by Yomu.prefs.showCaptions.flow.collectAsState()
        val fishError by Yomu.readAloud.fishError.collectAsState()
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (aiOn || status != null) {
                Row(
                    Modifier
                        .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(20.dp))
                        .clickable { if (aiOn) stopAi() else aiStatus = null }
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (aiOn && status != null) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Text(
                        status ?: if (Yomu.readAloud.usesFish) {
                            "🔊 Fish Audio · tippen zum Stoppen"
                        } else {
                            "🤖 Handy-Stimme · tippen zum Stoppen"
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
            if (aiOn && fishError != null) {
                Text(
                    "⚠ $fishError",
                    color = Color(0xFFFFB4A9),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.8f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
            if (line != null && showCaptions) {
                val who = line.speaker.label
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.8f), RoundedCornerShape(14.dp))
                        .padding(14.dp),
                ) {
                    Text(
                        "$who ${line.name}".trim(),
                        color = Color.LightGray,
                        style = MaterialTheme.typography.labelMedium,
                    )
                    Text(line.text, color = Color.White, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }

    private fun goTo(newIndex: Int) {
        if (newIndex !in chapters.indices) return
        val left = index
        index = newIndex
        leftChapter(left)
        initialPage = 0
        load()
    }

    @Composable
    override fun Content() {
        val nav = LocalNavigator.current
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            when {
                loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                error != null -> Column(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(error!!, color = Color.White)
                    Button(onClick = ::load) { Text("Erneut versuchen") }
                }
                // Webtoon keeps one strip across chapters, so it must not be rebuilt on chapter change.
                else -> key(if (mode == ReaderMode.PAGED_RTL || mode == ReaderMode.PAGED_LTR || mode == ReaderMode.PAGED_VERTICAL) index else -1, mode, reloadKey) {
                    when (mode) {
                        ReaderMode.WEBTOON, ReaderMode.AUTO -> Webtoon()
                        else -> Paged()
                    }
                }
            }

            if (!loading && error == null && Yomu.prefs.showPageNumber.get() && !menu) {
                Text(
                    "${current + 1} / ${pages.size}",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 6.dp)
                        .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }

            if (aiOn || aiStatus != null || caption != null) {
                AiOverlay(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(start = 12.dp, end = 12.dp, bottom = 36.dp),
                )
            }

            val night by Yomu.prefs.nightFilter.flow.collectAsState()
            if (night > 0f) {
                // Warm dark tint on top of the pages; touches go through.
                Box(Modifier.fillMaxSize().background(Color(0xFF1A0E00).copy(alpha = night.coerceIn(0f, 0.85f))))
            }
            ScreenBrightness()

            if (menu) Menu(onBack = { nav.pop() })
            if (castDialog) CastDialog()
        }
    }

    /** Own brightness while reading (-1 = like the system), back to normal when leaving. */
    @Composable
    private fun ScreenBrightness() {
        val brightness by Yomu.prefs.brightness.flow.collectAsState()
        val activity = LocalContext.current as? android.app.Activity ?: return
        DisposableEffect(brightness) {
            val window = activity.window
            window.attributes = window.attributes.also {
                it.screenBrightness = if (brightness < 0f) -1f else brightness.coerceIn(0.02f, 1f)
            }
            onDispose {
                window.attributes = window.attributes.also { it.screenBrightness = -1f }
            }
        }
    }

    // ---------------------------------------------------------------- webtoon

    @Composable
    private fun Webtoon() {
        val state = rememberLazyListState(initialFirstVisibleItemIndex = current.coerceIn(0, (strip.size - 1).coerceAtLeast(0)))
        val scope = rememberCoroutineScope()
        var zoom by remember { mutableFloatStateOf(1f) }
        var panX by remember { mutableFloatStateOf(0f) }

        LaunchedEffect(state) {
            snapshotFlow { state.firstVisibleItemIndex }.distinctUntilChanged().collect { onStripVisible(it) }
        }
        // Start loading the next chapter a few pages before the end, so it is simply there.
        LaunchedEffect(state) {
            snapshotFlow {
                val info = state.layoutInfo
                (info.visibleItemsInfo.lastOrNull()?.index ?: 0) >= info.totalItemsCount - 4
            }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) appendNext() }
        }
        LaunchedEffect(Unit) {
            pageCommands.collect { cmd ->
                val position = strip.indexOfFirst { it.chapterIndex == cmd.chapterIndex && it.pageIndex == cmd.pageIndex }
                if (position < 0) return@collect
                if (cmd.y < 0f) {
                    state.animateScrollToItem(position)
                    return@collect
                }
                // Need the page's real height: bring it on screen once if it isn't yet.
                var info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == position }
                if (info == null) {
                    state.scrollToItem(position)
                    withFrameNanos { }
                    info = state.layoutInfo.visibleItemsInfo.firstOrNull { it.index == position }
                }
                val height = info?.size ?: return@collect
                val viewport = state.layoutInfo.viewportSize.height
                // Put the bubble about a third from the top of the screen.
                val offset = (cmd.y * height - viewport * 0.33f).toInt().coerceIn(0, (height - 1).coerceAtLeast(0))
                state.animateScrollToItem(position, offset)
            }
        }
        LaunchedEffect(Unit) {
            MainActivity.volumeKeys.collect { dir ->
                state.animateScrollBy(dir * state.layoutInfo.viewportSize.height * 0.8f)
            }
        }
        // Auto-scroll: moves the strip at the chosen speed until it is switched off or the menu opens.
        val speed by Yomu.prefs.autoScrollSpeed.flow.collectAsState()
        val density = LocalDensity.current.density
        LaunchedEffect(autoScrolling, menu, speed) {
            if (!autoScrolling || menu) return@LaunchedEffect
            val dpPerSecond = if (speed > 0f) speed else 60f
            var last = withFrameNanos { it }
            while (true) {
                val now = withFrameNanos { it }
                val px = dpPerSecond * density * (now - last) / 1_000_000_000f
                last = now
                if (state.scrollBy(px) == 0f && !state.canScrollForward) {
                    autoScrolling = false
                    break
                }
            }
        }
        val gap by Yomu.prefs.webtoonGapDp.flow.collectAsState()
        val side by Yomu.prefs.webtoonSidePadding.flow.collectAsState()

        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    // Two-finger pinch only, so one-finger scrolling stays with the list.
                    awaitEachGestureZoom(isZoomed = { false }) { pan, factor ->
                        zoom = (zoom * factor).coerceIn(1f, 3f)
                        val maxPan = (size.width * (zoom - 1f)) / 2f
                        panX = (panX + pan.x).coerceIn(-maxPan, maxPan)
                        if (zoom == 1f) panX = 0f
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            zoom = if (zoom > 1f) 1f else 2f
                            panX = 0f
                        },
                        onTap = { offset ->
                            val h = size.height
                            when {
                                offset.y < h * 0.25f -> scope.launch { state.animateScrollBy(-h * 0.75f) }
                                offset.y > h * 0.75f -> scope.launch { state.animateScrollBy(h * 0.75f) }
                                else -> { menu = !menu }
                            }
                        },
                    )
                },
        ) {
            val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
            LazyColumn(
                state = state,
                verticalArrangement = Arrangement.spacedBy(gap.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = side.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = panX
                    },
            ) {
                items(strip.size, key = { pos -> strip[pos].let { "${it.chapterIndex}#${it.pageIndex}" } }) { pos ->
                    val item = strip[pos]
                    val itemChapter = chapters[item.chapterIndex]
                    Column {
                        if (item.pageIndex == 0 && pos > 0) {
                            Text(
                                "— ${itemChapter.name} —",
                                color = Color.Gray,
                                style = MaterialTheme.typography.labelLarge,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 20.dp),
                            )
                        }
                        PageImage(item.page, widthPx, fit = false, chapterUrl = itemChapter.url)
                    }
                }
                item {
                    val lastInStrip = strip.lastOrNull()?.chapterIndex ?: index
                    when {
                        appending -> Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                        appendError != null -> Column(
                            Modifier.fillMaxWidth().padding(32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text("Nächstes Kapitel: ${appendError}", color = Color.White)
                            Button(onClick = ::appendNext) { Text("Nochmal") }
                        }
                        lastInStrip >= chapters.lastIndex -> ChapterEnd()
                        else -> Box(Modifier.fillMaxWidth().height(200.dp))
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- paged

    @Composable
    private fun Paged() {
        val list = pages
        val total = list.size + 1 // last slot = chapter end
        val pager = rememberPagerState(initialPage = current.coerceIn(0, list.lastIndex)) { total }
        val scope = rememberCoroutineScope()
        val rtl = mode == ReaderMode.PAGED_RTL
        val invert = Yomu.prefs.invertTapZones.get()

        val haptics = LocalHapticFeedback.current
        LaunchedEffect(pager) {
            var first = true
            snapshotFlow { pager.currentPage }.distinctUntilChanged().collect {
                if (!first && Yomu.prefs.hapticFeedback.get()) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                first = false
                onPageChanged(it.coerceAtMost(list.lastIndex))
            }
        }
        val turnAnimation by Yomu.prefs.pageTurnAnimation.flow.collectAsState()
        /** Pages turn like the sides of a cube (setting "Blätter-Animation"). */
        fun Modifier.pageTurn(i: Int): Modifier = if (!turnAnimation) this else graphicsLayer {
            val p = ((i - pager.currentPage) - pager.currentPageOffsetFraction).coerceIn(-1f, 1f)
            if (p == 0f) return@graphicsLayer
            cameraDistance = 14f * density
            val dir = if (rtl) -1f else 1f
            // Turn around the edge the two pages share.
            transformOrigin = TransformOrigin(if (p * dir > 0f) 0f else 1f, 0.5f)
            rotationY = 55f * p * dir
            val fade = 1f - 0.35f * kotlin.math.abs(p)
            alpha = fade
        }
        LaunchedEffect(Unit) {
            pageCommands.collect { cmd ->
                if (cmd.chapterIndex == index) pager.animateScrollToPage(cmd.pageIndex.coerceIn(0, total - 1))
            }
        }
        LaunchedEffect(Unit) {
            MainActivity.volumeKeys.collect { dir -> pager.animateScrollToPage((pager.currentPage + dir).coerceIn(0, total - 1)) }
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
            val pageContent: @Composable (Int) -> Unit = { i ->
                if (i < list.size && panelMode) {
                    PanelPage(list[i], widthPx, rtl, invert, active = pager.currentPage == i) { dir ->
                        if (dir < 0) enterAtEnd = true
                        scope.launch { pager.animateScrollToPage((pager.currentPage + dir).coerceIn(0, total - 1)) }
                    }
                } else if (i < list.size) {
                    ZoomablePage(onTap = { offset, w ->
                        val third = w / 3f
                        val forwardOnRight = !rtl != invert
                        when {
                            offset.x < third -> scope.launch {
                                pager.animateScrollToPage((pager.currentPage + if (forwardOnRight) -1 else 1).coerceIn(0, total - 1))
                            }
                            offset.x > third * 2 -> scope.launch {
                                pager.animateScrollToPage((pager.currentPage + if (forwardOnRight) 1 else -1).coerceIn(0, total - 1))
                            }
                            else -> { menu = !menu }
                        }
                    }) { PageImage(list[i], widthPx, fit = true) }
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { ChapterEnd() }
                }
            }
            if (mode == ReaderMode.PAGED_VERTICAL) {
                VerticalPager(state = pager, beyondViewportPageCount = 1, modifier = Modifier.fillMaxSize()) { pageContent(it) }
            } else {
                HorizontalPager(
                    state = pager,
                    reverseLayout = rtl,
                    beyondViewportPageCount = 1,
                    modifier = Modifier.fillMaxSize(),
                ) { Box(Modifier.fillMaxSize().pageTurn(it)) { pageContent(it) } }
            }
        }
    }

    /**
     * One page in panel mode: zoomed onto the current panel; tapping forward/back moves between
     * panels and on to the next page after the last one. Pages without clear panels show whole.
     */
    @Composable
    private fun PanelPage(page: Page, widthPx: Int, rtl: Boolean, invert: Boolean, active: Boolean, onPage: (Int) -> Unit) {
        var bitmap by remember(page) { mutableStateOf<Bitmap?>(null) }
        var panels by remember(page) { mutableStateOf<List<Panels.Box>>(emptyList()) }
        var detected by remember(page) { mutableStateOf(false) }
        var failed by remember(page) { mutableStateOf<String?>(null) }
        var attempt by remember(page) { mutableIntStateOf(0) }
        var panel by remember(page) { mutableIntStateOf(0) }
        val chapterUrl = chapter.url

        LaunchedEffect(page, attempt) {
            failed = null
            try {
                val bmp = Images.pageBitmap(Images.pageFile(source, chapterUrl, page), widthPx) ?: error("Bild kann nicht gelesen werden")
                bitmap = bmp
                panels = withContext(Dispatchers.Default) { runCatching { Panels.fromBitmap(bmp, rtl) }.getOrDefault(emptyList()) }
                detected = true
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failed = Errors.friendly(e)
            }
        }
        LaunchedEffect(active, detected) {
            if (active && detected) {
                panel = if (enterAtEnd) panels.lastIndex.coerceAtLeast(0) else 0
                enterAtEnd = false
            }
        }

        fun step(forward: Boolean) {
            if (forward) {
                if (panel < panels.lastIndex) panel++ else onPage(1)
            } else {
                if (panel > 0 && panels.isNotEmpty()) panel-- else onPage(-1)
            }
        }

        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .pointerInput(panels, rtl, invert) {
                    detectTapGestures(onTap = { offset ->
                        val third = size.width / 3f
                        val forwardOnRight = !rtl != invert
                        when {
                            offset.x < third -> step(!forwardOnRight)
                            offset.x > third * 2 -> step(forwardOnRight)
                            else -> menu = !menu
                        }
                    })
                },
            contentAlignment = Alignment.Center,
        ) {
            val bmp = bitmap
            when {
                bmp != null -> {
                    val w = constraints.maxWidth.toFloat()
                    val h = constraints.maxHeight.toFloat()
                    val fit = minOf(w / bmp.width, h / bmp.height)
                    val shownW = bmp.width * fit
                    val shownH = bmp.height * fit
                    val ox = (w - shownW) / 2f
                    val oy = (h - shownH) / 2f
                    val target = panels.getOrNull(panel)
                    var zoom = 1f
                    var tx = 0f
                    var ty = 0f
                    if (target != null) {
                        val pw = target.width * shownW
                        val ph = target.height * shownH
                        zoom = (minOf(w / pw, h / ph) * 0.95f).coerceIn(1f, 4f)
                        val cx = ox + (target.left + target.width / 2f) * shownW
                        val cy = oy + (target.top + target.height / 2f) * shownH
                        // Scaling happens around the screen centre: move the panel centre there.
                        tx = (w / 2f - cx) * zoom
                        ty = (h / 2f - cy) * zoom
                    }
                    val spec = tween<Float>(380)
                    val z by animateFloatAsState(zoom, spec, label = "panel-zoom")
                    val x by animateFloatAsState(tx, spec, label = "panel-x")
                    val y by animateFloatAsState(ty, spec, label = "panel-y")
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "Seite ${page.number}",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = z
                            scaleY = z
                            translationX = x
                            translationY = y
                        },
                    )
                    if (panels.size > 1) {
                        Text(
                            "Panel ${panel + 1} / ${panels.size}",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .statusBarsPadding()
                                .padding(8.dp)
                                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                failed != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Seite ${page.number}: $failed", color = Color.White)
                    Button(onClick = { attempt++ }) { Text("Nochmal") }
                }
                else -> CircularProgressIndicator()
            }
        }
    }

    @Composable
    private fun ZoomablePage(onTap: (Offset, Float) -> Unit, content: @Composable () -> Unit) {
        var zoom by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = {
                            if (zoom > 1f) {
                                zoom = 1f
                                offset = Offset.Zero
                            } else {
                                zoom = 2.5f
                            }
                        },
                        onTap = { onTap(it, size.width.toFloat()) },
                    )
                }
                .pointerInput(Unit) {
                    // Only claims gestures while zoomed (or pinching), so swiping pages still works.
                    awaitEachGestureZoom(
                        isZoomed = { zoom > 1f },
                        onZoom = { centroidPan, factor ->
                            zoom = (zoom * factor).coerceIn(1f, 5f)
                            val maxX = size.width * (zoom - 1f) / 2f
                            val maxY = size.height * (zoom - 1f) / 2f
                            offset = Offset(
                                (offset.x + centroidPan.x).coerceIn(-maxX, maxX),
                                (offset.y + centroidPan.y).coerceIn(-maxY, maxY),
                            )
                            if (zoom <= 1f) offset = Offset.Zero
                        },
                    )
                }
                .graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                    translationX = offset.x
                    translationY = offset.y
                },
            contentAlignment = Alignment.Center,
        ) { content() }
    }

    // ---------------------------------------------------------------- shared

    @Composable
    private fun PageImage(page: Page, widthPx: Int, fit: Boolean, chapterUrl: String = chapter.url) {
        var bitmap by remember(page) { mutableStateOf<Bitmap?>(null) }
        var failed by remember(page) { mutableStateOf<String?>(null) }
        var attempt by remember(page) { mutableIntStateOf(0) }

        LaunchedEffect(page, attempt, chapterUrl) {
            failed = null
            try {
                val file: File = Images.pageFile(source, chapterUrl, page)
                bitmap = Images.pageBitmap(file, widthPx) ?: error("Bild kann nicht gelesen werden")
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                failed = Errors.friendly(e)
            }
        }

        val bmp = bitmap
        when {
            bmp != null -> Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Seite ${page.number}",
                contentScale = if (fit) ContentScale.Fit else ContentScale.FillWidth,
                modifier = if (fit) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height),
            )
            failed != null -> Column(
                Modifier.fillMaxWidth().height(320.dp).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            ) {
                Text("Seite ${page.number}: $failed", color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Button(onClick = { attempt++ }) { Text("Nochmal") }
            }
            else -> Box(
                if (fit) Modifier.fillMaxSize() else Modifier.fillMaxWidth().height(480.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Text("${page.number}", color = Color.Gray, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }

    @Composable
    private fun ChapterEnd() {
        val hasNext = index < chapters.lastIndex
        Column(
            Modifier.fillMaxWidth().padding(vertical = 64.dp, horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Ende von: ${chapter.name}", color = Color.White, style = MaterialTheme.typography.titleMedium)
            if (hasNext) {
                Text("Weiter: ${chapters[index + 1].name}", color = Color.LightGray)
                Button(onClick = { goTo(index + 1) }) { Text("Nächstes Kapitel") }
            } else {
                Text("Das war das neueste Kapitel 🎉", color = Color.LightGray)
            }
        }
    }

    @Composable
    private fun Menu(onBack: () -> Unit) {
        Box(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.85f))
                    .statusBarsPadding()
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(manga.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(chapter.name, color = Color.LightGray, maxLines = 1, style = MaterialTheme.typography.bodySmall)
                }
            }
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.85f))
                    .navigationBarsPadding()
                    .padding(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { goTo(index - 1) }, enabled = index > 0) { Text("◀ Vorheriges") }
                    Text(
                        "${current + 1} / ${pages.size}",
                        color = Color.White,
                        modifier = Modifier.weight(1f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    TextButton(onClick = { goTo(index + 1) }, enabled = index < chapters.lastIndex) { Text("Nächstes ▶") }
                }
                if (pages.size > 1) {
                    var slider by remember(current) { mutableFloatStateOf(current.toFloat()) }
                    Slider(
                        value = slider,
                        onValueChange = { slider = it },
                        onValueChangeFinished = {
                            initialPage = slider.toInt()
                            current = initialPage
                            // Re-key the reader at the chosen page.
                            reloadKey++
                        },
                        valueRange = 0f..pages.lastIndex.toFloat(),
                    )
                }
                ReaderLightControls()
                if (!isWebtoon) {
                    FilterChip(
                        selected = panelMode,
                        onClick = { panelMode = !panelMode },
                        label = { Text("🔲 Panel für Panel") },
                        modifier = Modifier.padding(bottom = 4.dp),
                    )
                }
                if (isWebtoon) {
                    androidx.compose.material3.OutlinedButton(
                        onClick = {
                            autoScrolling = !autoScrolling
                            if (autoScrolling) menu = false
                        },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    ) { Text(if (autoScrolling) "⏸ Auto-Scroll stoppen" else "⏬ Auto-Scroll starten") }
                }
                androidx.compose.material3.OutlinedButton(
                    onClick = ::openCasting,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                ) { Text("🎭 Stimmen für diesen Comic") }
                Button(onClick = ::toggleAi, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                    Text(if (aiOn) "⏹ Vorlesen stoppen" else "🔊 KI-Vorlesen starten")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ReaderMode.WEBTOON to "Webtoon",
                        ReaderMode.PAGED_RTL to "Manga ←",
                        ReaderMode.PAGED_LTR to "Comic →",
                        ReaderMode.PAGED_VERTICAL to "Vertikal",
                    ).forEach { (m, label) ->
                        FilterChip(
                            selected = mode == m,
                            onClick = {
                                mode = m
                                Yomu.library.setReaderMode(source.id, manga.url, m)
                            },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }
    }
}

/** Brightness, night filter and auto-scroll speed, in the reader menu. */
@Composable
private fun ReaderLightControls() {
    val prefs = Yomu.prefs
    val brightness by prefs.brightness.flow.collectAsState()
    val night by prefs.nightFilter.flow.collectAsState()
    val speed by prefs.autoScrollSpeed.flow.collectAsState()
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("☀", color = Color.White, modifier = Modifier.padding(end = 8.dp))
            Slider(
                value = if (brightness < 0f) 0.5f else brightness,
                onValueChange = { prefs.brightness.set(it.coerceIn(0.02f, 1f)) },
                valueRange = 0.02f..1f,
                modifier = Modifier.weight(1f),
            )
            FilterChip(
                selected = brightness < 0f,
                onClick = { prefs.brightness.set(if (brightness < 0f) 0.5f else -1f) },
                label = { Text("Auto") },
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🌙", color = Color.White, modifier = Modifier.padding(end = 8.dp))
            Slider(value = night, onValueChange = { prefs.nightFilter.set(it) }, valueRange = 0f..0.8f, modifier = Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⏬", color = Color.White, modifier = Modifier.padding(end = 8.dp))
            Slider(
                value = if (speed > 0f) speed else 60f,
                onValueChange = { prefs.autoScrollSpeed.set(it) },
                valueRange = 15f..300f,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** Pinch-zoom/pan that only consumes events while pinching or already zoomed in. */
private suspend fun PointerInputScope.awaitEachGestureZoom(
    isZoomed: () -> Boolean,
    onZoom: (pan: Offset, factor: Float) -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            val fingers = event.changes.count { it.pressed }
            if (fingers >= 2 || isZoomed()) {
                onZoom(event.calculatePan(), event.calculateZoom())
                event.changes.forEach { if (it.positionChanged()) it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }
}
