package com.example.pdfreader

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val player by Player.state.collectAsStateWithLifecycle()
    val model by VoiceModel.state.collectAsStateWithLifecycle()
    var sheet by remember { mutableStateOf("") }
    fun browse(url: String) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).statusBarsPadding().navigationBarsPadding().padding(horizontal = 20.dp).padding(top = 12.dp, bottom = 32.dp)) {
        RoundButton(R.drawable.ic_back, "Back to library", onClick = onBack)
        Text("Settings", Modifier.padding(top = 20.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineLarge, color = palette.ink)

        Group("Updates") { Updates() }

        Group("Listening") {
            Line("Voice", if (model.ready) Tts.voices[player.voice].name else "Not downloaded", { if (model.ready) sheet = "voice" else VoiceModel.prompt.value = true }) {
                Orb(player.voice, 32.dp)
            }
            Line("Speed", speedLabel(player.speed), { sheet = "speed" })
        }

        Group("Appearance") { ThemeChoice() }

        Group("About") {
            Line("Source code", "github.com/tacokev/PDFReader", { browse("https://github.com/tacokev/PDFReader") })
            Line("Voices", "Supertonic 3, running on this phone with sherpa-onnx", { browse("https://github.com/supertone-inc/supertonic") })
        }
    }

    if (sheet.isNotEmpty()) ModalBottomSheet({ sheet = "" }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.card, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
        if (sheet == "voice") VoiceSheet(player) else SpeedSheet(player.speed)
    }
}

@Composable
private fun Group(title: String, content: @Composable ColumnScope.() -> Unit) {
    Text(title, Modifier.padding(top = 20.dp, bottom = 10.dp, start = 4.dp), style = MaterialTheme.typography.titleSmall, color = palette.muted)
    Column(Modifier.fillMaxWidth().floating(RoundedCornerShape(26.dp), 6.dp).animateContentSize().padding(horizontal = 18.dp, vertical = 10.dp), content = content)
}

@Composable
private fun Line(title: String, detail: String, onClick: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().bounce(0.98f, onClick = onClick).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = palette.ink)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = palette.muted)
        }
        trailing()
    }
}

@Composable
private fun Updates() {
    val ctx = LocalContext.current
    val s by Updater.state.collectAsStateWithLifecycle()
    var auto by remember { mutableStateOf(Updater.automatic(ctx)) }
    val release = s.release
    val message = when {
        s.error != null -> s.error!!
        s.checking -> "Checking…"
        s.file != null -> "Version ${release?.version} is ready to install"
        s.progress != null -> "Downloading ${release?.version} · ${(s.progress!! * 100).toInt()}%"
        release != null -> "Version ${release.version} is available · ${release.size / 1_000_000} MB"
        s.upToDate -> "You have the latest version"
        else -> "Check for a newer version"
    }
    Column(Modifier.padding(vertical = 8.dp)) {
        Text("Version ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleMedium, color = palette.ink)
        AnimatedContent(message, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "update") {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = palette.muted)
        }
        if (release != null && release.notes.isNotBlank() && s.progress == null) Text(
            remember(release) { TextProcessing.plainText(release.notes, true).joinToString("\n") { it.text } },
            Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodyMedium, color = palette.ink, maxLines = 12)
        Spacer(Modifier.height(14.dp))
        when {
            s.progress != null -> {
                val shown by animateFloatAsState(s.progress ?: 0f, tween(300), label = "bar")
                val p = palette
                Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                    drawRoundRect(p.track, cornerRadius = CornerRadius(size.height))
                    drawRoundRect(p.ink, size = Size((size.width * shown).coerceAtLeast(size.height), size.height), cornerRadius = CornerRadius(size.height))
                }
                Text("Cancel", Modifier.align(Alignment.CenterHorizontally).bounce { Updater.cancel() }.padding(12.dp), style = MaterialTheme.typography.titleSmall, color = palette.muted)
            }
            s.file != null -> PrimaryButton("Install") { Updater.install(ctx) }
            release != null -> PrimaryButton("Download update") { Updater.download(ctx) }
            else -> PrimaryButton("Check for updates", !s.checking) { Updater.check(ctx) }
        }
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Check automatically", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = palette.ink)
        Switch(auto, { auto = it; Updater.setAutomatic(ctx, it) }, colors = SwitchDefaults.colors(checkedTrackColor = palette.ink, checkedThumbColor = palette.page,
            uncheckedTrackColor = palette.chip, uncheckedThumbColor = palette.muted, uncheckedBorderColor = palette.track))
    }
}
