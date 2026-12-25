package com.example.pdfreader

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun Ico(id: Int, label: String?, modifier: Modifier = Modifier, tint: Color = palette.ink) = Icon(painterResource(id), label, modifier, tint)

/** Clickable that springs down slightly while pressed. */
fun Modifier.bounce(scale: Float = 0.95f, enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) scale else 1f, spring(dampingRatio = 0.5f, stiffness = 600f), label = "press")
    graphicsLayer { scaleX = s; scaleY = s }.clickable(source, null, enabled, role = Role.Button, onClick = onClick)
}

fun Modifier.floating(shape: Shape, elevation: Dp = 10.dp): Modifier = composed {
    val p = palette
    shadow(elevation, shape, ambientColor = p.shadow, spotColor = p.shadow).background(p.card, shape)
}

@Composable
fun RoundButton(icon: Int, label: String, modifier: Modifier = Modifier, size: Dp = 46.dp, onClick: () -> Unit) {
    Box(modifier.bounce(0.88f, onClick = onClick).size(size).floating(CircleShape), Alignment.Center) { Ico(icon, label, Modifier.size(size * 0.46f)) }
}

@Composable
fun Pill(modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    val p = palette
    val color by androidx.compose.animation.animateColorAsState(if (selected) p.ink else p.chip, label = "pill")
    Row(modifier.bounce(onClick = onClick).clip(CircleShape).background(color).heightIn(min = 40.dp).padding(horizontal = 16.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically, content = content)
}

@Composable
fun PrimaryButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val p = palette
    Box(Modifier.fillMaxWidth().bounce(0.97f, enabled, onClick).clip(CircleShape).background(if (enabled) p.ink else p.track).height(54.dp), Alignment.Center) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = p.page)
    }
}

/** Play and pause that swap with a springy pop. */
@Composable
fun PlayIcon(playing: Boolean, size: Dp) {
    AnimatedContent(playing, transitionSpec = {
        (scaleIn(spring(0.5f, 500f), 0.4f) + fadeIn(tween(120))) togetherWith (scaleOut(tween(120), 0.4f) + fadeOut(tween(100)))
    }, label = "play") { Ico(if (it) R.drawable.ic_pause else R.drawable.ic_play, if (it) "Pause" else "Play", Modifier.size(size)) }
}

private val orbs = listOf(
    listOf(0xFFFF7A4D, 0xFFFFC2A1, 0xFFE8431F), listOf(0xFFB14BFF, 0xFFF3C6FF, 0xFF6A1BD1), listOf(0xFFFF5FA2, 0xFFFFD3E4, 0xFFD6246E),
    listOf(0xFFFFB347, 0xFFFFE9B8, 0xFFE57A00), listOf(0xFF8E7BFF, 0xFFDAD4FF, 0xFF3F2BC4), listOf(0xFF12B5A6, 0xFFB5F5DC, 0xFF04695F),
    listOf(0xFF2AA8FF, 0xFFC4ECFF, 0xFF0B4FC2), listOf(0xFF5AC85A, 0xFFDDF7C0, 0xFF1C7A3C), listOf(0xFFE5484D, 0xFFFFC9BD, 0xFF8E1020),
    listOf(0xFF00C2D7, 0xFFC9FBFF, 0xFF075E8C),
).map { l -> l.map { Color(it) } }

/** The glossy gradient disc that stands for a voice; it turns while the voice is speaking. */
@Composable
fun Orb(voice: Int, size: Dp, active: Boolean = false, modifier: Modifier = Modifier) {
    val angle = remember { Animatable(voice * 47f) }
    LaunchedEffect(active) { while (active) angle.animateTo(angle.value + 360f, tween(5000, easing = LinearEasing)) }
    val pulse by animateFloatAsState(if (active) 1.06f else 1f, spring(0.4f, 200f), label = "orb")
    val (base, light, deep) = orbs[voice % orbs.size]
    Canvas(modifier.size(size).graphicsLayer { scaleX = pulse; scaleY = pulse }.clip(CircleShape)) {
        rotate(angle.value) {
            drawRect(Brush.sweepGradient(listOf(base, light, base, deep, light, deep, base, light, base)), Offset(-size.toPx(), -size.toPx()), Size(size.toPx() * 3, size.toPx() * 3))
        }
        val r = this.size.minDimension / 2
        drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.55f), Color.Transparent), Offset(r * 0.65f, r * 0.55f), r * 0.9f))
        drawCircle(Brush.radialGradient(0.7f to Color.Transparent, 1f to deep.copy(alpha = 0.45f)))
    }
}

