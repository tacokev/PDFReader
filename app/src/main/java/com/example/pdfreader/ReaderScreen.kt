package com.example.pdfreader

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.*
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.print.PrintHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderScreen(id: String, onBack: () -> Unit) {
    val books by Library.books.collectAsStateWithLifecycle()
    val loaded by Library.loaded.collectAsStateWithLifecycle()
    val book = books.find { it.id == id }
    val player by Player.state.collectAsStateWithLifecycle()
    var failed by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id, book != null, loaded) {
        if (book != null) try { Player.open(book) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failed = true
        } else if (loaded) onBack()
    }
    val prefs = LocalContext.current.getSharedPreferences("reader", Context.MODE_PRIVATE)
    var size by remember { mutableFloatStateOf(prefs.getFloat("size", 20f)) }
    var pages by rememberSaveable(id) { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf("") }
    var panel by remember { mutableStateOf(0.dp) }
    // Goes up with each choice from the contents, so that the view moves there even if the reader had scrolled away.
    var picks by remember { mutableIntStateOf(0) }
    val allMarks by Library.marks.collectAsStateWithLifecycle()
    val marks = allMarks[id] ?: Marks()
    val density = LocalDensity.current
    val doc = player.doc.takeIf { player.bookId == id }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 76.dp
    val page = palette.page

    Box(Modifier.fillMaxSize().background(page)) {
        if (doc != null) AnimatedContent(pages, transitionSpec = { (fadeIn(tween(220)) + scaleIn(tween(220), 0.97f)) togetherWith fadeOut(tween(140)) }, label = "view") {
            if (it) PdfPages(id, doc, marks, doc.pageOf(player.sentence), picks, top, panel)
            else TextPages(id, doc, marks, player, size, picks, top, panel)
        } else if (failed) Text("This document couldn't be loaded.", Modifier.align(Alignment.Center), color = palette.muted)
        else Orb(player.voice, 56.dp, active = true, modifier = Modifier.align(Alignment.Center))

        // Text dissolves under the floating buttons.
        Box(Modifier.fillMaxWidth().height(top + 12.dp).background(Brush.verticalGradient(0f to page, 0.84f to page, 1f to page.copy(alpha = 0f))))
        Row(Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(R.drawable.ic_back, "Back to library", onClick = onBack)
            Text(book?.title.orEmpty(), Modifier.weight(1f).padding(horizontal = 14.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, color = palette.ink)
            Row(Modifier.floating(CircleShape).height(46.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (book?.kind == "PDF") TopAction({ pages = !pages }) { Text(if (pages) "Text" else "Pages", style = MaterialTheme.typography.titleSmall, color = palette.ink) }
                TopAction({ sheet = "look" }) { Text("Aa", style = MaterialTheme.typography.titleMedium, color = palette.ink) }
                if (doc != null) TopAction({ sheet = "save" }) { Ico(R.drawable.ic_download, "Save audio", Modifier.size(22.dp)) }
                if (doc != null && (book?.kind == "PDF" || doc.content.chapters.isNotEmpty())) TopAction({ sheet = "chapters" }) { Ico(R.drawable.ic_list, "Contents", Modifier.size(22.dp)) }
            }
        }

        AnimatedVisibility(doc != null, Modifier.align(Alignment.BottomCenter).onSizeChanged { panel = with(density) { it.height.toDp() } },
            enter = slideInVertically(spring(0.8f, 350f)) { it } + fadeIn(), exit = fadeOut()) {
            if (doc != null) Controls(id, doc, marks, player) { sheet = it }
        }
    }

    if (sheet.isNotEmpty() && doc != null) ModalBottomSheet({ sheet = "" }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = sheet != "chapters" && sheet != "marks"),
        containerColor = palette.card, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
        when (sheet) {
            "voice" -> VoiceSheet(player)
            "speed" -> SpeedSheet(player.speed)
            "sleep" -> SleepSheet(doc, player) { sheet = "" }
            "save" -> book?.let { ExportSheet(it) { sheet = "" } }
            "look" -> LookSheet(size, { size = it }) { prefs.edit().putFloat("size", size).apply() }
            "chapters" -> ContentsSheet(id, doc, player, book?.kind == "PDF") { Player.seekTo(it, play = true); picks++; sheet = "" }
            "marks" -> MarksSheet(id, doc, marks, book?.kind == "PDF") { Player.seekTo(it, play = true); picks++; sheet = "" }
        }
    }
}

