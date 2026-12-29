@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.designsystem.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.feature.player.formatTime

@Composable
internal fun haptic(action: () -> Unit): () -> Unit {
    val feedback = LocalHapticFeedback.current
    return {
        feedback.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        action()
    }
}

internal fun pendingColor(surface: Color) =
    if (surface.luminance() > .5f) Color(0xFFB45309) else Color(0xFFFBBF24)

@Composable
fun SyncStatusDot(status: SyncStatus, onSync: () -> Unit) {
    val label = stringResource(when (status) {
        SyncStatus.IDLE -> R.string.idle
        SyncStatus.OFFLINE -> R.string.offline
        SyncStatus.SYNCING -> R.string.syncing
        SyncStatus.PENDING_UPLOADS -> R.string.pending
        SyncStatus.ERROR -> R.string.error_sync
    })
    val action = stringResource(R.string.sync)
    val palette = MaterialTheme.colorScheme
    IconButton(onClick = onSync, modifier = Modifier.semantics {
        contentDescription = action
        stateDescription = label
    }) {
        if (status == SyncStatus.SYNCING) {
            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        } else {
            val icon = when (status) {
                SyncStatus.OFFLINE -> R.drawable.ic_cloudoff
                SyncStatus.ERROR -> R.drawable.ic_syncerror
                else -> R.drawable.ic_sync
            }
            val tint = when (status) {
                SyncStatus.ERROR -> palette.error
                SyncStatus.PENDING_UPLOADS -> pendingColor(palette.surface)
                else -> palette.onSurfaceVariant
            }
            Icon(ImageVector.vectorResource(icon), null, Modifier.size(21.dp), tint = tint)
        }
    }
}

@Composable
fun CrashFallbackScreen(onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        EmptyState(R.string.crash, onRetry)
    }
}

