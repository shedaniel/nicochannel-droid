@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.designsystem.*
import me.shedaniel.nicochannel.core.model.*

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
        } else Canvas(Modifier.size(16.dp)) {
            val w = size.width
            when (status) {
                SyncStatus.IDLE -> drawCircle(palette.primary, w * .36f)
                SyncStatus.OFFLINE -> drawCircle(palette.onSurfaceVariant, w * .4f, style = Stroke(2.dp.toPx()))
                SyncStatus.PENDING_UPLOADS -> {
                    drawPath(Path().apply {
                        moveTo(w/2, 0f); lineTo(w, w/2); lineTo(w/2, w); lineTo(0f, w/2); close()
                    }, pendingColor(palette.surface))
                    drawCircle(Color.Black, w * .1f)
                }
                else -> drawPath(Path().apply {
                    moveTo(w/2, 0f); lineTo(w, w); lineTo(0f, w); close()
                }, palette.error)
            }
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
        Icon(Icons.Default.CloudOff, null, tint = MaterialTheme.colorScheme.outline)
        Text(stringResource(label), Modifier.padding(vertical = 8.dp))
        TextButton(onClick = retry) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
internal fun Heading(label: Int) {
    Text(stringResource(label), Modifier.padding(top = 16.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleLarge)
}

@Composable
internal fun Choice(label: String, selected: Boolean, select: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (selected) colors.secondaryContainer else Color.Transparent)
    FilterChip(selected, haptic(select), label = { Text(label) },
        colors = FilterChipDefaults.filterChipColors(containerColor = fill, selectedContainerColor = fill))
}

@Composable
internal fun BadgePill(live: Boolean) {
    Surface(color = if (live) LiveRed else MemberAmber,
        contentColor = if (live) Color.White else Color.Black, shape = CircleShape) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            if (live) {
                val pulse by rememberInfiniteTransition().animateFloat(.4f, 1f,
                    infiniteRepeatable(tween(750), RepeatMode.Reverse))
                Box(Modifier.size(7.dp).background(Color.White.copy(alpha = pulse), CircleShape))
            } else Icon(Icons.Default.Lock, null, Modifier.size(14.dp))
            Text(stringResource(if (live) R.string.live else R.string.member),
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
internal fun VideoCard(video: VideoSummary, model: ChannelsViewModel, play: (String) -> Unit) {
    Card(onClick = { play(video.contentCode) }, modifier = Modifier.fillMaxWidth()) {
        Box {
            Artwork(video.thumbnailUrl, Modifier.fillMaxWidth().aspectRatio(16f/9))
            if (video.resumePositionMs > 0 && video.durationSeconds > 0) {
                LinearProgressIndicator(progress = {
                    (video.resumePositionMs / (1000f * video.durationSeconds)).coerceIn(0f, 1f)
                }, modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter))
            }
        }
        Row(Modifier.padding(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (video.isLiveNow) BadgePill(true)
                    if (video.isMemberOnly) BadgePill(false)
                }
                Text(video.title, style = MaterialTheme.typography.titleMedium)
                video.siteName?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            IconButton(haptic { model.like(video) }) {
                Icon(if (video.isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    stringResource(if (video.isLiked) R.string.unlike else R.string.like),
                    tint = if (video.isLiked) MaterialTheme.colorScheme.tertiary else LocalContentColor.current)
            }
        }
    }
}

@Composable
internal fun ChannelRow(channel: ChannelSummary, selected: Boolean, open: (Long) -> Unit) {
    val color by animateColorAsState(if (selected) MaterialTheme.colorScheme.secondaryContainer
        else MaterialTheme.colorScheme.surface)
    Surface({ open(channel.id) }, shape = MaterialTheme.shapes.large, color = color) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Artwork(channel.iconUrl, Modifier.size(52.dp).clip(CircleShape))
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
    Card({ open(article.articleCode) }, Modifier.fillMaxWidth()) {
        if (article.thumbnailUrl != null) Artwork(article.thumbnailUrl, Modifier.fillMaxWidth().aspectRatio(2.4f))
        Column(Modifier.padding(14.dp)) {
            if (article.isMemberOnly) BadgePill(false)
            Text(article.title, style = MaterialTheme.typography.titleMedium)
            article.excerpt?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis) }
        }
    }
}
