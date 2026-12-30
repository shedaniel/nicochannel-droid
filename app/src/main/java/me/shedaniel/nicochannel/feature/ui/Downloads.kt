@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.data.*
import me.shedaniel.nicochannel.core.data.DownloadStatus.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.feature.downloads.OfflineDownloadRepository

internal val LocalDownloads = staticCompositionLocalOf<OfflineDownloadRepository?> { null }

@Composable
internal fun downloadRows(): List<OfflineDownload> =
    LocalDownloads.current?.downloads?.collectAsStateWithLifecycle(emptyList())?.value.orEmpty()

@Composable
internal fun qualityName(quality: VideoQuality) = when (quality) {
    VideoQuality.AUTO -> stringResource(R.string.auto_quality)
    VideoQuality.AUDIO_ONLY -> stringResource(R.string.player_audio)
    else -> stringResource(R.string.resolution, quality.name.drop(1).toInt())
}

@Composable
private fun Pill(text: String) {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun DeleteButton(label: Int, delete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    TextButton(haptic { confirm = true }) { Text(stringResource(label)) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(label)) },
        confirmButton = {
            TextButton(haptic { confirm = false; delete() }) { Text(stringResource(label)) }
        },
        dismissButton = {
            TextButton({ confirm = false }) { Text(stringResource(R.string.cancel)) }
        })
}

@Composable
internal fun PlayerDownload(video: VideoSummary) {
    val store = LocalDownloads.current ?: return
    if (video.isLiveNow || video.isScheduled) return
    val row = downloadRows().find { it.contentCode == video.contentCode }
    if (row == null) {
        FilledTonalButton(haptic { store.enqueue(video) }) {
            Icon(ImageVector.vectorResource(R.drawable.ic_download), null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.downloads))
        }
    } else {
        DownloadActions(row, store, player = true)
    }
}

@Composable
internal fun DownloadErrorText(message: String) {
    Text(message, Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodyMedium, softWrap = true)
}

@Composable
private fun DownloadActions(row: OfflineDownload, store: OfflineDownloadRepository, player: Boolean) {
    val code = row.contentCode
    if (row.status == FAILED || row.status == COMPLETED) row.errorMessage?.let { DownloadErrorText(it) }
    if (row.status == PAUSED && !row.manualPause) Text(stringResource(R.string.download_wait))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (row.status) {
            COMPLETED -> {
                if (player) Icon(ImageVector.vectorResource(R.drawable.ic_check),
                    stringResource(R.string.download_saved), Modifier.align(Alignment.CenterVertically))
                if (row.saveComments && !player) {
                    val refreshing by store.refreshingComments.collectAsStateWithLifecycle()
                    if (code in refreshing) CircularProgressIndicator(Modifier.size(24.dp).align(Alignment.CenterVertically))
                    else TextButton(haptic { store.refreshComments(code) }) {
                        Text(stringResource(R.string.download_comments_refresh))
                    }
                }
                DeleteButton(R.string.download_delete) { store.delete(code) }
            }
            FAILED -> TextButton(haptic { store.retry(code) }) { Text(stringResource(R.string.retry)) }
            else -> {
                if (player) {
                    if (row.status == QUEUED) CircularProgressIndicator(Modifier.size(24.dp).align(Alignment.CenterVertically))
                    else CircularProgressIndicator({ row.progressPercent / 100f }, Modifier.size(24.dp).align(Alignment.CenterVertically))
                }
                TextButton(haptic { store.pause(code, !row.manualPause) }) {
                    Text(stringResource(if (row.manualPause) R.string.download_resume else R.string.player_pause))
                }
            }
        }
        if (row.status != COMPLETED) TextButton(haptic { store.delete(code) }) {
            Text(stringResource(R.string.cancel))
        }
    }
}

@Composable
internal fun DownloadsScreen(play: (OfflineDownload) -> Unit) {
    val store = LocalDownloads.current ?: return
    val rows = downloadRows()
    if (rows.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(ImageVector.vectorResource(R.drawable.ic_download), null, Modifier.size(52.dp),
                tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.download_empty), style = MaterialTheme.typography.titleMedium)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 800.dp).fillMaxWidth(),
        contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for (saved in listOf(false, true)) {
            val group = rows.filter { (it.status == COMPLETED) == saved }
            if (group.isEmpty()) continue
            item { Heading(if (saved) R.string.download_saved else R.string.download_active) }
            items(group, key = { it.contentCode }) { row ->
                val action = if (saved) Modifier.clickable(onClickLabel = stringResource(R.string.download_play)) {
                    play(row)
                } else Modifier
                Card(Modifier.fillMaxWidth().then(action), colors = cardColors(), border = cardBorder()) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val thumbnails = LocalDownloads.current?.thumbnails
                            val image by produceState<Any?>(null, row.contentCode, row.thumbnailUrl, row.status, row.mediaUri) {
                                value = thumbnails?.localModel(row.contentCode, row.thumbnailUrl)
                            }
                            Artwork(image, Modifier.fillMaxWidth(.32f).aspectRatio(16f / 9))
                            Column(Modifier.weight(1f)) {
                                Text(row.title, style = MaterialTheme.typography.titleMedium)
                                Text(listOfNotNull(row.siteName, row.displayDate?.take(10)).joinToString("  "),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Pill(qualityName(row.quality))
                            if (row.saveComments) Pill(stringResource(R.string.download_comments, row.danmakuCount))
                            if (row.status == QUEUED) Pill(stringResource(R.string.download_queued))
                            if (row.manualPause) Pill(stringResource(R.string.download_paused))
                        }
                        if (!saved && row.status != FAILED) LinearProgressIndicator({ row.progressPercent / 100f }, Modifier.fillMaxWidth())
                        Text(stringResource(R.string.download_progress, row.progressPercent.toInt(),
                            row.bytesDownloaded / 1_000_000.0), style = MaterialTheme.typography.bodySmall)
                        DownloadActions(row, store, player = false)
                    }
                }
            }
        }
    }
}