@Composable
internal fun EmptyState(label: Int = R.string.empty, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(ImageVector.vectorResource(R.drawable.ic_cloudoff), null, tint = MaterialTheme.colorScheme.outline)
        Text(stringResource(label), Modifier.padding(vertical = 8.dp))
        TextButton(onClick = retry) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
internal fun Heading(label: Int) {
    Text(stringResource(label), Modifier.padding(top = 8.dp, bottom = 4.dp), fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.titleLarge)
}

@Composable
internal fun Choice(label: String, selected: Boolean, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(haptic(select), shape = RoundedCornerShape(7.dp),
        color = if (selected) colors.primary else colors.surfaceContainerHigh,
        contentColor = if (selected) colors.onPrimary else colors.onSurface,
        modifier = Modifier.semantics { this.selected = selected }) {
        Text(label, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge)
    }
}

@Composable
internal fun BadgePill(live: Boolean, preview: Boolean = false) {
    Surface(color = if (live) LiveRed else MemberAmber,
        contentColor = if (live) Color.White else Color.Black, shape = RoundedCornerShape(6.dp)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (live) {
                val pulse by rememberInfiniteTransition().animateFloat(.4f, 1f,
                    infiniteRepeatable(tween(750), RepeatMode.Reverse))
                Box(Modifier.size(7.dp).background(Color.White.copy(alpha = pulse), CircleShape))
            } else Icon(ImageVector.vectorResource(R.drawable.ic_lock), null, Modifier.size(14.dp))
            Text(stringResource(if (live) R.string.live else if (preview) R.string.preview else R.string.member),
                style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
internal fun Artwork(url: String?, modifier: Modifier) {
    AsyncImage(url, null, modifier.clip(MaterialTheme.shapes.medium)
        .background(MaterialTheme.colorScheme.surfaceVariant), contentScale = ContentScale.Crop)
}

@Composable
internal fun cardBorder() = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)

@Composable
internal fun cardColors() = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun VideoCard(video: VideoSummary, model: ChannelsViewModel, play: (String) -> Unit, channelName: String? = null) {
    val large = LocalDensity.current.fontScale > 1.3f
    val feedback = LocalHapticFeedback.current
    var showActions by remember(video.contentCode) { mutableStateOf(false) }
    if (showActions) VideoActionsSheet(video, model, play) { showActions = false }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).combinedClickable(
        onClickLabel = stringResource(R.string.player_play),
        onClick = { play(video.contentCode) },
        onLongClickLabel = stringResource(R.string.video_actions),
        hapticFeedbackEnabled = false,
        onLongClick = {
            feedback.performHapticFeedback(HapticFeedbackType.LongPress)
            showActions = true
        },
    )) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            AsyncImage(video.thumbnailUrl, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
            FlowRow(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                if (video.isLiveNow) BadgePill(true) else Spacer(Modifier.width(0.dp))
                if (video.isMemberOnly) BadgePill(false, video.hasFreePreview)
            }
            if (!video.isLiveNow && video.durationSeconds > 0) {
                Text(formatTime(video.durationSeconds * 1000), Modifier.align(Alignment.BottomEnd)
                    .padding(8.dp).background(Color.Black.copy(alpha = .75f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 7.dp, vertical = 2.dp),
                    color = Color.White, style = MaterialTheme.typography.labelMedium)
            }
            if (video.resumePositionMs > 0 && video.durationSeconds > 0) {
                LinearProgressIndicator(progress = {
                    (video.resumePositionMs / (1000f * video.durationSeconds)).coerceIn(0f, 1f)
                }, modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter))
            }
        }
        Text(video.title, Modifier.padding(start = 2.dp, end = 2.dp, top = 9.dp), fontWeight = FontWeight.Bold,
            minLines = if (large) 1 else 2, maxLines = if (large) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
        Row(Modifier.padding(start = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text((video.siteName ?: channelName).orEmpty(), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (large) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis)
                video.formattedDate()?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            IconButton(haptic { model.like(video) }) {
                Icon(if (video.isLiked) ImageVector.vectorResource(R.drawable.ic_favorite) else ImageVector.vectorResource(R.drawable.ic_favoriteborder),
                    stringResource(if (video.isLiked) R.string.unlike else R.string.like), Modifier.size(20.dp),
                    tint = if (video.isLiked) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ChannelAvatar(channel: ChannelSummary, size: Dp, ring: Boolean = false) {
    Avatar(channel.name, channel.iconUrl, channel.accentColorHex, size, ring)
}

@Composable
private fun Avatar(title: String, url: String?, accent: String?, size: Dp, ring: Boolean = false) {
    val palette = MaterialTheme.colorScheme.withChannelAccent(accent)
    val frame = if (ring) Modifier.border(3.dp, palette.surfaceContainer, CircleShape) else Modifier
    Box(Modifier.size(size).then(frame).clip(CircleShape).background(palette.primaryContainer),
        contentAlignment = Alignment.Center) {
        val name = title.trim()
        var loaded by remember(url) { mutableStateOf(false) }
        if (!loaded && name.isNotEmpty()) {
            Text(name.substring(0, name.offsetByCodePoints(0, 1)), color = palette.onPrimaryContainer,
                style = MaterialTheme.typography.titleLarge, maxLines = 1)
        }
        url?.let {
            AsyncImage(it, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop,
                onSuccess = { loaded = true }, onError = { loaded = false })
        }
    }
}

@Composable
internal fun ChannelRow(channel: ChannelSummary, selected: Boolean, open: (Long) -> Unit) {
    val color by animateColorAsState(if (selected) MaterialTheme.colorScheme.surfaceContainerHighest
        else MaterialTheme.colorScheme.surface)
    Surface({ open(channel.id) }, shape = RoundedCornerShape(12.dp), color = color) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ChannelAvatar(channel, 48.dp)
            Column(Modifier.weight(1f)) {
                Text(channel.name, style = MaterialTheme.typography.titleMedium)
                if (channel.isLiveNow) BadgePill(true)
                if (channel.isFollowing) Text(stringResource(R.string.following),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
internal fun ArticleRow(article: ArticleSummary, open: (String) -> Unit) {
    Card({ open(article.articleCode) }, Modifier.fillMaxWidth(), colors = cardColors(), border = cardBorder()) {
        if (article.thumbnailUrl != null) Artwork(article.thumbnailUrl, Modifier.fillMaxWidth().aspectRatio(2.4f))
        Column(Modifier.padding(14.dp)) {
            if (article.isMemberOnly) BadgePill(false)
            Text(article.title, style = MaterialTheme.typography.titleMedium)
            article.excerpt?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
internal fun PlayerChannelRow(video: VideoSummary, model: ChannelsViewModel, open: () -> Unit) {
    val channels by model.all.observeData(emptyList())
    val channel = channels.find { it.id == video.siteId }
    val name = channel?.name ?: video.siteName.orEmpty()
    val actions: @Composable () -> Unit = {
        if (channel != null) {
            Button(haptic { model.follow(channel) }, shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                Icon(ImageVector.vectorResource(if (channel.isFollowing) R.drawable.ic_check else R.drawable.ic_add),
                    null, Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(stringResource(if (channel.isFollowing) R.string.following else R.string.follow))
            }
        }
        IconButton(haptic { model.like(video) }) {
            Icon(ImageVector.vectorResource(if (video.isLiked) R.drawable.ic_favorite else R.drawable.ic_favoriteborder),
                stringResource(if (video.isLiked) R.string.unlike else R.string.like),
                tint = if (video.isLiked) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurface)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        val inline = maxWidth >= 420.dp && LocalDensity.current.fontScale <= 1.3f
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f).clip(MaterialTheme.shapes.small).clickable(onClick = open),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Avatar(name, channel?.iconUrl, channel?.accentColorHex, 48.dp)
                    Text(name.ifBlank { stringResource(R.string.channels) }, Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium)
                }
                if (inline) actions()
            }
            if (!inline) FlowRow(verticalArrangement = Arrangement.Center) { actions() }
        }
    }
}

private val descriptionUrl = Regex("""https?://[^\s<>"'「」『』、。！？（）【】]+""", RegexOption.IGNORE_CASE)

internal fun annotateDescription(value: String, color: Color, open: (String) -> Unit) = buildAnnotatedString {
    append(value)
    val styles = TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline))
    for (match in descriptionUrl.findAll(value)) {
        var url = match.value.trimEnd('.', ',', '!', '?', ':', ';', ']', '}')
        if (url.endsWith(')') && url.count { it == ')' } > url.count { it == '(' }) url = url.dropLast(1)
        if (url.substringAfter("://").isBlank()) continue
        addLink(LinkAnnotation.Url(url, styles) { open(url) }, match.range.first, match.range.first + url.length)
    }
}

@Composable
internal fun linkedDescription(value: String): AnnotatedString {
    val color = MaterialTheme.colorScheme.primary
    val handler = LocalUriHandler.current
    val open = LocalOpenLink.current
    return remember(value, color, open, handler) {
        annotateDescription(value, color, open ?: handler::openUri)
    }
}
