package com.example.pdfreader

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.update

private const val SETTINGS = "settings"

class MainActivity : ComponentActivity() {
    private var freshStart = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Library.init(this); Player.init(this)
        Appearance.init(this)
        enableEdgeToEdge()
        freshStart = savedInstanceState == null
        if (freshStart) receive(intent)
        setContent {
            ReaderTheme {
                val dark = Appearance.dark
                LaunchedEffect(dark) {
                    val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                    enableEdgeToEdge(bars, bars)
                }
                Box(Modifier.fillMaxSize().background(palette.page)) { App() }
            }
        }
    }

    @Composable
    private fun App() {
        var open by rememberSaveable { mutableStateOf<String?>(null) }
        val importing by Library.importing.collectAsStateWithLifecycle()
        val player by Player.state.collectAsStateWithLifecycle()
        val list = rememberLazyListState()
        LaunchedEffect(importing) {
            importing.finishedId?.let {
                // Don't interrupt something that is being read already.
                if (open == null || !player.playing) open = it
                else Toast.makeText(this@MainActivity, "Added to your library", Toast.LENGTH_SHORT).show()
                Library.importing.value = ImportState()
            }
        }
        LaunchedEffect(player.error) {
            player.error?.let { e ->
                Toast.makeText(this@MainActivity, e, Toast.LENGTH_LONG).show()
                Player.state.update { it.copy(error = null) }
            }
        }
        LaunchedEffect(Unit) { if (freshStart) Updater.checkInBackground(this@MainActivity) }
        // First launch: offer the voices straight away.
        LaunchedEffect(Unit) { if (freshStart && !VoiceModel.state.value.ready) VoiceModel.prompt.value = true }
        BackHandler(open != null) { open = null }
        AnimatedContent(open, transitionSpec = {
            val rise = spring<IntOffset>(dampingRatio = 0.9f, stiffness = 380f)
            if (targetState != null) (slideInVertically(rise) { it / 5 } + fadeIn(tween(220))) togetherWith (scaleOut(tween(260), 0.95f) + fadeOut(tween(180)))
            else (scaleIn(tween(260), 0.95f) + fadeIn(tween(220))) togetherWith (slideOutVertically(rise) { it / 5 } + fadeOut(tween(160)))
        }, label = "screen") { id ->
            when (id) {
                null -> LibraryScreen(importing, list, { open = SETTINGS }) { open = it }
                SETTINGS -> SettingsScreen { open = null }
                else -> ReaderScreen(id) { open = null }
            }
        }
        VoiceDownloadSheet()
        val export by AudioExport.state.collectAsStateWithLifecycle()
        val saved = export.saved
        if (saved != null || export.error != null) {
            val close = { AudioExport.state.value = ExportState() }
            AlertDialog(close, title = { Text(if (saved != null) "Audio saved" else "Couldn't save the audio") },
                text = { Text(export.error ?: "“${export.title}” is in ${AudioExport.folder} on this phone.") },
                confirmButton = { TextButton(close) { Text("OK") } },
                dismissButton = if (saved == null) null else ({ TextButton({
                    runCatching { startActivity(AudioExport.view(saved)) }
                        .onFailure { Toast.makeText(this@MainActivity, "No app was found to play it.", Toast.LENGTH_SHORT).show() }
                    close()
                }) { Text("Play") } }))
        }
        importing.error?.let { e ->
            AlertDialog({ Library.importing.value = ImportState() }, title = { Text("Couldn't add that") }, text = { Text(e) },
                confirmButton = { TextButton({ Library.importing.value = ImportState() }) { Text("OK") } })
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    /** Files and links shared to, or opened with, this app. */
    private fun receive(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let(Library::importUri)
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
                when {
                    stream != null -> Library.importUri(stream)
                    text.isNullOrEmpty() -> Unit
                    Regex("""https?://\S+""", RegexOption.IGNORE_CASE).matches(text) -> Library.importUrl(text)
                    else -> Library.importText(intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty(), text)
                }
            }
        }
    }
}