/** Chapters, and for PDFs a grid of pages; choosing either starts reading there. */
@Composable
private fun ContentsSheet(id: String, doc: Doc, player: PlayState, pdf: Boolean, onPick: (Int) -> Unit) {
    val chapters = doc.content.chapters
    var grid by rememberSaveable { mutableStateOf(chapters.isEmpty()) }
    Column(Modifier.padding(horizontal = 20.dp)) {
        if (pdf && chapters.isNotEmpty()) Row(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
            listOf(false to "Chapters", true to "Pages").forEach { (g, name) ->
                Pill(selected = grid == g, onClick = { grid = g }) { Text(name, style = MaterialTheme.typography.titleSmall, color = if (grid == g) palette.page else palette.ink) }
            }
        } else SheetTitle(if (grid) "Pages" else "Chapters")
        if (grid) {
            val source = rememberPdf(id)
            val now = doc.pageOf(player.sentence)
            if (source != null) LazyVerticalGrid(GridCells.Fixed(3), Modifier.fillMaxWidth(), rememberLazyGridState(now.coerceIn(0, maxOf(0, source.count(doc.content) - 1))),
                contentPadding = PaddingValues(bottom = 32.dp, top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(source.count(doc.content)) { i ->
                    val target = remember(doc, i) { doc.firstSentenceOfPage(i) }
                    Column(Modifier.bounce(0.94f, target != null) { target?.let(onPick) }.semantics(mergeDescendants = true) { contentDescription = "Read from page ${i + 1}" },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        PdfPage(source, doc.content, i, 300, Modifier.then(if (i == now) Modifier.border(3.dp, palette.word, RoundedCornerShape(12.dp)) else Modifier))
                        Text("${i + 1}", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelMedium, color = if (i == now) palette.ink else palette.muted)
                    }
                }
            }
        } else {
            val now = doc.sentences.getOrNull(player.sentence)?.let { doc.chapterOf(it.para) } ?: -1
            LazyColumn(state = rememberLazyListState(maxOf(0, now - 2)), contentPadding = PaddingValues(start = 4.dp, end = 4.dp, bottom = 32.dp)) {
                itemsIndexed(chapters) { i, c ->
                    Row(Modifier.fillMaxWidth().bounce(0.98f) { onPick(doc.firstSentence(c.para)) }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(c.title, Modifier.weight(1f), style = if (i == now) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge, color = palette.ink)
                        if (i == now) Orb(player.voice, 20.dp, player.playing)
                    }
                }
            }
        }
    }
}

/** Bookmarks or highlights in reading order; choosing one starts reading there. */
@Composable
private fun MarksSheet(id: String, doc: Doc, marks: Marks, pdf: Boolean, onPick: (Int) -> Unit) {
    var highlights by rememberSaveable { mutableStateOf(marks.bookmarks.isEmpty() && marks.highlights.isNotEmpty()) }
    fun place(para: Int) = listOfNotNull(if (pdf) doc.content.paras.getOrNull(para)?.let { "Page ${it.page + 1}" } else null,
        doc.content.chapters.getOrNull(doc.chapterOf(para))?.title).joinToString(" · ")
    fun text(para: Int, start: Int, end: Int) = doc.content.paras.getOrNull(para)?.text.orEmpty().let { it.substring(start.coerceIn(0, it.length), end.coerceIn(minOf(start, it.length), it.length)) }.trim()
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        Row(Modifier.padding(bottom = 12.dp), Arrangement.spacedBy(8.dp)) {
            listOf(false to "Bookmarks", true to "Highlights").forEach { (h, name) ->
                Pill(selected = highlights == h, onClick = { highlights = h }) { Text(name, style = MaterialTheme.typography.titleSmall, color = if (highlights == h) palette.page else palette.ink) }
            }
        }
        val empty = if (highlights) marks.highlights.isEmpty() else marks.bookmarks.isEmpty()
        if (empty) Text(if (highlights) "Press and hold a sentence to highlight it. Keep holding and drag to choose the words." else "Tap the bookmark button to save the sentence being read.",
            Modifier.padding(start = 4.dp, end = 4.dp, top = 12.dp, bottom = 48.dp), style = MaterialTheme.typography.bodyLarge, color = palette.muted)
        else LazyColumn(contentPadding = PaddingValues(start = 4.dp, bottom = 32.dp)) {
            if (highlights) itemsIndexed(marks.highlights) { _, h ->
                MarkRow(text(h.para, h.start, h.end), place(h.para), "highlight", { onPick(doc.sentenceAt(h.para, h.start)) }, { Library.mark(id) { it.copy(highlights = it.highlights - h) } }) {
                    Box(Modifier.size(16.dp).clip(CircleShape).background(markColors[h.color.coerceIn(markColors.indices)].second))
                }
            } else itemsIndexed(marks.bookmarks) { _, b ->
                val at = doc.sentenceAt(b.para, b.start)
                MarkRow(text(b.para, b.start, doc.sentences.getOrNull(at)?.end ?: b.start), place(b.para), "bookmark", { onPick(at) }, { Library.mark(id) { it.copy(bookmarks = it.bookmarks - b) } }) {
                    Ico(R.drawable.ic_bookmark_on, null, Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun MarkRow(text: String, place: String, kind: String, onPick: () -> Unit, onDelete: () -> Unit, icon: @Composable () -> Unit) =
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).bounce(0.98f, onClick = onPick).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(34.dp)) { icon() }
            Column(Modifier.weight(1f)) {
                Text(text, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, color = palette.ink)
                if (place.isNotEmpty()) Text(place, Modifier.padding(top = 3.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = palette.muted)
            }
        }
        Box(Modifier.bounce(0.85f, onClick = onDelete).size(48.dp), Alignment.Center) { Ico(R.drawable.ic_close, "Delete $kind", Modifier.size(18.dp), palette.muted) }
    }

/** Highlighter colours. Green is left out because it marks the sentence being read. */
private val markColors = listOf("Yellow" to Color(0xFFFFC928), "Blue" to Color(0xFF3FA9FF), "Pink" to Color(0xFFFF5FA2), "Purple" to Color(0xFFA06BFF))

/** The same colours as ink on white paper, for PDF pages. */
private val inks = markColors.map { lerp(Color.White, it.second, 0.5f) }

@Composable
private fun TopAction(onClick: () -> Unit, content: @Composable () -> Unit) =
    Box(Modifier.bounce(0.88f, onClick = onClick).fillMaxHeight().widthIn(min = 40.dp).padding(horizontal = 8.dp), Alignment.Center) { content() }

fun speedLabel(speed: Float) = "%.2f".format(java.util.Locale.ROOT, speed).trimEnd('0').trimEnd('.') + "x"

private fun clock(seconds: Float): String {
    val s = seconds.toInt()
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%02d:%02d".format(s / 60, s % 60)
}

private fun left(seconds: Float): String {
    val m = Math.round(seconds / 60)
    return when { m >= 60 -> "${m / 60}h ${m % 60}m left"; m >= 1 -> "${m}m left"; else -> "Almost done" }
}

@Composable
private fun Controls(id: String, doc: Doc, marks: Marks, player: PlayState, open: (String) -> Unit) {
    val last = maxOf(1, doc.sentences.size - 1)
    var drag by remember(doc) { mutableStateOf<Float?>(null) }
    val at = drag?.let { (it * last).toInt() } ?: player.sentence
    val rate = Player.charsPerSecond * player.speed
    val shape = RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp)
    Column(Modifier.fillMaxWidth().floating(shape, 24.dp).navigationBarsPadding().padding(horizontal = 24.dp).padding(top = 14.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            val now = doc.sentences.getOrNull(player.sentence)
            val saved = now != null && marks.bookmarkIn(now) != null
            Box(Modifier.bounce(0.8f, now != null) { now?.let { s -> Library.mark(id) { it.toggleBookmark(s) } } }.size(48.dp), Alignment.Center) {
                Ico(if (saved) R.drawable.ic_bookmark_on else R.drawable.ic_bookmark, if (saved) "Remove bookmark" else "Bookmark this sentence", Modifier.size(24.dp))
            }
            Box(Modifier.bounce(0.8f) { Player.skip(-1) }.size(52.dp), Alignment.Center) { Ico(R.drawable.ic_previous, "Previous sentence", Modifier.size(28.dp)) }
            Box(Modifier.bounce(0.85f, onClick = Player::toggle).size(68.dp), Alignment.Center) {
                if (player.playing && player.buffering) CircularProgressIndicator(Modifier.size(64.dp), palette.ink, 2.5.dp, palette.track)
                PlayIcon(player.playing, 46.dp)
            }
            Box(Modifier.bounce(0.8f) { Player.skip(1) }.size(52.dp), Alignment.Center) { Ico(R.drawable.ic_next, "Next sentence", Modifier.size(28.dp)) }
            Box(Modifier.bounce(0.8f) { open("marks") }.size(48.dp), Alignment.Center) { Ico(R.drawable.ic_highlight, "Bookmarks and highlights", Modifier.size(24.dp)) }
        }
        ThinSlider(drag ?: (player.sentence.toFloat() / last), "Position", onChange = { drag = it }) {
            drag?.let { Player.seekTo((it * last).toInt()) }; drag = null
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            val style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            val remaining = doc.charsFrom(at) / rate
            Text(clock((doc.charsFrom(0) - doc.charsFrom(at)) / rate), style = style, color = palette.muted)
            Text(left(remaining), style = style, color = palette.muted)
            Text("-" + clock(remaining), style = style, color = palette.muted)
        }
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Pill(Modifier.widthIn(min = 72.dp), onClick = { open("speed") }) { Text(speedLabel(player.speed), style = MaterialTheme.typography.titleSmall, color = palette.ink) }
            Row(Modifier.bounce { open("voice") }.floating(CircleShape, 8.dp).padding(start = 7.dp, end = 18.dp, top = 7.dp, bottom = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Orb(player.voice, 32.dp, player.playing && !player.buffering)
                AnimatedContent(Tts.voices[player.voice].name, Modifier.padding(start = 10.dp), transitionSpec = {
                    (slideInVertically { it / 2 } + fadeIn()) togetherWith (slideOutVertically { -it / 2 } + fadeOut())
                }, label = "voice") { Text(it, style = MaterialTheme.typography.titleMedium, color = palette.ink) }
            }
            Pill(Modifier.widthIn(min = 72.dp), onClick = { open("sleep") }) {
                val minutes by produceState<Int?>(null, player.sleepAt) {
                    while (player.sleepAt != null) { value = ((player.sleepAt - SystemClock.elapsedRealtime()) / 60000f).let { kotlin.math.ceil(it).toInt().coerceAtLeast(1) }; delay(5000) }
                    value = null
                }
                Ico(R.drawable.ic_sleep, "Sleep timer", Modifier.size(19.dp))
                if (minutes != null) Text("${minutes}m", style = MaterialTheme.typography.titleSmall, color = palette.ink)
                else if (player.sleepAtChapterEnd) Text("Chapter", style = MaterialTheme.typography.titleSmall, color = palette.ink)
            }
        }
    }
}

@Composable
fun VoiceSheet(player: PlayState) {
    val previewing by Player.previewing.collectAsStateWithLifecycle()
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp), Arrangement.spacedBy(10.dp)) {
        SheetTitle("Voices")
        Tts.voices.take(5).zip(Tts.voices.drop(5)).forEach { (a, b) ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (v in listOf(a, b)) {
                    val on = v.id == player.voice
                    val color by animateColorAsState(if (on) palette.ink else palette.chip, label = "voice")
                    Row(Modifier.weight(1f).bounce { Player.setVoice(v.id) }.clip(CircleShape).background(color).padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Orb(v.id, 44.dp, previewing == v.id || (on && player.playing))
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(v.name, style = MaterialTheme.typography.titleMedium, color = if (on) palette.page else palette.ink)
                            Text(v.detail, style = MaterialTheme.typography.bodySmall, color = if (on) palette.page.copy(alpha = 0.7f) else palette.muted)
                        }
                        AnimatedVisibility(on, enter = scaleIn(spring(0.5f, 500f)), exit = scaleOut()) { Ico(R.drawable.ic_check, "Selected", Modifier.padding(end = 10.dp).size(20.dp), palette.page) }
                    }
                }
            }
        }
    }
}

