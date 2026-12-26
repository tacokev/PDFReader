package com.example.pdfreader

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Offers to save the whole document or the current chapter as audio, or shows how far that has got. */
@Composable
fun ExportSheet(book: Book, done: () -> Unit) {
    val ctx = LocalContext.current
    val export by AudioExport.state.collectAsStateWithLifecycle()
    val player by Player.state.collectAsStateWithLifecycle()
    var failed by remember(book.id) { mutableStateOf(false) }
    val doc by produceState(player.doc.takeIf { player.bookId == book.id }, book.id) {
        if (value == null) try { value = withContext(Dispatchers.IO) { Library.load(book) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    // Progress also shows as a notification where that is allowed; the export runs either way.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(export.running) { if (export.running) started = true else if (started) done() }

    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 32.dp)) {
        SheetTitle(if (export.running) "Saving audio" else "Save audio")
        val d = doc
        when {
            export.running -> {
                Text(export.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, color = palette.ink)
                ExportProgress(export, Modifier.padding(vertical = 14.dp))
                Text("You can close this and keep using your phone.", Modifier.padding(bottom = 20.dp), style = MaterialTheme.typography.bodyMedium, color = palette.muted)
                PrimaryButton("Cancel") { AudioExport.cancel() }
            }
            failed -> Text("This document couldn't be loaded.", color = palette.muted)
            d == null -> Orb(player.voice, 40.dp, active = true, modifier = Modifier.align(Alignment.CenterHorizontally))
            else -> {
                Text("Makes an audio file in ${AudioExport.folder} that any player can open, read by ${Tts.voices[player.voice].name} at normal speed. Long documents take a while.",
                    Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium, color = palette.muted)
                fun save(range: IntRange, title: String) {
                    if (Build.VERSION.SDK_INT >= 33 && VoiceModel.state.value.ready &&
                        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                    AudioExport.start(ctx, book, d, range, title)
                }
                val chapter = d.sentences.getOrNull(book.sentence)?.let { d.chapterOf(it.para) } ?: -1
                Choice("Whole document", d, d.sentences.indices) { save(it, book.title) }
                d.content.chapters.getOrNull(chapter)?.let { c ->
                    Choice("Current chapter: ${c.title}", d, d.sentencesOfChapter(chapter)) { save(it, "${book.title} - ${c.title}") }
                }
            }
        }
    }
}

@Composable
private fun Choice(name: String, doc: Doc, range: IntRange, onPick: (IntRange) -> Unit) {
    if (range.isEmpty()) return
    val seconds = AudioExport.seconds(doc, range)
    val minutes = Math.round(seconds / 60)
    val length = when { minutes >= 60 -> "${minutes / 60}h ${minutes % 60}m"; minutes >= 1 -> "$minutes min"; else -> "under a minute" }
    Row(Modifier.fillMaxWidth().bounce(0.98f) { onPick(range) }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium, color = palette.ink)
            Text("About $length · ${maxOf(1, AudioExport.bytes(seconds) / 1_000_000)} MB", Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium, color = palette.muted)
        }
        Ico(R.drawable.ic_download, null, Modifier.size(22.dp))
    }
}

@Composable
fun ExportProgress(export: ExportState, modifier: Modifier = Modifier) {
    val progress = export.progress ?: 1f
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        LinearProgressIndicator({ progress }, Modifier.weight(1f), palette.ink, palette.track)
        val left = export.left?.let { s -> if (s >= 3600) " · ${s / 3600}h ${s / 60 % 60}m left" else " · ${maxOf(1, (s + 30) / 60)} min left" }.orEmpty()
        Text("${(progress * 100).toInt()}%$left", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.labelMedium, color = palette.muted)
    }
}

/** The export's place in the library list, so that it can be followed and stopped from there. */
@Composable
fun ExportCard(export: ExportState, modifier: Modifier) {
    Row(modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth().floating(RoundedCornerShape(24.dp)).padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Saving audio: ${export.title}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall, color = palette.ink)
            ExportProgress(export, Modifier.padding(top = 6.dp))
        }
        Box(Modifier.bounce(0.85f) { AudioExport.cancel() }.size(48.dp), Alignment.Center) { Ico(R.drawable.ic_close, "Cancel saving audio", Modifier.size(18.dp), palette.muted) }
    }
}
