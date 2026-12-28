package me.shedaniel.nicochannel.feature.player

import android.view.TextureView
import kotlin.math.abs
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.model.VideoQuality
import me.shedaniel.nicochannel.feature.player.PlayerKeyHandler.Action

@Composable
internal fun Modifier.playerInsets(insets: WindowInsets = WindowInsets.safeDrawing) = windowInsetsPadding(insets)

internal const val CONTROL_SCRIM_ALPHA = .68f

@Composable
internal fun formatTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) stringResource(R.string.player_hours, seconds / 3600, seconds / 60 % 60, seconds % 60)
    else stringResource(R.string.player_minutes, seconds / 60, seconds % 60)
}

internal enum class PlayerSwipe { ENTER_FULLSCREEN, EXIT_FULLSCREEN, MINIMIZE }

internal fun classifySwipe(dx: Float, dy: Float, threshold: Float, full: Boolean, pip: Boolean): PlayerSwipe? =
    when {
        pip || abs(dy) < threshold || abs(dy) <= abs(dx) * 1.25f -> null
        dy < 0 -> if (full) null else PlayerSwipe.ENTER_FULLSCREEN
        full -> PlayerSwipe.EXIT_FULLSCREEN
        else -> PlayerSwipe.MINIMIZE
    }

@Composable
internal fun Modifier.playerSwipes(full: Boolean, onDrag: (Float) -> Unit, onSwipe: (PlayerSwipe) -> Unit): Modifier {
    val swipe by rememberUpdatedState(onSwipe)
    val drag by rememberUpdatedState(onDrag)
    // Main pass runs after HUD children and before the outer tap detector.
    return pointerInput(full) {
        val threshold = 56.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown()
            var vertical = false
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    val delta = change.position - down.position
                    if (!vertical && delta.getDistance() > viewConfiguration.touchSlop) {
                        if (abs(delta.y) <= abs(delta.x) * 1.25f) {
                            // Leave horizontal motion to the slider. Cancel only an unclaimed tap.
                            var pointer = change
                            while (pointer.pressed && !pointer.isConsumed) {
                                pointer = awaitPointerEvent().changes.singleOrNull() ?: break
                            }
                            if (!pointer.pressed && !pointer.isConsumed) pointer.consume()
                            break
                        }
                        vertical = true
                    }
                    if (vertical) {
                        change.consume()
                        drag(delta.y.coerceIn(if (full) 0f else -threshold, threshold) * .28f)
                        if (!change.pressed) {
                            classifySwipe(delta.x, delta.y, threshold, full, pip = false)?.let(swipe)
                        }
                    }
                    if (!change.pressed) break
                }
            } finally {
                drag(0f)
            }
        }
    }
}

