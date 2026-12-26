package com.example.pdfreader

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File

/** The ways to add something; [write] and [link] open a sheet. */
private class Adder(val file: () -> Unit, val scan: () -> Unit, val write: () -> Unit, val link: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(importing: ImportState, list: LazyListState, onSettings: () -> Unit, onOpen: (String) -> Unit) {
    val books by Library.books.collectAsStateWithLifecycle()
    val loaded by Library.loaded.collectAsStateWithLifecycle()
    val player by Player.state.collectAsStateWithLifecycle()
    val export by AudioExport.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var sheet by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var photo by rememberSaveable { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { it.forEach(Library::importUri) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok -> if (ok) photo?.let(Library::importUri) }
    val add = Adder(
        file = { sheet = ""; picker.launch(arrayOf("*/*")) },
        scan = {
            sheet = ""
            val dir = File(ctx.cacheDir, "scans").apply { mkdirs() }
            val name = "Scan ${java.text.SimpleDateFormat("d MMM HH.mm.ss", java.util.Locale.getDefault()).format(java.util.Date())}.jpg"
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", File(dir, name))
            photo = uri
            runCatching { camera.launch(uri) }.onFailure { Library.importing.value = ImportState(error = "No camera app was found.") }
        },
        write = { sheet = "write" }, link = { sheet = "link" })

    val recent = remember(books) { books.sortedByDescending { it.opened } }
    val shown = remember(recent, query) { recent.filter { it.title.contains(query.trim(), ignoreCase = true) } }
    val resume = recent.firstOrNull { it.sentence > 0 && it.progress < 1f }
    val current = books.find { it.id == player.bookId }
    val scrolled by remember { derivedStateOf { list.firstVisibleItemIndex > 1 } }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 20.dp,
            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 120.dp)) {
            item(key = "title") {
                val update by Updater.state.collectAsStateWithLifecycle()
                Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Listen to anything", Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge.copy(fontSize = 33.sp), color = palette.ink, maxLines = 1)
                    Box {
                        RoundButton(R.drawable.ic_settings, if (update.release != null) "Settings, update available" else "Settings", onClick = onSettings)
                        if (update.release != null) Box(Modifier.align(Alignment.TopEnd).size(13.dp).clip(CircleShape).background(palette.word))
                    }
                }
            }
            item(key = "add") { AddTiles(add) }
            if (importing.message != null) item(key = "import") {
                Row(Modifier.animateItem().padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth().floating(RoundedCornerShape(24.dp)).padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Orb(6, 36.dp, active = true)
                    AnimatedContent(importing.message, Modifier.padding(start = 14.dp), transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "status") {
                        Text(it, style = MaterialTheme.typography.titleSmall, color = palette.ink)
                    }
                }
            }
            if (export.running) item(key = "export") { ExportCard(export, Modifier.animateItem()) }
            if (resume != null && query.isBlank()) {
                item(key = "resume-title") { Section("Continue listening", Modifier.animateItem()) }
                item(key = "resume") {
                    ResumeCard(resume, player.playing && player.bookId == resume.id, Modifier.animateItem()) { onOpen(resume.id) }
                }
            }
            if (books.isNotEmpty()) item(key = "library-title") { Section("Your library", Modifier.animateItem()) }
            if (books.size > 5) item(key = "search") { SearchField(query) { query = it } }
            items(shown, key = { it.id }) { BookRow(it, Modifier.animateItem()) { onOpen(it.id) } }
            if (books.isNotEmpty() && shown.isEmpty()) item(key = "none") {
                Text("Nothing matches “${query.trim()}”.", Modifier.padding(20.dp), color = palette.muted, style = MaterialTheme.typography.bodyLarge)
            }
            if (loaded && books.isEmpty() && importing.message == null) item(key = "empty") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 64.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Orb(1, 72.dp, active = true)
                    Text("Your library is empty", Modifier.padding(top = 24.dp, bottom = 6.dp), style = MaterialTheme.typography.titleLarge, color = palette.ink)
                    Text("Add a document, book or article and press play.", color = palette.muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }

        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp), horizontalAlignment = Alignment.End) {
            AnimatedVisibility(scrolled, enter = scaleIn(spring(0.55f, 500f)) + fadeIn(), exit = scaleOut() + fadeOut()) {
                Box(Modifier.padding(bottom = 12.dp).bounce(0.88f) { sheet = "add" }.size(56.dp).clip(CircleShape).background(palette.ink), Alignment.Center) {
                    Ico(R.drawable.ic_add, "Add", tint = palette.page)
                }
            }
            // Remember the last book so the bar still has content while it slides away.
            var last by remember { mutableStateOf(current) }
            if (current != null) last = current
            AnimatedVisibility(current != null, enter = slideInVertically(spring(0.75f, 400f)) { it * 2 } + fadeIn(), exit = slideOutVertically { it * 2 } + fadeOut()) {
                last?.let { MiniPlayer(it, player) { onOpen(it.id) } }
            }
        }
    }

    if (sheet.isNotEmpty()) ModalBottomSheet({ sheet = "" }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.card, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
        AnimatedContent(sheet, Modifier.fillMaxWidth(), label = "sheet") { mode ->
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 28.dp)) {
                when (mode) {
                    "write" -> WriteForm { title, text -> Library.importText(title, text); sheet = "" }
                    "link" -> LinkForm { Library.importUrl(it); sheet = "" }
                    "add" -> { SheetTitle("Upload content"); AddTiles(add, 0) }
                }
            }
        }
    }
}