@Composable
fun SpeedSheet(speed: Float) {
    Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
        SheetTitle("Reading speed: ${speedLabel(speed)}")
        ThinSlider((speed - 0.5f) / 2.5f, "Reading speed", thumb = true, onChange = { Player.setSpeed(Math.round((0.5f + it * 2.5f) * 20) / 20f) }) {}
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), Arrangement.spacedBy(8.dp)) {
            listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { s ->
                val on = s == speed
                Box(Modifier.weight(1f).bounce { Player.setSpeed(s) }.clip(CircleShape).background(if (on) palette.ink else palette.chip).height(42.dp), Alignment.Center) {
                    Text(speedLabel(s), style = MaterialTheme.typography.titleSmall, color = if (on) palette.page else palette.ink)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SleepSheet(doc: Doc, player: PlayState, done: () -> Unit) {
    Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
        SheetTitle("Sleep timer")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val off = player.sleepAt == null && !player.sleepAtChapterEnd
            Pill(selected = off, onClick = { Player.sleepIn(null); done() }) { Text("Off", style = MaterialTheme.typography.titleSmall, color = if (off) palette.page else palette.ink) }
            listOf(5, 15, 30, 45, 60).forEach { m -> Pill(onClick = { Player.sleepIn(m); done() }) { Text("$m min", style = MaterialTheme.typography.titleSmall, color = palette.ink) } }
            val end = player.sleepAtChapterEnd
            if (doc.content.chapters.isNotEmpty()) Pill(selected = end, onClick = { Player.sleepAtChapterEnd(); done() }) {
                Text("End of chapter", style = MaterialTheme.typography.titleSmall, color = if (end) palette.page else palette.ink)
            }
        }
    }
}

@Composable
private fun LookSheet(size: Float, onSize: (Float) -> Unit, onDone: () -> Unit) {
    Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
        SheetTitle("Text size")
        ThinSlider((size - 14f) / 20f, "Text size", thumb = true, onChange = { onSize(14f + it * 20f) }, onDone = onDone)
        Text("Appearance", Modifier.padding(top = 20.dp, bottom = 12.dp), style = MaterialTheme.typography.titleLarge, color = palette.ink)
        ThemeChoice()
    }
}

