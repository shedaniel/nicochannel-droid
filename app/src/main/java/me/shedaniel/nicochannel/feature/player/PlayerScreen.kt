package me.shedaniel.nicochannel.feature.player

import me.shedaniel.nicochannel.R
import androidx.compose.ui.res.stringResource
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.ui.PlayerView
import me.shedaniel.nicochannel.core.model.VideoDetail
import me.shedaniel.nicochannel.feature.player.PlayerKeyHandler.Action

@Composable
fun PlayerScreen(
    request: PlayerLaunchRequest,
    modifier: Modifier = Modifier,
    onSettings: (() -> Unit)? = null,
    model: PlayerViewModel = viewModel(),
) {
    val activity = LocalActivity.current as ComponentActivity
    val helper = remember(activity) { PipHelper(activity) }
    val controller by model.controller.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val comments by model.comments.collectAsStateWithLifecycle()
    val detail by model.detail.collectAsStateWithLifecycle()
    LaunchedEffect(request) { model.open(request) }
    DisposableEffect(model) { onDispose { model.detachUi() } }
    LifecycleStartEffect(model) {
        model.visible(true)
        onStopOrDispose { model.visible(false) }
    }
    val ctrl = controller
    if (ctrl == null) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            message?.let { Text(it) } ?: CircularProgressIndicator()
        }
        return
    }
    val ui by ctrl.state.collectAsStateWithLifecycle()
    var full by rememberSaveable(request) { mutableStateOf(false) }
    val pip = helper.observe(ui.player.isPlaying, full)
    BackHandler(full && !pip) { full = false }
    val haptic = LocalHapticFeedback.current
    var interacting by remember { mutableIntStateOf(0) }
    val action: (Action) -> Unit = {
        interacting++
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        when (it) {
            Action.PLAY_PAUSE -> ctrl.togglePlay()
            Action.REWIND -> ctrl.skip(-10_000)
            Action.FORWARD -> ctrl.skip(10_000)
            Action.FULLSCREEN -> full = !full
            Action.DANMAKU -> ctrl.toggleDanmaku()
            Action.MUTE -> ctrl.player.volume = if (ctrl.player.volume > 0) 0f else 1f
        }
    }
    var typing by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(request) { focus.requestFocus() }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it) }
        model.message.value = null
    }
    BoxWithConstraints(modifier.fillMaxSize().focusRequester(focus).onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        !typing && !ui.confirmation && key.action == KeyEvent.ACTION_DOWN && !key.isCtrlPressed &&
            !key.isAltPressed && PlayerKeyHandler.dispatch(key.keyCode, action)
    }.focusable()) {
        val wide = maxWidth >= 840.dp || (maxWidth >= 600.dp && maxWidth > maxHeight)
        val video: @Composable (Modifier) -> Unit = { size ->
            Box(size.background(Color.Black), contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = { PlayerView(it).apply { useController = false } },
                    update = { it.player = ctrl.player },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize(),
                )
                DanmakuOverlay(comments, ui.player.danmaku, { ctrl.player.currentPosition }, Modifier.fillMaxSize())
                if (!pip) {
                    when {
                        ui.confirmation -> Column(Modifier.playerInsets().verticalScroll(rememberScrollState()).padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(R.string.player_roaming), color = Color.White)
                            Button(ctrl::confirmRoaming) { Text(stringResource(R.string.player_allow_once)) }
                            if (onSettings != null) TextButton(onSettings) { Text(stringResource(R.string.player_settings)) }
                        }
                        ui.error != null -> Button({ model.open(request, force = true) }, Modifier.playerInsets()) { Text(stringResource(R.string.player_retry)) }
                        else -> PlayerControls(ui, ctrl, full, helper, interacting, action)
                    }
                }
            }
        }
        val panel: @Composable (Modifier) -> Unit = { size ->
            CommentPanel(size, detail, comments, ui.player, { typing = it }) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                model.send(it)
            }
        }
        when {
            full || pip -> video(Modifier.fillMaxSize())
            wide -> Row(Modifier.fillMaxSize()) {
                video(Modifier.weight(2f).fillMaxHeight())
                panel(Modifier.weight(1f).fillMaxHeight())
            }
            else -> Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
                video(Modifier.fillMaxWidth().aspectRatio(16f / 9))
                panel(Modifier.weight(1f).fillMaxWidth())
            }
        }
        if (!pip) SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).playerInsets())
    }
    if (full || pip) SideEffect { typing = false }
}

@Composable
private fun CommentPanel(
    modifier: Modifier,
    detail: VideoDetail?,
    comments: List<DanmakuComment>,
    state: PlayerState,
    typing: (Boolean) -> Unit,
    send: (String) -> Unit,
) {
    var body by rememberSaveable(state.contentCode) { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(comments.lastOrNull()?.id, state.isLive) {
        if (state.isLive && comments.isNotEmpty()) list.scrollToItem(comments.size)
    }
    Surface(modifier) {
        Column(Modifier.playerInsets().imePadding()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
                contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Text(detail?.summary?.title ?: state.contentCode.orEmpty(), style = MaterialTheme.typography.titleLarge)
                    detail?.description?.takeIf { it.isNotBlank() }?.let {
                        Text(it, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                    HorizontalDivider(Modifier.padding(vertical = 12.dp))
                    Text(stringResource(R.string.player_count, comments.size), style = MaterialTheme.typography.titleSmall)
                }
                items(comments, key = { it.id }) { comment ->
                    val tint = if (comment.isSelf) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    Text(formatTime(comment.playbackTimeMs) + if (comment.isPending) stringResource(R.string.player_pending) else "",
                        color = tint, style = MaterialTheme.typography.labelSmall)
                    Text(comment.message)
                }
            }
            if (detail?.allowComments != false) Row(Modifier.fillMaxWidth().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(body, { body = it }, Modifier.weight(1f).onFocusChanged { typing(it.isFocused) },
                    placeholder = { Text(stringResource(R.string.player_comment)) }, singleLine = true)
                IconButton({
                    send(body)
                    body = ""
                }, enabled = body.isNotBlank()) { Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.player_send)) }
            }
        }
    }
}