@Composable
internal fun PlayerControls(
    ui: PlaybackUi, controller: PlayerController, full: Boolean, pip: PipHelper,
    onDrag: (Float) -> Unit, onSwipe: (PlayerSwipe) -> Unit,
    interacting: Int, action: (Action) -> Unit, title: String, onBack: (() -> Unit)?,
) {
    val state = ui.player
    var visible by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf("") }
    var seek by remember { mutableStateOf<Float?>(null) }
    val scroll = rememberScrollState()
    val currentAction by rememberUpdatedState(action)
    val controlsLabel = stringResource(R.string.player_controls)
    var skipDirection by remember { mutableStateOf<Action?>(null) }
    var skipCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(skipCount) {
        if (skipDirection != null) {
            delay(500)
            skipDirection = null
        }
    }
    var touching by remember { mutableStateOf(false) }
    LaunchedEffect(interacting, state.isPlaying) { visible = true }
    LaunchedEffect(visible, interacting, touching, menu, seek, state.isPlaying) {
        if (visible && !touching && menu.isEmpty() && seek == null && state.isPlaying) {
            delay(3000)
            visible = false
        }
    }
    Box(
        Modifier.fillMaxSize()
            // Observe presses without consuming gestures handled by the HUD or its scroll container.
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touching = true
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                        } while (event.changes.any { it.pressed })
                    } finally {
                        touching = false
                    }
                }
            }
            .semantics { onClick(controlsLabel) { visible = !visible; true } }
            .pointerInput(controller) {
                detectTapGestures(
                    onTap = { visible = !visible },
                    onDoubleTap = { position ->
                        if (controller.player.isCurrentMediaItemSeekable) {
                            val direction = if (position.x < size.width / 2f) Action.REWIND else Action.FORWARD
                            currentAction(direction)
                            skipDirection = direction
                            skipCount++
                        }
                    },
                )
            }
            .playerSwipes(full, onDrag, onSwipe),
        contentAlignment = Alignment.Center,
    ) {
        if (state.isBuffering && !visible) CircularProgressIndicator(color = Color.White)
        AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
            CompositionLocalProvider(LocalContentColor provides Color.White) {
                val edge = Color.Black.copy(alpha = CONTROL_SCRIM_ALPHA)
                Column(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to edge, .19f to edge, .45f to Color.Transparent,
                    .55f to Color.Transparent, .81f to edge, 1f to edge)).playerInsets()
                    .verticalScroll(scroll, enabled = scroll.maxValue > 0),
                    verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (onBack != null) Control(ImageVector.vectorResource(R.drawable.ic_arrowback), stringResource(R.string.back), onBack)
                        Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                        Control(if (state.danmaku.enabled) ImageVector.vectorResource(R.drawable.ic_subtitles) else ImageVector.vectorResource(R.drawable.ic_subtitlesoff),
                            if (state.danmaku.enabled) stringResource(R.string.player_hide) else stringResource(R.string.player_show)) { action(Action.DANMAKU) }
                        Box {
                            Control(ImageVector.vectorResource(R.drawable.ic_speed), stringResource(R.string.player_speed, ui.speed)) { menu = "speed" }
                            DropdownMenu(menu == "speed", { menu = "" }) {
                                for (speed in listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)) {
                                    DropdownMenuItem({ OptionLabel(stringResource(R.string.player_speed_option, speed), ui.speed == speed) }, {
                                        controller.speed(speed)
                                        menu = ""
                                    })
                                }
                            }
                        }
                        Box {
                            Control(ImageVector.vectorResource(R.drawable.ic_highquality), stringResource(R.string.player_quality)) { menu = "quality" }
                            DropdownMenu(menu == "quality", { menu = "" }) {
                                for (quality in listOf(VideoQuality.AUTO, VideoQuality.P1080, VideoQuality.P720,
                                    VideoQuality.P480, VideoQuality.P360, null)) {
                                    val label = when (quality) {
                                        null -> stringResource(R.string.player_audio)
                                        VideoQuality.AUTO -> stringResource(R.string.player_auto)
                                        else -> stringResource(R.string.resolution, quality.name.drop(1).toInt())
                                    }
                                    val selected = if (ui.audioOnly) quality == null else quality == ui.quality
                                    DropdownMenuItem({ OptionLabel(label, selected) }, {
                                        controller.quality(quality ?: VideoQuality.AUTO, quality == null)
                                        menu = ""
                                    })
                                }
                            }
                        }
                        if (pip.supported) Control(ImageVector.vectorResource(R.drawable.ic_pictureinpicturealt), stringResource(R.string.player_pip)) { pip.enter() }

                    }
                    Row(Modifier.background(Color.Black.copy(alpha = .5f), CircleShape).padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Control(ImageVector.vectorResource(R.drawable.ic_replay10), stringResource(R.string.player_rewind)) { action(Action.REWIND) }
                        if (state.isBuffering) Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(Modifier.size(30.dp), color = Color.White, strokeWidth = 3.dp)
                        } else FilledIconButton({ action(Action.PLAY_PAUSE) }, Modifier.size(56.dp),
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = Color.Black)) {
                            Icon(if (state.isPlaying) ImageVector.vectorResource(R.drawable.ic_pause) else ImageVector.vectorResource(R.drawable.ic_playarrow),
                                if (state.isPlaying) stringResource(R.string.player_pause) else stringResource(R.string.player_play), Modifier.size(32.dp))
                        }
                        Control(ImageVector.vectorResource(R.drawable.ic_forward10), stringResource(R.string.player_forward)) { action(Action.FORWARD) }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            if (state.isLive) {
                                Text(stringResource(R.string.live), Modifier.padding(8.dp).background(Color(0xFFD51939), CircleShape)
                                    .padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                            } else {
                                SeekBar(state, seek, { seek = it }, controller.player::seekTo)
                            }
                        }
                        Control(if (full) ImageVector.vectorResource(R.drawable.ic_fullscreenexit) else ImageVector.vectorResource(R.drawable.ic_fullscreen),
                            if (full) stringResource(R.string.player_exit_full) else stringResource(R.string.player_full)) { action(Action.FULLSCREEN) }
                    }
                }
                seek?.let { target ->
                    SeekPreview(controller, target.toLong(), state.durationMs ?: 1L)
                }
            }
        }
        for (direction in listOf(Action.REWIND, Action.FORWARD)) {
            val forward = direction == Action.FORWARD
            AnimatedVisibility(
                visible = skipDirection == direction,
                modifier = Modifier.align(if (forward) AbsoluteAlignment.CenterRight else AbsoluteAlignment.CenterLeft),
                enter = fadeIn(), exit = fadeOut(),
            ) {
                Column(Modifier.padding(horizontal = 16.dp).background(Color.Black.copy(alpha = .55f), CircleShape)
                    .padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(ImageVector.vectorResource(if (forward) R.drawable.ic_forward10 else R.drawable.ic_replay10),
                        null, tint = Color.White)
                    Text(stringResource(if (forward) R.string.skip_forward else R.string.skip_back),
                        color = Color.White, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun SeekPreview(controller: PlayerController, target: Long, duration: Long) {
    var decoder by remember(controller) { mutableStateOf<ExoPlayer?>(null) }
    var ready by remember(controller) { mutableStateOf(false) }
    val current by rememberUpdatedState(target)
    LaunchedEffect(controller) {
        delay(300)
        val preview = controller.preview(current) ?: return@LaunchedEffect
        decoder = preview
        try {
            kotlinx.coroutines.awaitCancellation()
        } finally {
            preview.release()
        }
    }
    val player = decoder
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() { ready = true }
            override fun onPlayerError(error: PlaybackException) {
                ready = false
                decoder = null
            }
        }
        player?.addListener(listener)
        onDispose {
            player?.removeListener(listener)
        }
    }
    LaunchedEffect(player, target) {
        if (player == null || player.currentPosition == target) return@LaunchedEffect
        ready = false
        delay(180)
        player.seekTo(target)
    }
    BoxWithConstraints(Modifier.fillMaxSize().playerInsets().padding(start = 12.dp, end = 60.dp, bottom = 64.dp)) {
        val width = minOf(maxWidth, if (maxHeight < 200.dp) 112.dp else 168.dp)
        val fraction = (target.toFloat() / duration.coerceAtLeast(1)).coerceIn(0f, 1f)
        val x = (maxWidth * fraction - width / 2).coerceIn(0.dp, maxWidth - width)
        Column(Modifier.align(Alignment.BottomStart).offset(x = x).width(width),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (player != null) {
                AndroidView(factory = { TextureView(it).also(player::setVideoTextureView) },
                    modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(MaterialTheme.shapes.small)
                        .alpha(if (ready) 1f else 0f))
            }
            Text(formatTime(target), Modifier.padding(top = 4.dp)
                .background(Color.Black.copy(alpha = .9f), MaterialTheme.shapes.small)
                .padding(horizontal = 12.dp, vertical = 4.dp),
                color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun OptionLabel(label: String, selected: Boolean) {
    Text(if (selected) stringResource(R.string.player_selected, label) else label)
}

@Composable
private fun Control(image: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick) { Icon(image, description) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeekBar(state: PlayerState, seek: Float?, onDrag: (Float?) -> Unit, onSeek: (Long) -> Unit) {
    val duration = state.durationMs ?: 0L
    val positionLabel = stringResource(R.string.player_position)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatTime(seek?.toLong() ?: state.positionMs), style = MaterialTheme.typography.labelSmall)
            Text(formatTime(duration), style = MaterialTheme.typography.labelSmall)
        }
        Slider(seek ?: state.positionMs.toFloat(), { onDrag(it) },
            Modifier.fillMaxWidth().semantics { contentDescription = positionLabel },
            thumb = { Box(Modifier.size(14.dp).background(Color.White, CircleShape)) },
            track = { slider ->
                val fraction = (slider.value / slider.valueRange.endInclusive).coerceIn(0f, 1f)
                Box(Modifier.fillMaxWidth().height(4.dp).background(Color.White.copy(alpha = .35f), CircleShape)) {
                    val buffered = (state.bufferedPositionMs / slider.valueRange.endInclusive).coerceIn(0f, 1f)
                    Box(Modifier.fillMaxWidth(buffered).fillMaxHeight().background(Color.White.copy(alpha = .55f), CircleShape))
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Color(0xFFA69EFF), CircleShape))
                }
            },
            enabled = duration > 0, valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            onValueChangeFinished = {
                seek?.let { onSeek(it.toLong()) }
                onDrag(null)
            })
    }
}