@Composable
fun ThemeChoice() {
    val ctx = LocalContext.current
    Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("system" to "Auto", "light" to "Light", "dark" to "Dark").forEach { (key, name) ->
            val on = Appearance.mode == key
            Pill(Modifier.weight(1f), on, { Appearance.set(ctx, key) }) { Text(name, style = MaterialTheme.typography.titleSmall, color = if (on) palette.page else palette.ink, maxLines = 1) }
        }
    }
}

@Composable
private fun TextPages(id: String, doc: Doc, marks: Marks, player: PlayState, size: Float, picks: Int, top: Dp, bottom: Dp) {
    val currentPara = doc.sentences.getOrNull(player.sentence)?.para ?: 0
    val list = rememberLazyListState(currentPara)
    val dragged by list.interactionSource.collectIsDraggedAsState()
    var follow by remember { mutableStateOf(true) }
    var layout by remember { mutableStateOf<Pair<Int, TextLayoutResult>?>(null) }
    // Text chosen by pressing and holding, waiting for a colour.
    var chosen by remember(doc) { mutableStateOf<Sentence?>(null) }
    val highlights = remember(marks) { marks.highlights.groupBy { it.para } }
    val bookmarks = remember(marks) { marks.bookmarks.groupBy({ it.para }, { it.start }) }
    BackHandler(chosen != null) { chosen = null }
    LaunchedEffect(dragged) { if (dragged) follow = false }
    LaunchedEffect(picks) { follow = true; chosen = null }

    // Keep the sentence being read in view until the reader scrolls away.
    LaunchedEffect(player.sentence, follow, layout?.first, bottom > 0.dp, chosen == null) {
        if (!follow || chosen != null) return@LaunchedEffect
        val s = doc.sentences.getOrNull(player.sentence) ?: return@LaunchedEffect
        val info = list.layoutInfo
        val view = info.viewportSize.height - info.beforeContentPadding - info.afterContentPadding
        val y = layout?.takeIf { it.first == s.para }?.second?.let { l ->
            l.getLineTop(l.getLineForOffset(s.start.coerceAtMost(l.layoutInput.text.length))).toInt()
        } ?: 0
        val offset = info.visibleItemsInfo.find { it.index == s.para }?.let { it.offset + y }
        if (offset == null || offset < 0 || offset > view * 55 / 100) list.animateScrollToItem(s.para, y - view / 5)
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = top + 8.dp, bottom = bottom + 24.dp)) {
            itemsIndexed(doc.content.paras) { i, para ->
                Paragraph(doc, i, para, player.sentence.takeIf { i == currentPara }, size, highlights[i].orEmpty(), bookmarks[i].orEmpty(),
                    chosen?.takeIf { it.para == i }, { chosen = it }, { layout = i to it }) {
                    if (chosen != null) chosen = null else { follow = true; Player.seekTo(it, play = true) }
                }
            }
        }
        val page = palette.page
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(bottom + 72.dp).background(Brush.verticalGradient(listOf(page.copy(alpha = 0f), page))))
        AnimatedVisibility(!follow && chosen == null, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 16.dp),
            enter = slideInVertically(spring(0.6f, 450f)) { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            Box(Modifier.padding(8.dp).bounce { follow = true }.clip(CircleShape).background(palette.ink).padding(horizontal = 18.dp, vertical = 11.dp)) {
                Text("Back to current sentence", style = MaterialTheme.typography.titleSmall, color = palette.page)
            }
        }
        // Keep the last choice while the bar slides away.
        var last by remember(doc) { mutableStateOf(Sentence(0, 0, 0)) }
        chosen?.let { last = it }
        AnimatedVisibility(chosen != null, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 16.dp),
            enter = slideInVertically(spring(0.6f, 450f)) { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            val on = marks.highlights.filter { it.para == last.para && it.start < last.end && it.end > last.start }
            Row(Modifier.padding(8.dp).floating(CircleShape).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                markColors.forEachIndexed { c, (name, color) ->
                    Box(Modifier.bounce(0.85f) { Library.mark(id) { it.highlight(Highlight(last.para, last.start, last.end, c)) }; chosen = null }.size(48.dp)
                        .semantics { contentDescription = "Highlight in ${name.lowercase()}" }, Alignment.Center) {
                        Box(Modifier.size(28.dp).clip(CircleShape).background(color), Alignment.Center) {
                            if (on.any { it.color == c }) Ico(R.drawable.ic_check, null, Modifier.size(16.dp), Color.Black)
                        }
                    }
                }
                if (on.isNotEmpty()) Box(Modifier.bounce(0.85f) { Library.mark(id) { it.clear(last.para, last.start, last.end) }; chosen = null }.size(48.dp), Alignment.Center) {
                    Ico(R.drawable.ic_close, "Remove highlight", Modifier.size(20.dp))
                }
            }
        }
    }
}

