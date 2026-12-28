package me.shedaniel.nicochannel.feature.player

import me.shedaniel.nicochannel.R
import androidx.compose.ui.res.stringResource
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

@Composable
internal fun Modifier.playerInsets(insets: WindowInsets = WindowInsets.safeDrawing) = windowInsetsPadding(insets)

internal const val CONTROL_SCRIM_ALPHA = .68f

@Composable
internal fun formatTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) stringResource(R.string.player_hours, seconds / 3600, seconds / 60 % 60, seconds % 60)
    else stringResource(R.string.player_minutes, seconds / 60, seconds % 60)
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
    Box(Modifier.fillMaxSize().clickable(onClickLabel = stringResource(R.string.player_controls)) { visible = !visible })
    if (state.isBuffering) CircularProgressIndicator(color = Color.White)
    AnimatedVisibility(visible, enter = fadeIn(), exit = fadeOut()) {
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            Column(Modifier.fillMaxSize().background(Color.Black.copy(alpha = CONTROL_SCRIM_ALPHA)).playerInsets()
                .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    Control(if (state.danmaku.enabled) Icons.Rounded.Subtitles else Icons.Rounded.SubtitlesOff,
                        if (state.danmaku.enabled) stringResource(R.string.player_hide) else stringResource(R.string.player_show)) { action(Action.DANMAKU) }
                    Box {
                        Control(Icons.Rounded.Speed, stringResource(R.string.player_speed, ui.speed)) { menu = "speed" }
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
                        Control(Icons.Rounded.HighQuality, stringResource(R.string.player_quality)) { menu = "quality" }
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
                    if (pip.supported) Control(Icons.Rounded.PictureInPictureAlt, stringResource(R.string.player_pip)) { pip.enter() }
                    Control(if (full) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                        if (full) stringResource(R.string.player_exit_full) else stringResource(R.string.player_full)) { action(Action.FULLSCREEN) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Control(Icons.Rounded.Replay10, stringResource(R.string.player_rewind)) { action(Action.REWIND) }
                    FilledIconButton({ action(Action.PLAY_PAUSE) }, Modifier.size(56.dp)) {
                        Icon(if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (state.isPlaying) stringResource(R.string.player_pause) else stringResource(R.string.player_play), Modifier.size(32.dp))
                    }
                    Control(Icons.Rounded.Forward10, stringResource(R.string.player_forward)) { action(Action.FORWARD) }
                }
                if (state.isLive) {
                    Text(stringResource(R.string.live), Modifier.padding(8.dp).background(Color(0xFFD51939), CircleShape)
                        .padding(horizontal = 12.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
                } else {
                    SeekBar(state, seek, { seek = it }, controller.player::seekTo)
                }
            }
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
            enabled = duration > 0, valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            onValueChangeFinished = {
                seek?.let { onSeek(it.toLong()) }
                onDrag(null)
            })
    }
}
