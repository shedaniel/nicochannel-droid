package me.shedaniel.nicochannel.feature.player

import me.shedaniel.nicochannel.feature.ui.linkedDescription
import android.view.KeyEvent
import android.view.LayoutInflater
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import me.shedaniel.nicochannel.core.model.formattedDate
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.ui.PlayerView
import kotlin.math.roundToInt
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.model.VideoDetail
import me.shedaniel.nicochannel.core.model.VideoSummary
import me.shedaniel.nicochannel.feature.player.PlayerKeyHandler.Action

internal val BoxWithConstraintsScope.widePlayer: Boolean
    get() = maxWidth >= 840.dp || (maxWidth >= 600.dp && maxWidth > maxHeight)

internal enum class LockedPlayerAction { SHOW, CLOSE }

internal fun lockedPlayerAction(minimized: Boolean) =
    if (minimized) LockedPlayerAction.CLOSE else LockedPlayerAction.SHOW

@Composable
fun PlayerScreen(
    request: PlayerLaunchRequest,
    signedIn: Boolean,
    onLogin: () -> Unit,
    modifier: Modifier = Modifier,
    onSettings: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
    model: PlayerViewModel = viewModel(),
    channelRow: (@Composable (VideoSummary) -> Unit)? = null,
    minimized: Boolean = false,
    onMinimized: ((Boolean) -> Unit)? = null,
) {
    val activity = LocalActivity.current as ComponentActivity
    val helper = remember(activity) { PipHelper(activity) }
    val controller by model.controller.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val comments by model.comments.collectAsStateWithLifecycle()
    val offline by model.offlinePlayback.collectAsStateWithLifecycle()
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
            if (onBack != null) IconButton(onBack, Modifier.align(Alignment.TopStart).playerInsets()) {
                Icon(ImageVector.vectorResource(R.drawable.ic_arrowback), stringResource(R.string.back))
            }
            message?.let { Text(it) } ?: CircularProgressIndicator()
        }
        return
    }
    val ui by ctrl.state.collectAsStateWithLifecycle()
    val lockedVideo = ui.lockedVideo
    if (lockedVideo != null && lockedVideo.contentCode == request.contentCode) {
        when (lockedPlayerAction(minimized)) {
            LockedPlayerAction.CLOSE -> LaunchedEffect(request) { onBack?.invoke() }
            LockedPlayerAction.SHOW -> MemberLockedScreen(lockedVideo, signedIn,
                onLogin, onBack, { model.open(request, force = true) }, model::videoPageUrl, modifier)
        }
        return
    }
    var full by rememberSaveable(request) { mutableStateOf(false) }
    val pip = helper.observe(ui.player.isPlaying, fullscreen = full && !minimized)
    val leave: (() -> Unit)? = when {
        full -> ({ full = false })
        onMinimized != null && ui.player.isPlaying -> ({ onMinimized(true) })
        else -> onBack
    }
    BackHandler(!minimized && !pip && leave != null) { leave?.invoke() }
    val expansion = remember { Animatable(0f) }
    var miniX by rememberSaveable { mutableFloatStateOf(1f) }
    var miniY by rememberSaveable { mutableFloatStateOf(1f) }
    LaunchedEffect(minimized, pip) {
        if (pip) expansion.snapTo(1f)
        else expansion.animateTo(if (minimized) 0f else 1f, tween(280))
    }
    if (minimized && !pip && expansion.value == 0f) {
        MiniPlayer(ctrl, ui, miniX, miniY, { x, y -> miniX = x; miniY = y }, expand = { onMinimized?.invoke(false) }, close = {
            ctrl.player.pause()
            onBack?.invoke()
        })
        return
    }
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
    var drag by remember { mutableFloatStateOf(0f) }
    val offset by animateFloatAsState(drag, tween(75))
    val zoom = remember(full) { Animatable(if (pip) 1f else .95f) }
    LaunchedEffect(full) { zoom.animateTo(1f, tween(220)) }
    val safe = WindowInsets.safeDrawing
    val direction = LocalLayoutDirection.current
    var frame by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var videoBounds by remember { mutableStateOf(Rect.Zero) }
    BoxWithConstraints(modifier.fillMaxSize().graphicsLayer {
        val collapse = if (pip) 0f else 1f - expansion.value
        val source = videoBounds
        if (collapse > 0f && source.width > 0f) {
            val margin = 12.dp.toPx()
            val left = safe.getLeft(this, direction) + margin
            val top = safe.getTop(this) + margin
            val availableWidth = (size.width - left - safe.getRight(this, direction) - margin).coerceAtLeast(0f)
            val availableHeight = (size.height - top - safe.getBottom(this) - margin).coerceAtLeast(0f)
            val width = minOf(if (availableWidth >= 600.dp.toPx()) 320.dp.toPx() else 212.dp.toPx(),
                availableWidth, availableHeight * 16 / 9)
            val x = left + (availableWidth - width) * miniX
            val y = top + (availableHeight - width * 9 / 16) * miniY
            transformOrigin = TransformOrigin(0f, 0f)
            val ratio = width / source.width
            scaleX = 1f + collapse * (ratio - 1f)
            scaleY = scaleX
            translationX = (x - source.left * ratio) * collapse
            translationY = (y - source.top * ratio) * collapse
            alpha = 1f - collapse * .3f
        } else {
            scaleX = 1f
            scaleY = 1f
            translationX = 0f
            translationY = 0f
            alpha = 1f
        }
    }.onPlaced { frame = it }.drawWithContent {
        val collapse = if (pip) 0f else 1f - expansion.value
        val source = videoBounds
        if (collapse == 0f || source.isEmpty) drawContent()
        else clipRect(source.left * collapse, source.top * collapse,
            size.width + (source.right - size.width) * collapse,
            size.height + (source.bottom - size.height) * collapse) {
            this@drawWithContent.drawContent()
        }
    }.background(MaterialTheme.colorScheme.surface).focusRequester(focus).onPreviewKeyEvent { event ->
        val key = event.nativeKeyEvent
        !typing && !ui.confirmation && key.action == KeyEvent.ACTION_DOWN && !key.isCtrlPressed &&
            !key.isAltPressed && PlayerKeyHandler.dispatch(key.keyCode, action)
    }.focusable()) {
        val wide = widePlayer
        var aspect by remember(ctrl) { mutableFloatStateOf(ctrl.player.videoSize.aspect()) }
        DisposableEffect(ctrl) {
            val listener = object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) { aspect = videoSize.aspect() }
            }
            ctrl.player.addListener(listener)
            onDispose { ctrl.player.removeListener(listener) }
        }
        val video: @Composable (Modifier) -> Unit = { size ->
            Box(size.onPlaced { coordinates ->
                frame?.let { videoBounds = it.localBoundingBoxOf(coordinates, clipBounds = false) }
            }.background(Color.Black), contentAlignment = Alignment.Center) {
                AndroidView(
                    factory = { LayoutInflater.from(it).inflate(R.layout.player_surface, null) as PlayerView },
                    update = { it.player = ctrl.player },
                    onRelease = { it.player = null },
                    modifier = Modifier.fillMaxSize().graphicsLayer {
                        translationY = offset
                        scaleX = zoom.value
                        scaleY = zoom.value
                    },
                )
                DanmakuOverlay(comments, ui.player.danmaku, { ctrl.player.currentPosition },
                    Modifier.aspectRatio(aspect).clipToBounds())
                if (!pip) {
                    val navigateBack = leave
                    if ((ui.confirmation || ui.error != null) && navigateBack != null) {
                        IconButton(navigateBack, Modifier.align(Alignment.TopStart).playerInsets()) {
                            Icon(ImageVector.vectorResource(R.drawable.ic_arrowback), stringResource(R.string.back), tint = Color.White)
                        }
                    }
                    when {
                        ui.confirmation -> Column(Modifier.playerInsets().verticalScroll(rememberScrollState()).padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(stringResource(R.string.player_roaming), color = Color.White)
                            Button(ctrl::confirmRoaming) { Text(stringResource(R.string.player_allow_once)) }
                            if (onSettings != null) TextButton(onSettings) { Text(stringResource(R.string.player_settings)) }
                        }
                        ui.error != null -> Button({ model.open(request, force = true) }, Modifier.playerInsets()) { Text(stringResource(R.string.player_retry)) }
                        else -> PlayerControls(ui, ctrl, full, helper, { drag = it }, { swipe ->
                            when (swipe) {
                                PlayerSwipe.MINIMIZE -> if (onMinimized != null) {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onMinimized(true)
                                }
                                else -> action(Action.FULLSCREEN)
                            }
                        }, interacting, action,
                            detail?.summary?.title.orEmpty(), navigateBack)
                    }
                }
            }
        }
        val panel: @Composable (Modifier) -> Unit = { size ->
            CommentPanel(size, detail, comments, ui.player, wide, channelRow.takeUnless { offline }, { typing = it }, ctrl.player::seekTo) {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                model.send(it)
            }
        }
        when {
            full || pip -> video(Modifier.fillMaxSize())
            wide -> {
                val gutter = if (maxWidth >= 960.dp) 20.dp else 12.dp
                Row(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = gutter, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(gutter)) {
                    Column(Modifier.weight(2f).fillMaxHeight()) {
                        video(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(MaterialTheme.shapes.medium))
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 16.dp)) {
                            VideoInfo(detail, channelRow.takeUnless { offline })
                        }
                    }
                    panel(Modifier.weight(1f).fillMaxHeight()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, MaterialTheme.shapes.medium)
                        .clip(MaterialTheme.shapes.medium))
                }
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
internal fun MemberLockedScreen(
    summary: VideoSummary,
    signedIn: Boolean,
    onLogin: () -> Unit,
    onBack: (() -> Unit)?,
    retry: () -> Unit,
    pageUrl: suspend (VideoSummary) -> String,
    modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    val handler = LocalUriHandler.current
    var opening by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val browser: () -> Unit = {
        if (!opening) {
            opening = true
            failed = false
            scope.launch {
                try {
                    handler.openUri(pageUrl(summary))
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failed = true
                } finally {
                    opening = false
                }
            }
        }
    }
    Box(modifier.fillMaxSize().background(Color.Black)) {
        AsyncImage(summary.thumbnailUrl, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .48f)))
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
            if (onBack != null) FilledTonalIconButton(onBack) {
                Icon(ImageVector.vectorResource(R.drawable.ic_arrowback), stringResource(R.string.back))
            }
            Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                contentAlignment = Alignment.Center) {
                Surface(shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.widthIn(max = 420.dp)) {
                    Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(ImageVector.vectorResource(R.drawable.ic_lock), null, Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(R.string.player_member_locked), Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                        Text(stringResource(R.string.player_membership_required), textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(if (signedIn) browser else onLogin, Modifier.fillMaxWidth(), enabled = !signedIn || !opening) {
                            Text(stringResource(if (signedIn) R.string.open_browser else R.string.login))
                        }
                        OutlinedButton(if (signedIn) retry else browser, Modifier.fillMaxWidth(), enabled = signedIn || !opening) {
                            Text(stringResource(if (signedIn) R.string.player_retry else R.string.open_browser))
                        }
                        if (failed) Text(stringResource(R.string.action_failed), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}

private fun VideoSize.aspect() =
    if (width > 0 && height > 0) width * pixelWidthHeightRatio / height else 16f / 9f

@Composable
private fun VideoInfo(detail: VideoDetail?, channelRow: (@Composable (VideoSummary) -> Unit)?) {
    if (detail == null) return
    Text(detail.summary.title, style = MaterialTheme.typography.titleLarge)
    detail.summary.formattedDate()?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (channelRow != null) channelRow(detail.summary)
    else detail.summary.siteName?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
    me.shedaniel.nicochannel.feature.ui.PlayerDownload(detail.summary)
    if (detail.description.isBlank()) return
    var expanded by rememberSaveable(detail.summary.contentCode) { mutableStateOf(false) }
    var overflow by remember(detail.description) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer,
        MaterialTheme.shapes.medium).padding(horizontal = 14.dp, vertical = 12.dp)) {
        Text(linkedDescription(detail.description), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (expanded) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis, onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow })
        if (expanded || overflow) TextButton({ expanded = !expanded }) {
            Text(stringResource(if (expanded) R.string.less else R.string.more))
        }
    }
}

@Composable
private fun CommentHeading(count: Long) {
    Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(ImageVector.vectorResource(R.drawable.ic_chatbubbleoutline), null,
            Modifier.size(21.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(R.string.comments), style = MaterialTheme.typography.titleMedium)
        Text(count.toString(), Modifier.background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
            .padding(horizontal = 10.dp, vertical = 3.dp), color = MaterialTheme.colorScheme.onSecondaryContainer,
            style = MaterialTheme.typography.labelLarge)
    }
    HorizontalDivider()
}

@Composable
private fun CommentPanel(
    modifier: Modifier,
    detail: VideoDetail?,
    comments: List<DanmakuComment>,
    state: PlayerState,
    wide: Boolean,
    channelRow: (@Composable (VideoSummary) -> Unit)?,
    typing: (Boolean) -> Unit,
    seek: (Long) -> Unit,
    send: (String) -> Unit,
) {
    var body by rememberSaveable(state.contentCode) { mutableStateOf("") }
    val list = rememberLazyListState()
    val count = maxOf(detail?.summary?.commentCount ?: 0L, comments.size.toLong())
    LaunchedEffect(comments.lastOrNull()?.id, state.isLive) {
        if (state.isLive && comments.isNotEmpty()) list.scrollToItem(comments.lastIndex + if (wide) 0 else 1)
    }
    Surface(modifier, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.playerInsets().imePadding()) {
            if (wide) CommentHeading(count)
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!wide) item {
                    VideoInfo(detail, channelRow)
                    CommentHeading(count)
                }
                if (comments.isEmpty()) item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(ImageVector.vectorResource(R.drawable.ic_chatbubbleoutline), null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.outline)
                        Text(stringResource(if ((detail?.summary?.commentCount ?: 0) > 0) R.string.empty_range else R.string.no_comments), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(comments, key = { it.id }) { comment ->
                    val tint = if (comment.isSelf) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    val time = formatTime(comment.playbackTimeMs)
                    val jump = stringResource(R.string.seek_comment, time)
                    Row(Modifier.fillMaxWidth().clickable(enabled = !state.isLive, onClickLabel = jump) {
                        seek(comment.playbackTimeMs)
                    }.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(time + if (comment.isPending) stringResource(R.string.player_pending) else "",
                            Modifier.widthIn(max = 120.dp).background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                            color = tint, style = MaterialTheme.typography.labelSmall)
                        Text(comment.message, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (detail?.allowComments != false) Row(Modifier.fillMaxWidth().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(body, { body = it }, Modifier.weight(1f).onFocusChanged { typing(it.isFocused) },
                    placeholder = { Text(stringResource(R.string.player_comment)) }, shape = MaterialTheme.shapes.large, maxLines = 3)
                IconButton({
                    send(body)
                    body = ""
                }, enabled = body.isNotBlank()) { Icon(ImageVector.vectorResource(R.drawable.ic_send), stringResource(R.string.player_send)) }
            }
        }
    }
}

@Composable
private fun MiniPlayer(controller: PlayerController, ui: PlaybackUi,
    x: Float, y: Float, move: (Float, Float) -> Unit,
    expand: () -> Unit, close: () -> Unit) {
    val density = LocalDensity.current
    val shape = MaterialTheme.shapes.medium
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()
        .padding(12.dp)) {
        val width = minOf(if (maxWidth >= 600.dp) 320.dp else 212.dp, maxWidth, maxHeight * 16 / 9)
        val dx = with(density) { (maxWidth - width).toPx().coerceAtLeast(0f) }
        val dy = with(density) { (maxHeight - width * 9 / 16).toPx().coerceAtLeast(0f) }
        val currentX by rememberUpdatedState(x)
        val currentY by rememberUpdatedState(y)
        Box(Modifier.absoluteOffset { IntOffset((dx * x).roundToInt(), (dy * y).roundToInt()) }
            .width(width).aspectRatio(16f / 9).shadow(10.dp, shape).clip(shape).background(Color.Black)
            .pointerInput(dx, dy) {
                detectDragGestures { change, drag ->
                    change.consume()
                    move(if (dx > 0) (currentX + drag.x / dx).coerceIn(0f, 1f) else currentX,
                        if (dy > 0) (currentY + drag.y / dy).coerceIn(0f, 1f) else currentY)
                }
            }) {
            AndroidView(factory = { LayoutInflater.from(it).inflate(R.layout.player_surface, null) as PlayerView },
                update = { it.player = controller.player }, onRelease = { it.player = null },
                modifier = Modifier.matchParentSize())
            Box(Modifier.matchParentSize().clickable(onClickLabel = stringResource(R.string.expand_video), onClick = expand))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                val colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = Color.Black.copy(alpha = CONTROL_SCRIM_ALPHA), contentColor = Color.White)
                FilledIconButton(controller::togglePlay, colors = colors) {
                    Icon(if (ui.player.isPlaying) ImageVector.vectorResource(R.drawable.ic_pause) else ImageVector.vectorResource(R.drawable.ic_playarrow),
                        stringResource(if (ui.player.isPlaying) R.string.player_pause else R.string.player_play))
                }
                FilledIconButton(close, colors = colors) {
                    Icon(ImageVector.vectorResource(R.drawable.ic_close), stringResource(R.string.close_video))
                }
            }
            ui.player.durationMs?.takeIf { it > 0 && !ui.player.isLive }?.let { duration ->
                LinearProgressIndicator(progress = { (ui.player.positionMs.toFloat() / duration).coerceIn(0f, 1f) },
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp))
            }
        }
    }
}