private val RectConverter = TwoWayConverter<Rect, AnimationVector4D>({ AnimationVector4D(it.left, it.top, it.right, it.bottom) }, { Rect(it.v1, it.v2, it.v3, it.v4) })

/** Bounding box of each line's share of characters [start, end). */
private fun TextLayoutResult.lineRects(start: Int, end: Int): List<Rect> {
    val length = layoutInput.text.length
    var e = end.coerceAtMost(length)
    while (e > start && layoutInput.text[e - 1].isWhitespace()) e--
    if (e <= start) return emptyList()
    return (getLineForOffset(start)..getLineForOffset(e - 1)).mapNotNull { line ->
        val a = maxOf(start, getLineStart(line)); val b = minOf(e, getLineEnd(line, visibleEnd = true))
        if (b <= a) return@mapNotNull null
        val first = getBoundingBox(a); val lastBox = getBoundingBox(b - 1)
        Rect(minOf(first.left, lastBox.left), getLineTop(line), maxOf(first.right, lastBox.right), getLineBottom(line))
    }
}

@Composable
private fun Paragraph(doc: Doc, index: Int, para: Para, active: Int?, size: Float, highlights: List<Highlight>, bookmarks: List<Int>,
    chosen: Sentence?, onChoose: (Sentence) -> Unit, onLayout: (TextLayoutResult) -> Unit, onTap: (Int) -> Unit) {
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val colors = palette
    val sentence = active?.let { doc.sentences.getOrNull(it) }?.takeIf { it.para == index }
    val lines = remember(sentence, layout) { val l = layout; if (sentence == null || l == null) emptyList() else l.lineRects(sentence.start, sentence.end) }
    val painted = remember(highlights, layout) {
        layout?.let { l -> highlights.map { markColors[it.color.coerceIn(markColors.indices)].second to l.lineRects(it.start, it.end) } }.orEmpty()
    }
    val picked = remember(chosen, layout) { layout?.let { l -> chosen?.let { l.lineRects(it.start, it.end) } }.orEmpty() }
    val ribbons = remember(bookmarks, layout) {
        layout?.let { l -> bookmarks.map { l.getLineForOffset(it.coerceIn(0, l.layoutInput.text.length)) }.distinct().map { (l.getLineTop(it) + l.getLineBottom(it)) / 2 } }.orEmpty()
    }
    val haptics = LocalHapticFeedback.current
    val currentHighlights by rememberUpdatedState(highlights)
    val choose by rememberUpdatedState(onChoose)
    val tap by rememberUpdatedState(onTap)
    fun sentenceAt(offset: Int) = doc.sentencesOf(index).let { r -> if (r.isEmpty()) null else r.firstOrNull { offset < doc.sentences[it].end } ?: r.last }
    val glow = remember { Animatable(0f) }
    LaunchedEffect(sentence) { if (sentence != null) { glow.snapTo(0.25f); glow.animateTo(1f, tween(260)) } else glow.snapTo(0f) }
    val word = remember { Animatable(Rect.Zero, RectConverter) }

    // The word marker glides along a line and is only redrawn, never recomposed.
    LaunchedEffect(sentence, layout) {
        val l = layout
        if (sentence == null || l == null) { word.snapTo(Rect.Zero); return@LaunchedEffect }
        Player.fraction.map { TextProcessing.wordAt(para.text, sentence, it) }.distinctUntilChanged().collect { range ->
            val r = range?.let { l.lineRects(it.first, it.last + 1).firstOrNull() }
            if (r == null) word.snapTo(Rect.Zero)
            else if (word.value.top != r.top) word.snapTo(r)
            else word.animateTo(r, tween(110, easing = FastOutSlowInEasing))
        }
    }
    LaunchedEffect(active != null, layout) { if (active != null) layout?.let(onLayout) }

    Text(para.text, Modifier.fillMaxWidth().padding(bottom = (size * 0.9f).dp, top = if (para.heading) (size * 0.7f).dp else 0.dp)
        .drawBehind {
            val inset = 2.dp.toPx(); val out = 4.dp.toPx(); val r = CornerRadius(6.dp.toPx())
            for (b in lines) drawRoundRect(colors.sentence, b.topLeft.copy(x = b.left - out, y = b.top + inset),
                androidx.compose.ui.geometry.Size(b.width + out * 2, b.height - inset * 2), r, alpha = glow.value)
            for ((color, rects) in painted) for (b in rects) drawRoundRect(color, b.topLeft.copy(y = b.top + inset),
                androidx.compose.ui.geometry.Size(b.width, b.height - inset * 2), CornerRadius(3.dp.toPx()), alpha = 0.38f)
            for (b in picked) drawRoundRect(colors.ink, b.topLeft.copy(x = b.left - out, y = b.top + inset),
                androidx.compose.ui.geometry.Size(b.width + out * 2, b.height - inset * 2), r, alpha = 0.2f)
            // A small ribbon in the margin beside each bookmarked sentence.
            for (y in ribbons) {
                val x = -16.dp.toPx(); val w = 8.dp.toPx(); val h = 6.dp.toPx()
                drawPath(Path().apply { moveTo(x, y - h); lineTo(x + w, y - h); lineTo(x + w, y + h); lineTo(x + w / 2, y + h * 0.45f); lineTo(x, y + h); close() }, colors.ink)
            }
            val w = word.value
            if (w.width > 0) drawRoundRect(colors.word, w.topLeft.copy(x = w.left - out, y = w.top + inset),
                androidx.compose.ui.geometry.Size(w.width + out * 2, w.height - inset * 2), r)
        }
        .semantics {
            onClick("Read from here") { onTap(doc.firstSentence(index)); true }
            onLongClick("Highlight") { sentenceAt(0)?.let { onChoose(doc.sentences[it]) }; true }
        }
        .pointerInput(doc, index) {
            detectTapGestures { pos ->
                val offset = layout?.getOffsetForPosition(pos) ?: return@detectTapGestures
                sentenceAt(offset)?.let(tap)
            }
        }
        // Holding picks the sentence, or the highlight already there; dragging on from there picks words instead.
        .pointerInput(doc, index) {
            var from = 0
            var origin = Offset.Zero
            var moved = false
            detectDragGesturesAfterLongPress(onDragStart = { pos ->
                val offset = layout?.getOffsetForPosition(pos) ?: return@detectDragGesturesAfterLongPress
                from = offset; origin = pos; moved = false
                val old = currentHighlights.find { offset in it.start until it.end }
                val range = old?.let { Sentence(index, it.start, it.end) } ?: sentenceAt(offset)?.let { doc.sentences[it] } ?: return@detectDragGesturesAfterLongPress
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                choose(range)
            }) { change, _ ->
                change.consume()
                if (!moved && (change.position - origin).getDistance() < viewConfiguration.touchSlop) return@detectDragGesturesAfterLongPress
                moved = true
                val to = layout?.getOffsetForPosition(change.position) ?: return@detectDragGesturesAfterLongPress
                TextProcessing.wordsBetween(para.text, from, to)?.let { choose(Sentence(index, it.first, it.last + 1)) }
            }
        },
        style = TextStyle(fontFamily = Inter, fontSize = (if (para.heading) size * 1.25f else size).sp, lineHeight = (size * 1.62f).sp, letterSpacing = (-0.012f).em,
            fontWeight = if (para.heading) FontWeight.SemiBold else FontWeight.Normal, color = colors.ink),
        onTextLayout = { layout = it })
}

