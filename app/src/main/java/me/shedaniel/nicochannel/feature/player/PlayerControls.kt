package me.shedaniel.nicochannel.feature.player

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import me.shedaniel.nicochannel.core.model.VideoQuality
import me.shedaniel.nicochannel.feature.player.PlayerKeyHandler.Action

internal fun formatTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60)
    else "%d:%02d".format(seconds / 60, seconds % 60)
}

@Composable
internal fun PlayerControls(
    ui: PlaybackUi, controller: PlayerController, full: Boolean, pip: PipHelper,
    interacting: Int, action: (Action) -> Unit,
) {
    val state = ui.player
    var visible by remember { mutableStateOf(true) }
    var menu by remember { mutableStateOf("") }
    var seek by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(interacting, state.isPlaying) { visible = true }
    LaunchedEffect(visible, interacting, menu, seek, state.isPlaying) {
        if (visible && menu.isEmpty() && seek == null && state.isPlaying) {
            delay(3000)
            visible = false
        }
    }
    Box(Modifier.fillMaxSize().clickable(onClickLabel = PlayerStrings.controls) { visible = !visible })
    if (state.isBuffering) CircularProgressIndicator(color = Color.White)
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .42f)),
                verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Control(if (state.danmaku.enabled) Icons.Rounded.Subtitles else Icons.Rounded.SubtitlesOff,
                        if (state.danmaku.enabled) PlayerStrings.hide else PlayerStrings.show) { action(Action.DANMAKU) }
                    Box {
                        Control(Icons.Rounded.Speed, PlayerStrings.speed(ui.speed)) { menu = "speed" }
                        DropdownMenu(menu == "speed", { menu = "" }) {
                            for (speed in listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)) {
                                DropdownMenuItem({ Text("${speed}×" + if (ui.speed == speed) " ✓" else "") }, {
                                    controller.speed(speed)
                                    menu = ""
                                })
                            }
                        }
                    }
                    Box {
                        Control(Icons.Rounded.HighQuality, PlayerStrings.quality) { menu = "quality" }
                        DropdownMenu(menu == "quality", { menu = "" }) {
                            for (quality in listOf(VideoQuality.AUTO, VideoQuality.P1080, VideoQuality.P720,
                                VideoQuality.P480, VideoQuality.P360, null)) {
                                val label = when (quality) {
                                    null -> PlayerStrings.audio
                                    VideoQuality.AUTO -> PlayerStrings.auto
                                    else -> quality.name.drop(1) + "p"
                                }
                                val selected = if (ui.audioOnly) quality == null else quality == ui.quality
                                DropdownMenuItem({ Text(label + if (selected) " ✓" else "") }, {
                                    controller.quality(quality ?: VideoQuality.AUTO, quality == null)
                                    menu = ""
                                })
                            }
                        }
                    }
                    if (pip.supported) Control(Icons.Rounded.PictureInPictureAlt, PlayerStrings.pip) { pip.enter() }
                    Control(if (full) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                        if (full) PlayerStrings.exitFull else PlayerStrings.full) { action(Action.FULLSCREEN) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Control(Icons.Rounded.Replay10, PlayerStrings.rewind) { action(Action.REWIND) }
                    FilledIconButton({ action(Action.PLAY_PAUSE) }, Modifier.size(56.dp)) {
                        Icon(if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (state.isPlaying) PlayerStrings.pause else PlayerStrings.play, Modifier.size(32.dp))
                    }
                    Control(Icons.Rounded.Forward10, PlayerStrings.forward) { action(Action.FORWARD) }
                }
                if (state.isLive) {
                    Text("LIVE", Modifier.padding(8.dp).background(Color(0xFFD51939), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                } else {
                    val duration = state.durationMs ?: 0L
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(formatTime(seek?.toLong() ?: state.positionMs), style = MaterialTheme.typography.labelSmall)
                        Slider(seek ?: state.positionMs.toFloat(), { seek = it },
                            Modifier.weight(1f).semantics { contentDescription = PlayerStrings.position },
                            enabled = duration > 0, valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                            onValueChangeFinished = {
                                seek?.let { controller.player.seekTo(it.toLong()) }
                                seek = null
                            })
                        Text(formatTime(duration), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun Control(image: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick) { Icon(image, description) }
}