@Composable
private fun AddTiles(add: Adder, side: Int = 20) {
    Row(Modifier.fillMaxWidth().padding(horizontal = side.dp, vertical = 24.dp), Arrangement.spacedBy(10.dp)) {
        listOf(Triple(R.drawable.ic_doc, "PDF & docs", add.file), Triple(R.drawable.ic_scan, "Scan text", add.scan),
            Triple(R.drawable.ic_write, "Write text", add.write), Triple(R.drawable.ic_link, "Paste link", add.link)).forEach { (icon, label, go) ->
            Column(Modifier.weight(1f).bounce(0.92f, onClick = go), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(60.dp).floating(CircleShape), Alignment.Center) { Ico(icon, null) }
                Text(label, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.labelMedium, color = palette.ink, maxLines = 1)
            }
        }
    }
}

@Composable
private fun Section(text: String, modifier: Modifier) =
    Text(text, modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 12.dp), style = MaterialTheme.typography.titleLarge, color = palette.ink)

@Composable
fun SheetTitle(text: String) = Text(text, Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.headlineSmall, color = palette.ink)

private fun status(book: Book) = when {
    book.sentence == 0 -> "Not started"
    book.progress >= 1f -> "Finished"
    book.progress < 0.01f -> "Just started"
    else -> "${(book.progress * 100).toInt()}%"
}