@Composable
private fun rememberPdf(id: String): PdfSource? {
    val ctx = LocalContext.current.applicationContext
    val source by produceState<PdfSource?>(null, id) {
        val s = withContext(Dispatchers.IO) { runCatching { PdfSource(ctx, Library.pdf(id)) }.getOrNull() }
        value = s
        try { awaitCancellation() } finally { withContext(NonCancellable) { s?.close() } }
    }
    return source
}

@Composable
private fun PdfPage(source: PdfSource, content: Content, index: Int, width: Int, modifier: Modifier = Modifier, marks: List<Pair<Int, Box>> = emptyList()) {
    val page = source.original(content, index)
    val patches = content.patches[page].orEmpty()
    val bitmap by produceState<Bitmap?>(null, source, page, width, patches) { value = source.page(page, width, patches) }
    val b = bitmap
    val shape = RoundedCornerShape(12.dp)
    if (b != null) Image(remember(b) { b.asImageBitmap() }, "Page ${index + 1}", modifier.fillMaxWidth().floating(shape, 4.dp).clip(shape).drawWithContent {
        drawContent()
        for ((c, m) in marks) drawRect(inks[c.coerceIn(inks.indices)], Offset(m.left * size.width, m.top * size.height),
            androidx.compose.ui.geometry.Size((m.right - m.left) * size.width, (m.bottom - m.top) * size.height), blendMode = BlendMode.Multiply)
    }, contentScale = ContentScale.FillWidth)
    else Box(modifier.fillMaxWidth().aspectRatio(0.75f).clip(shape).background(Color.White))
}

