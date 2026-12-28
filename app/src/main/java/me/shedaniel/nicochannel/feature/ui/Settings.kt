@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle as observe
import coil3.SingletonImageLoader
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.model.*

@Composable
private fun Toggle(label: Int, selected: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(selected, role = Role.Switch, onValueChange = change)
        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(label), Modifier.weight(1f).padding(end = 12.dp))
        Switch(selected, onCheckedChange = null)
    }
}

@Composable
private fun Quality(label: Int, quality: VideoQuality, change: (VideoQuality) -> Unit) {
    Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val qualities = if (label == R.string.download_quality) listOf(VideoQuality.AUTO, VideoQuality.P1080,
            VideoQuality.P720, VideoQuality.P480, VideoQuality.P360, VideoQuality.AUDIO_ONLY)
            else VideoQuality.entries.filterNot { it == VideoQuality.AUDIO_ONLY }
        qualities.forEach {
            val name = qualityName(it)
            Choice(name, quality == it) { change(it) }
        }
    }
}

@Composable
internal fun Adjustment(label: Int, value: Float, range: ClosedFloatingPointRange<Float>,
    intervals: Int, change: (Float) -> Unit) {
    var drag by remember { mutableStateOf<Float?>(null) }
    val current = drag ?: value
    val display = if (label == R.string.opacity) stringResource(R.string.percent, (current * 100).roundToInt())
        else stringResource(R.string.factor, current)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label))
        Text(display, color = MaterialTheme.colorScheme.primary)
    }
    val description = stringResource(label)
    Slider(current, { drag = it }, Modifier.semantics {
        contentDescription = description
        stateDescription = display
    }, valueRange = range, steps = intervals - 1, onValueChangeFinished = {
        drag?.let(change)
        drag = null
    })
}

private fun LazyListScope.section(title: Int, content: @Composable ColumnScope.() -> Unit) {
    item(key = title) {
        Card(Modifier.fillMaxWidth(), colors = cardColors(), border = cardBorder(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(title), style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary)
                content()
            }
        }
    }
}

@Composable
internal fun SettingsScreen(model: SettingsViewModel, config: AppSettings, login: () -> Unit) {
    val signedIn by model.session.isSignedIn.observe()
    val usage by model.telemetry.snapshot.observe()
    val context = LocalContext.current
    val downloads = LocalDownloads.current
    val scope = rememberCoroutineScope()
    var cleared by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 720.dp).fillMaxWidth(),
        contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        section(R.string.account) {
            FilledTonalButton({ if (signedIn) model.logout() else login() }) {
                Text(stringResource(if (signedIn) R.string.logout else R.string.login))
            }
        }
        section(R.string.theme) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val labels = listOf(R.string.system_theme, R.string.light, R.string.dark)
                ThemeMode.entries.forEach { mode ->
                    Choice(stringResource(labels[mode.ordinal]), mode == config.themeMode) {
                        model.update { it.copy(themeMode = mode) }
                    }
                }
            }
        }
        section(R.string.downloads) {
            Quality(R.string.download_quality, config.downloadQuality) { q -> model.update { it.copy(downloadQuality = q) } }
            Toggle(R.string.download_wifi, config.downloadOnWifiOnly) { on -> model.update { it.copy(downloadOnWifiOnly = on) } }
            Toggle(R.string.download_roaming, config.downloadAllowRoaming) { on -> model.update { it.copy(downloadAllowRoaming = on) } }
            Toggle(R.string.download_danmaku, config.downloadDanmaku) { on -> model.update { it.copy(downloadDanmaku = on) } }
            HorizontalDivider()
            val rows = downloadRows()
            val bytes = downloads?.storageBytes?.observe(0L)?.value ?: 0L
            Text(stringResource(R.string.download_space, bytes / 1_000_000.0))
            if (downloads != null && rows.isNotEmpty()) DeleteButton(R.string.download_delete_all) {
                scope.launch { downloads.deleteAll() }
            }
        }
        section(R.string.quality) {
            Quality(R.string.wifi, config.wifiMaxQuality) { q -> model.update { it.copy(wifiMaxQuality = q) } }
            HorizontalDivider()
            Quality(R.string.cellular, config.cellularMaxQuality) { q -> model.update { it.copy(cellularMaxQuality = q) } }
            HorizontalDivider()
            Toggle(R.string.roaming, config.allowPlaybackOnRoaming) { on ->
                model.update { it.copy(allowPlaybackOnRoaming = on) }
            }
            HorizontalDivider()
            Toggle(R.string.prefetch, config.prefetchThumbnailsOnCellular) { on ->
                model.update { it.copy(prefetchThumbnailsOnCellular = on) }
            }
        }
        section(R.string.danmaku) {
            Toggle(R.string.show_comments, config.danmakuEnabled) { on -> model.update { it.copy(danmakuEnabled = on) } }
            AnimatedVisibility(config.danmakuEnabled) {
                Column {
                    HorizontalDivider()
                    Adjustment(R.string.opacity, config.danmakuOpacity, .1f..1f, 9) { v ->
                        model.update { it.copy(danmakuOpacity = v) }
                    }
                    HorizontalDivider()
                    Adjustment(R.string.speed, config.danmakuSpeed, .5f..2f, 6) { v ->
                        model.update { it.copy(danmakuSpeed = v) }
                    }
                    HorizontalDivider()
                    Adjustment(R.string.font_size, config.danmakuFontScale, .5f..2f, 6) { v ->
                        model.update { it.copy(danmakuFontScale = v) }
                    }
                }
            }
        }
        section(R.string.playback) {
            Toggle(R.string.background_audio, config.backgroundAudioEnabled) { on ->
                model.update { it.copy(backgroundAudioEnabled = on) }
            }
            HorizontalDivider()
            Adjustment(R.string.default_speed, config.defaultPlaybackSpeed, .5f..2f, 6) { v ->
                model.update { it.copy(defaultPlaybackSpeed = v) }
            }
            HorizontalDivider()
            OutlinedButton({
                model.runAction {
                    model.repo.clearCache()
                    val loader = SingletonImageLoader.get(context)
                    loader.memoryCache?.clear()
                    withContext(Dispatchers.IO) { loader.diskCache?.clear() }
                    cleared = true
                }
            }) { Text(stringResource(R.string.clear_cache)) }
            if (cleared) Text(stringResource(R.string.cache_cleared))
        }
        section(R.string.network_usage) {
            val labels = listOf(R.string.portal, R.string.channels, R.string.video_detail,
                R.string.session, R.string.comments, R.string.articles, R.string.search,
                R.string.auth, R.string.mutations, R.string.images, R.string.downloads)
            TelemetryCategory.entries.forEach {
                Usage(labels[it.ordinal], usage.counts[it] ?: 0L, usage.bytes[it] ?: 0L)
            }
            HorizontalDivider()
            Usage(R.string.total, usage.totalRequests, usage.totalBytes)
            TextButton(model.telemetry::reset) { Text(stringResource(R.string.reset)) }
        }
    }
}

@Composable
private fun Usage(label: Int, count: Long, bytes: Long) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(label), style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.usage, count, bytes), style = MaterialTheme.typography.bodySmall)
    }
}