@Composable
private fun ResumeCard(book: Book, playing: Boolean, modifier: Modifier, onOpen: () -> Unit) {
    Row(modifier.padding(horizontal = 20.dp).padding(bottom = 16.dp).fillMaxWidth().bounce(0.97f, onClick = onOpen)
        .floating(RoundedCornerShape(28.dp)).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(book, 84.dp)
        Column(Modifier.weight(1f).padding(start = 18.dp)) {
            Text(book.title, style = MaterialTheme.typography.titleMedium, color = palette.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${book.kind} · ${status(book)}", Modifier.padding(top = 4.dp, bottom = 14.dp), style = MaterialTheme.typography.bodyMedium, color = palette.muted)
            Row(Modifier.clip(CircleShape).background(palette.ink).padding(start = 12.dp, end = 18.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Ico(if (playing) R.drawable.ic_pause else R.drawable.ic_play, null, Modifier.size(18.dp), palette.page)
                Text(if (playing) "Now playing" else "Resume", Modifier.padding(start = 6.dp), style = MaterialTheme.typography.titleSmall, color = palette.page)
            }
        }
    }
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit) {
    val style = MaterialTheme.typography.bodyLarge.copy(color = palette.ink)
    BasicTextField(value, onChange, Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp).fillMaxWidth(), textStyle = style, singleLine = true,
        cursorBrush = SolidColor(palette.ink), decorationBox = { field ->
            Box(Modifier.clip(CircleShape).background(palette.chip).padding(horizontal = 18.dp, vertical = 12.dp)) {
                if (value.isEmpty()) Text("Search your library", style = style, color = palette.muted)
                field()
            }
        })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookRow(book: Book, modifier: Modifier, onOpen: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().bounce(0.98f, onClick = onOpen).padding(start = 20.dp, end = 8.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(book, 52.dp)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(book.title, style = MaterialTheme.typography.titleMedium, color = palette.ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text("${book.kind} · ${status(book)}", Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = palette.muted)
        }
        Box {
            IconButton({ menu = true }) { Ico(R.drawable.ic_more, "Options for ${book.title}", tint = palette.muted) }
            DropdownMenu(menu, { menu = false }, shape = RoundedCornerShape(20.dp), containerColor = palette.card) {
                DropdownMenuItem({ Text("Save audio") }, { menu = false; saving = true })
                DropdownMenuItem({ Text("Rename") }, { menu = false; renaming = true })
                DropdownMenuItem({ Text("Delete") }, { menu = false; deleting = true })
            }
        }
    }
    if (saving) ModalBottomSheet({ saving = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.card, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) { ExportSheet(book) { saving = false } }
    if (renaming) {
        var name by remember { mutableStateOf(book.title) }
        AlertDialog({ renaming = false }, title = { Text("Rename") }, text = { Field(name, "Title") { name = it } },
            confirmButton = { TextButton({ Library.change(book.id) { it.copy(title = name.trim()) }; renaming = false }, enabled = name.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton({ renaming = false }) { Text("Cancel") } })
    }
    if (deleting) AlertDialog({ deleting = false }, title = { Text("Delete from library?") },
        text = { Text("“${book.title}” and your place in it will be removed. The original file isn't affected.") },
        confirmButton = { TextButton({
            deleting = false
            if (Player.state.value.bookId == book.id) Player.close()
            if (AudioExport.state.value.let { it.running && it.bookId == book.id }) AudioExport.cancel()
            Library.delete(book.id)
        }) { Text("Delete") } },
        dismissButton = { TextButton({ deleting = false }) { Text("Cancel") } })
}

@Composable
private fun MiniPlayer(book: Book, player: PlayState, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth().bounce(0.98f, onClick = onOpen).floating(CircleShape, 18.dp).padding(start = 10.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Orb(player.voice, 42.dp, player.playing)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(book.title, style = MaterialTheme.typography.titleSmall, color = palette.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${Tts.voices[player.voice].name} · ${status(book)}", style = MaterialTheme.typography.bodySmall, color = palette.muted)
        }
        Box(Modifier.bounce(0.85f, onClick = Player::toggle).size(46.dp), Alignment.Center) { PlayIcon(player.playing, 28.dp) }
        Box(Modifier.bounce(0.85f, onClick = Player::close).size(46.dp), Alignment.Center) { Ico(R.drawable.ic_close, "Close player", Modifier.size(20.dp), palette.muted) }
    }
}

@Composable
private fun Field(value: String, hint: String, modifier: Modifier = Modifier, single: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(value, onChange, modifier.fillMaxWidth(), placeholder = { Text(hint, color = palette.muted) }, singleLine = single, shape = RoundedCornerShape(20.dp),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = palette.ink, unfocusedBorderColor = palette.track, cursorColor = palette.ink))
}

@Composable
private fun WriteForm(onAdd: (String, String) -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    Column(Modifier.imePadding(), Arrangement.spacedBy(12.dp)) {
        Text("Write text", style = MaterialTheme.typography.headlineSmall, color = palette.ink)
        Field(title, "Title (optional)") { title = it }
        Field(text, "Type or paste something to hear it", Modifier.heightIn(min = 160.dp, max = 300.dp), false) { text = it }
        PrimaryButton("Listen", text.isNotBlank()) { onAdd(title.trim(), text) }
    }
}

@Composable
private fun LinkForm(onAdd: (String) -> Unit) {
    var link by rememberSaveable { mutableStateOf("") }
    Column(Modifier.imePadding(), Arrangement.spacedBy(12.dp)) {
        Text("Paste link", style = MaterialTheme.typography.headlineSmall, color = palette.ink)
        Field(link, "example.com/article") { link = it }
        PrimaryButton("Fetch page", '.' in link.trim()) { onAdd(link) }
    }
}