/** The original pages with their highlights. Tapping one selects it and offers to read from there, print, edit or delete it. */
@Composable
private fun PdfPages(id: String, doc: Doc, marks: Marks, current: Int, picks: Int, top: Dp, bottom: Dp) {
    val src = rememberPdf(id) ?: return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val content = doc.content
    val count = src.count(content)
    var printing by remember { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    var deleting by rememberSaveable(id) { mutableStateOf<Int?>(null) }
    var editing by rememberSaveable(id) { mutableStateOf<Int?>(null) }
    var selected by rememberSaveable(id, picks) { mutableStateOf<Int?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = constraints.maxWidth
        val target = current.coerceIn(0, maxOf(0, count - 1))
        val list = rememberLazyListState(target)
        // Turn the page along with the voice, unless the reader is choosing a page.
        var shown by remember { mutableIntStateOf(target) }
        var seen by remember { mutableIntStateOf(picks) }
        LaunchedEffect(target, selected, picks) {
            if (selected == null && (target != shown || picks != seen)) { shown = target; seen = picks; list.animateScrollToItem(target) }
        }

        // The pencil sits in the page's top corner, which may be out of sight.
        val corner = with(LocalDensity.current) { 72.dp.roundToPx() }
        LaunchedEffect(selected) {
            val i = selected ?: return@LaunchedEffect
            val info = list.layoutInfo
            val y = info.visibleItemsInfo.find { it.index == i }?.offset
            if (y == null || y < 0 || y + corner > info.viewportSize.height - info.beforeContentPadding - info.afterContentPadding) list.animateScrollToItem(i)
        }

        /** Saves a changed page and lets the voice carry on in the new text. */
        fun change(failure: String, done: () -> Unit, work: suspend () -> PageChange?) {
            if (changing) return
            changing = true
            scope.launch {
                try {
                    // Once begun, a change is finished even if the reader leaves.
                    withContext(NonCancellable) {
                        val c = work()
                        if (c != null) {
                            val new = withContext(Dispatchers.IO) { Library.save(id, c) }
                            val old = Player.state.value.takeIf { it.bookId == id }?.sentence ?: Library.books.value.find { it.id == id }?.sentence ?: 0
                            val at = doc.sentences.getOrNull(old)?.let { c.rewrite.place(it.para, it.start) }
                            val sentence = (at?.let { new.sentenceAt(it.toPara, it.toStart) } ?: (new.sentences.size - 1)).coerceIn(0, maxOf(0, new.sentences.size - 1))
                            // Stay at the changed page rather than going back to the one being read.
                            shown = new.pageOf(sentence).coerceIn(0, maxOf(0, src.count(new.content) - 1))
                            Player.replace(id, new, sentence)
                            val first = src.original(new.content, 0)
                            if (first != src.original(content, 0) || new.content.patches[first] != content.patches[first]) withContext(Dispatchers.IO) {
                                runCatching { src.page(first, 480, new.content.patches[first].orEmpty())?.let { b -> Library.cover(id).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) } } }
                                    .onFailure { Log.w("Reader", "Cover not updated", it) }
                            }
                            if (!c.drawn) Toast.makeText(ctx, "Saved, but the page's picture couldn't be updated.", Toast.LENGTH_LONG).show()
                        }
                        done()
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Throwable) {
                    Log.w("Reader", "Page not changed", e)
                    Toast.makeText(ctx, failure, Toast.LENGTH_SHORT).show()
                } finally { changing = false }
            }
        }

        LazyColumn(state = list, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = top + 8.dp, bottom = bottom + 80.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(count, key = { src.original(content, it) }) { i ->
                val edge by animateDpAsState(if (selected == i) 4.dp else 0.dp, spring(0.6f, 500f), label = "edge")
                val painted by produceState(emptyList<Pair<Int, Box>>(), src, content, i, marks.highlights) { value = src.highlights(i, content, marks.highlights) }
                Box {
                    PdfPage(src, content, i, width, Modifier.bounce(0.985f) { selected = if (selected == i) null else i }
                        .then(if (edge > 0.dp) Modifier.border(edge, palette.word, RoundedCornerShape(12.dp)) else Modifier), painted)
                    androidx.compose.animation.AnimatedVisibility(selected == i, Modifier.align(Alignment.TopEnd),
                        enter = scaleIn(spring(0.5f, 500f)) + fadeIn(), exit = scaleOut() + fadeOut()) {
                        Box(Modifier.padding(12.dp).bounce(0.88f, !changing) { editing = i }.clip(CircleShape).background(palette.ink).size(48.dp), Alignment.Center) {
                            Ico(R.drawable.ic_write, "Edit the text of page ${i + 1}", Modifier.size(22.dp), palette.page)
                        }
                    }
                }
            }
        }
        // Keep the last choice while the button slides away.
        var last by remember { mutableIntStateOf(0) }
        selected?.let { last = it }
        val sentence = remember(doc, last) { doc.firstSentenceOfPage(last) }
        AnimatedVisibility(selected != null, Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 16.dp),
            enter = slideInVertically(spring(0.6f, 450f)) { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f, fill = false).padding(8.dp).bounce(enabled = sentence != null) { sentence?.let { shown = last; Player.seekTo(it, play = true) }; selected = null }
                    .clip(CircleShape).background(palette.ink).padding(start = 16.dp, end = 22.dp, top = 13.dp, bottom = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (sentence != null) Ico(R.drawable.ic_play, null, Modifier.padding(end = 6.dp).size(20.dp), palette.page)
                    Text(if (sentence != null) "Read from page ${last + 1}" else "No text from here on", maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall, color = palette.page)
                }
                Box(Modifier.bounce(0.88f, !printing) {
                    printing = true
                    scope.launch {
                        try {
                            val picture = src.forPrint(last, content, marks.highlights, inks.map { it.toArgb() }) ?: error("page not rendered")
                            val title = Library.books.value.find { it.id == id }?.title ?: "Document"
                            PrintHelper(ctx).apply { scaleMode = PrintHelper.SCALE_MODE_FIT }.printBitmap("$title - page ${last + 1}", picture)
                        } catch (e: CancellationException) { throw e }
                        catch (e: Throwable) {
                            Log.w("Reader", "Page not printed", e)
                            Toast.makeText(ctx, "This page couldn't be printed.", Toast.LENGTH_SHORT).show()
                        } finally { printing = false }
                    }
                }.clip(CircleShape).background(palette.ink).size(48.dp), Alignment.Center) {
                    if (printing) CircularProgressIndicator(Modifier.size(22.dp), palette.page, 2.dp)
                    else Ico(R.drawable.ic_print, "Print page ${last + 1}", Modifier.size(22.dp), palette.page)
                }
                // A document keeps at least one page.
                if (count > 1) Box(Modifier.padding(start = 8.dp).bounce(0.88f, !changing) { deleting = last }.clip(CircleShape).background(palette.ink).size(48.dp), Alignment.Center) {
                    if (changing && editing == null) CircularProgressIndicator(Modifier.size(22.dp), palette.page, 2.dp)
                    else Ico(R.drawable.ic_delete, "Delete page ${last + 1}", Modifier.size(22.dp), palette.page)
                }
            }
        }
        deleting?.let { i ->
            AlertDialog({ deleting = null }, title = { Text("Delete page ${i + 1}?") },
                text = { Text("The page, its text and its highlights will be removed from your library's copy. The original file isn't affected.") },
                confirmButton = { TextButton({
                    deleting = null
                    change("This page couldn't be deleted.", { selected = null }) { src.remove(i, content) }
                }) { Text("Delete") } },
                dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
        }
        editing?.let { i ->
            PageEditor(i, changing, { src.paragraphs(i, content) }, { editing = null }) { text ->
                change("Your changes couldn't be saved.", { editing = null }) {
                    src.edit(i, content, text.split('\n').map(TextProcessing::squash).filter { it.isNotEmpty() })
                }
            }
        }
    }
}