/** Soft pastel artwork for documents without a cover. */
@Composable
fun Cover(book: Book, width: Dp, modifier: Modifier = Modifier) {
    val bitmap by produceState<ImageBitmap?>(null, book.id) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(Library.cover(book.id).path)?.asImageBitmap() }
    }
    val shape = RoundedCornerShape(width * 0.09f)
    Box(modifier.size(width, width * 1.4f).shadow(6.dp, shape, ambientColor = palette.shadow, spotColor = palette.shadow).clip(shape)) {
        val (base, light, _) = orbs[(book.id.hashCode() and 0x7fffffff) % orbs.size]
        Canvas(Modifier.fillMaxSize()) {
            drawRect(light)
            drawRect(Brush.radialGradient(listOf(base.copy(alpha = 0.8f), Color.Transparent), Offset(size.width * 0.9f, size.height * 0.15f), size.height * 0.6f))
            drawRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.8f), Color.Transparent), Offset(0f, size.height * 0.5f), size.height * 0.5f))
        }
        if (width > 50.dp) Text(book.title, Modifier.padding(width * 0.1f), color = Color(0xFF161616), maxLines = 4, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = (width.value * 0.125f).sp, lineHeight = (width.value * 0.155f).sp))
        bitmap?.let { b ->
            val alpha = remember { Animatable(0f) }
            LaunchedEffect(Unit) { alpha.animateTo(1f, tween(250)) }
            Image(b, null, Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha.value }, contentScale = ContentScale.Crop)
        }
    }
}

/** Thin bar that thickens while dragged. [onChange] reports the drag; [onDone] commits it. */
@Composable
fun ThinSlider(value: Float, label: String, modifier: Modifier = Modifier, thumb: Boolean = false, onChange: (Float) -> Unit, onDone: () -> Unit) {
    val p = palette
    var held by remember { mutableStateOf(false) }
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    val thick by animateDpAsState(if (held) 12.dp else 6.dp, spring(0.6f, 500f), label = "bar")
    val shown by animateFloatAsState(value.coerceIn(0f, 1f), if (held) snap() else spring(stiffness = 300f), label = "value")
    Canvas(modifier.fillMaxWidth().height(36.dp)
        .semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(value.coerceIn(0f, 1f), 0f..1f)
            setProgress { change(it.coerceIn(0f, 1f)); done(); true }
        }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume(); held = true
                change((down.position.x / size.width).coerceIn(0f, 1f))
                try {
                    while (true) {
                        val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (!c.pressed) break
                        c.consume()
                        change((c.position.x / size.width).coerceIn(0f, 1f))
                    }
                } finally { held = false; done() }
            }
        }) {
        val h = thick.toPx(); val y = (size.height - h) / 2; val r = CornerRadius(h / 2)
        drawRoundRect(p.track, Offset(0f, y), Size(size.width, h), r)
        drawRoundRect(p.ink, Offset(0f, y), Size((size.width * shown).coerceAtLeast(h), h), r)
        if (thumb) drawCircle(p.ink, 9.dp.toPx(), Offset((size.width * shown).coerceIn(9.dp.toPx(), size.width - 9.dp.toPx()), size.height / 2))
    }
}

/** Offers the one-time voice download. Closing the sheet leaves a running download going. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoiceDownloadSheet() {
    val show by VoiceModel.prompt.collectAsStateWithLifecycle()
    val model by VoiceModel.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    LaunchedEffect(model.ready) { if (model.ready) VoiceModel.prompt.value = false }
    if (!show || model.ready) return
    ModalBottomSheet({ VoiceModel.prompt.value = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.card, shape = RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.padding(vertical = 12.dp), Arrangement.spacedBy((-14).dp)) { listOf(0, 5, 2, 6, 3).forEach { Orb(it, 52.dp, model.downloading) } }
            Text("Get the voices", Modifier.padding(top = 14.dp, bottom = 8.dp), style = MaterialTheme.typography.headlineSmall, color = palette.ink)
            Text(model.error ?: "Download 10 voices once (${VoiceModel.megabytes} MB). After that, reading aloud works offline.",
                Modifier.padding(bottom = 22.dp), style = MaterialTheme.typography.bodyLarge, color = palette.muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (model.downloading) {
                val shown by animateFloatAsState(model.progress, tween(400), label = "download")
                val p = palette
                Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                    drawRoundRect(p.track, cornerRadius = CornerRadius(size.height))
                    drawRoundRect(p.ink, size = Size((size.width * shown).coerceAtLeast(size.height), size.height), cornerRadius = CornerRadius(size.height))
                }
                Text("${(model.progress * 100).toInt()}%", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall, color = palette.ink)
                Text("Pause", Modifier.bounce { VoiceModel.cancel() }.padding(12.dp), style = MaterialTheme.typography.titleSmall, color = palette.muted)
            } else {
                PrimaryButton(if (model.progress > 0f) "Continue download" else "Download voices") { VoiceModel.download(ctx) }
                Text("Not now", Modifier.padding(top = 6.dp).bounce { VoiceModel.prompt.value = false }.padding(12.dp), style = MaterialTheme.typography.titleSmall, color = palette.muted)
            }
        }
    }
}