/** The text of one page, to be changed. Every line that ends with a return is a paragraph. */
@Composable
private fun PageEditor(page: Int, saving: Boolean, load: suspend () -> List<String>, onClose: () -> Unit, onSave: (String) -> Unit) {
    var before by rememberSaveable { mutableStateOf<String?>(null) }
    var field by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var failed by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (before == null) try { load().joinToString("\n\n").let { field = TextFieldValue(it); before = it } }
        catch (e: CancellationException) { throw e }
        catch (e: Throwable) { Log.w("Reader", "Page text not read", e); failed = true }
    }
    val changed = before != null && field.text != before
    val close = { if (saving) Unit else if (changed) leaving = true else onClose() }
    Dialog(close, DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 28.sp, color = palette.ink)
        Column(Modifier.fillMaxSize().background(palette.page).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(R.drawable.ic_close, "Cancel", onClick = close)
                Text("Page ${page + 1}", Modifier.weight(1f).padding(horizontal = 14.dp), style = MaterialTheme.typography.titleMedium, color = palette.ink)
                if (saving) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(24.dp), palette.ink, 2.dp)
                else if (changed) Pill(selected = true, onClick = { onSave(field.text) }) { Text("Save", style = MaterialTheme.typography.titleSmall, color = palette.page) }
            }
            if (before == null) Box(Modifier.fillMaxSize(), Alignment.Center) {
                if (failed) Text("The text of this page couldn't be read.", style = style, color = palette.muted)
                else CircularProgressIndicator(Modifier.size(32.dp), palette.ink, 2.5.dp)
            } else BasicTextField(field, { field = it }, Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp), enabled = !saving, textStyle = style,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), cursorBrush = SolidColor(palette.ink), decorationBox = { inner ->
                    if (field.text.isEmpty()) Text("This page has no text. Write some here.", style = style, color = palette.muted)
                    inner()
                })
        }
    }
    if (leaving) AlertDialog({ leaving = false }, title = { Text("Discard your changes?") },
        confirmButton = { TextButton({ leaving = false; onClose() }) { Text("Discard") } },
        dismissButton = { TextButton({ leaving = false }) { Text("Keep editing") } })
}
