@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle as observe
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.data.DownloadStatus
import me.shedaniel.nicochannel.core.data.OfflineDownload
import me.shedaniel.nicochannel.core.designsystem.*
import me.shedaniel.nicochannel.core.model.*

@Composable
private fun link(url: String): () -> Unit {
    val handler = LocalUriHandler.current
    val open = LocalOpenLink.current ?: handler::openUri
    return {
        if (url.toUri().scheme == "https") runCatching { open(url) }
    }
}

private fun videoGridColumns(maxWidth: Dp, screenWidthDp: Int, fontScale: Float): Int = when {
    maxWidth >= 1040.dp -> if (fontScale > 1.3f) 2 else 3
    maxWidth >= 520.dp && screenWidthDp >= 600 && fontScale <= 1.3f -> 2
    else -> 1
}

@Composable
internal fun HomeScreen(home: HomeViewModel, model: ChannelsViewModel, play: (String) -> Unit, open: (Long) -> Unit) {
    val channels by model.all.observeData(emptyList())
    val names = remember(channels) { channels.associate { it.id to it.name } }
    val videos by home.videos.observeData(emptyList())
    val banners by home.banners.observeData(emptyList())
    val headlines by home.headlines.observeData(emptyList())
    val refreshing by home.refreshing.observe()
    val cached by home.cachedVideos.observeData(emptyList())
    val (following, recent, live, latest) = remember(channels, cached, videos) { homeFeed(channels, cached, videos) }
    PullToRefreshBox(refreshing, { home.refresh() }, Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = videoGridColumns(maxWidth, LocalConfiguration.current.screenWidthDp, LocalDensity.current.fontScale)
            val cardWidth = minOf(340.dp, maxWidth * .78f)
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(),
                contentPadding = PaddingValues(if (columns > 1) 20.dp else 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        if (banners.isNotEmpty()) {
                            val pager = rememberPagerState { banners.size }
                            HorizontalPager(pager, pageSpacing = 12.dp) { index ->
                                val banner = banners[index]
                                Artwork(banner.imageUrl, Modifier.fillMaxWidth().aspectRatio(2.6f)
                                    .clickable(onClick = link(banner.url)).semantics { contentDescription = banner.title })
                            }
                            Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.Center) {
                                repeat(banners.size) { i ->
                                    val active = i == pager.currentPage
                                    val width by androidx.compose.animation.core.animateDpAsState(if (active) 22.dp else 6.dp)
                                    Box(Modifier.padding(2.dp).size(width, 6.dp).background(
                                        if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                        CircleShape))
                                }
                            }
                        }
                        if (following.isNotEmpty()) {
                            Heading(R.string.followed_channels)
                            val liveLabel = stringResource(R.string.live_now)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(following, key = { it.id }) { channel ->
                                    Column(Modifier.width(104.dp).clip(MaterialTheme.shapes.medium)
                                        .clickable { open(channel.id) }.padding(6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box {
                                            ChannelAvatar(channel, 60.dp)
                                            if (channel.isLiveNow) Badge(Modifier.align(Alignment.BottomEnd)
                                                .size(14.dp).border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
                                                .semantics { contentDescription = liveLabel })
                                        }
                                        Text(channel.name, style = MaterialTheme.typography.labelMedium,
                                            maxLines = if (LocalDensity.current.fontScale > 1.3f) Int.MAX_VALUE else 2,
                                            overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                        if (recent.isNotEmpty()) Heading(R.string.from_follows)
                    }
                }
                items(recent, key = { "follow/${it.contentCode}" }) { VideoCard(it, model, play, names[it.siteId]) }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        if (live.isNotEmpty()) {
                            Heading(R.string.live_upcoming)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(live, key = { it.contentCode }) {
                                    Box(Modifier.width(cardWidth)) { VideoCard(it, model, play, names[it.siteId]) }
                                }
                            }
                        }
                        if (headlines.isNotEmpty()) {
                            Heading(R.string.headlines)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(headlines) { item ->
                                    Surface(link(item.url), Modifier.widthIn(max = cardWidth),
                                        color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium) {
                                        Text(item.title, Modifier.padding(12.dp))
                                    }
                                }
                            }
                        }
                        if (latest.isNotEmpty()) Heading(R.string.latest)
                        if (!refreshing && recent.isEmpty() && videos.isEmpty() && headlines.isEmpty() && banners.isEmpty())
                            EmptyState(retry = { home.refresh() })
                    }
                }
                items(latest, key = { it.contentCode }) { VideoCard(it, model, play, names[it.siteId]) }
            }
        }
    }
}

@Composable
internal fun VideoDirectory(home: HomeViewModel, model: ChannelsViewModel, live: Boolean, play: (String) -> Unit) {
    val videos by home.videos.observeData(emptyList())
    val channels by model.all.observeData(emptyList())
    val names = remember(channels) { channels.associate { it.id to it.name } }
    val refreshing by home.refreshing.observe()
    val results = videos.directory(live)
    PullToRefreshBox(refreshing, { home.refresh() }, Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Adaptive(280.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) { Heading(if (live) R.string.lives else R.string.videos) }
            items(results, key = { it.contentCode }) { VideoCard(it, model, play, names[it.siteId]) }
            if (results.isEmpty() && !refreshing) item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState { home.refresh() }
            }
        }
    }
}

@Composable
internal fun ChannelsScreen(model: ChannelsViewModel, selected: Long?, open: (Long) -> Unit,
    read: (Long, String) -> Unit, play: (String) -> Unit, split: Boolean) {
    val all by model.all.observeData(emptyList())
    val list by model.channels.observeData(emptyList())
    val filter by model.filter.observe()
    val tag by model.hashtag.observe()
    val current = selected ?: list.firstOrNull()?.id
    Row {
        LazyColumn(Modifier.weight(if (split) .35f else 1f).fillMaxHeight(), contentPadding = PaddingValues(12.dp)) {
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val labels = listOf(R.string.all_items, R.string.following, R.string.live_now)
                    ChannelFilter.entries.forEach {
                        Choice(stringResource(labels[it.ordinal]), it == filter) { model.filter.value = it }
                    }
                }
                val scroll = rememberLazyListState()
                Box(Modifier.fillMaxWidth()) {
                    LazyRow(state = scroll, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items((all.flatMap { it.hashtags } + listOfNotNull(tag)).distinct()) { value ->
                            Choice(stringResource(R.string.tag, value.removePrefix("#")), value == tag) {
                                model.hashtag.value = value.takeUnless { it == tag }
                            }
                        }
                    }
                    val edge = MaterialTheme.colorScheme.surface
                    if (scroll.canScrollForward || scroll.canScrollBackward) {
                        Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                            0f to if (scroll.canScrollBackward) edge else Color.Transparent,
                            .08f to Color.Transparent, .92f to Color.Transparent,
                            1f to if (scroll.canScrollForward) edge else Color.Transparent)))
                    }
                }
            }
            items(list, key = { it.id }) { ChannelRow(it, split && current == it.id, open) }
            if (list.isEmpty()) item { EmptyState { model.runAction { model.repo.refreshPortal(force = true) } } }
        }
        if (split && current != null) {
            VerticalDivider()
            Box(Modifier.weight(.65f)) { key(current) { ChannelScreen(current, model, { read(current, it) }, play) } }
        }
    }
}

@Composable
internal fun ChannelScreen(id: Long, model: ChannelsViewModel, read: (String) -> Unit, play: (String) -> Unit) {
    val repo = model.repo
    val detail by remember(id) { repo.channel(id) }.observeData(null)
    val all by model.all.observeData(emptyList())
    val videos by remember(id) { repo.videos(id) }.observeData(emptyList())
    val articles by remember(id) { repo.articles(id) }.observeData(emptyList())
    val channel = all.find { it.id == id } ?: detail?.summary
    val retry: () -> Unit = { model.runAction { repo.refreshChannel(id, force = true) } }
    LaunchedEffect(id) { model.runAction { repo.refreshChannel(id) } }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val scheme = MaterialTheme.colorScheme.withChannelAccent(detail?.customAccentHex ?: channel?.accentColorHex)
    MaterialTheme(colorScheme = scheme) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = videoGridColumns(maxWidth, LocalConfiguration.current.screenWidthDp, LocalDensity.current.fontScale)
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (channel != null) item(span = { GridItemSpan(maxLineSpan) }) {
                    ChannelHeader(channel, detail, model)
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    PrimaryTabRow(selectedTabIndex = tab) {
                        listOf(R.string.videos, R.string.lives, R.string.articles).forEachIndexed { i, label ->
                            Tab(selected = tab == i, onClick = haptic { tab = i }, text = { Text(stringResource(label)) })
                        }
                    }
                }
                if (tab == 2) {
                    items(articles, key = { it.articleCode }) { ArticleRow(it, read) }
                    if (articles.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState(retry = retry) }
                } else {
                    val filtered = videos.directory(live = tab == 1)
                    items(filtered, key = { it.contentCode }) { VideoCard(it, model, play, channel?.name) }
                    if (filtered.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyState(retry = retry) }
                }
            }
        }
    }
}

@Composable
private fun ChannelHeader(channel: ChannelSummary, detail: ChannelDetail?, model: ChannelsViewModel) {
    val scheme = MaterialTheme.colorScheme
    var expanded by rememberSaveable(channel.id) { mutableStateOf(false) }
    var overflow by remember(channel.description) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
        .background(Brush.verticalGradient(listOf(scheme.primaryContainer, scheme.surface)))) {
        (channel.coverUrl ?: detail?.banners?.firstOrNull()?.imageUrl)?.let {
            Artwork(it, Modifier.fillMaxWidth().aspectRatio(4f))
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val follow: @Composable () -> Unit = {
                Button(haptic { model.follow(channel) }, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                    Icon(if (channel.isFollowing) ImageVector.vectorResource(R.drawable.ic_check) else ImageVector.vectorResource(R.drawable.ic_add), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(if (channel.isFollowing) R.string.following else R.string.follow))
                }
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val inline = maxWidth >= 420.dp && LocalDensity.current.fontScale <= 1.3f
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        ChannelAvatar(channel, 68.dp, ring = true)
                        Text(channel.name, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        if (inline) follow()
                    }
                    if (!inline) follow()
                }
            }
            if (channel.description.isNotBlank()) {
                Text(linkedDescription(channel.description), Modifier.animateContentSize(), maxLines = if (expanded) Int.MAX_VALUE else 3,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
                    onTextLayout = { if (!expanded) overflow = it.hasVisualOverflow })
                if (expanded || overflow) TextButton({ expanded = !expanded }) {
                    Text(stringResource(if (expanded) R.string.less else R.string.more))
                }
            }
        }
    }
}

@Composable
internal fun SearchScreen(search: SearchViewModel, model: ChannelsViewModel, open: (Long) -> Unit,
    read: (String) -> Unit, play: (String) -> Unit) {
    val query by search.query.observe()
    val filter by search.filter.observe()
    val data by search.results.observeData(emptyResults)
    val channels by model.all.observeData(emptyList())
    LazyVerticalGrid(GridCells.Adaptive(300.dp),
        Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 840.dp).fillMaxWidth().imePadding(),
        contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                OutlinedTextField(query, { search.query.value = it }, Modifier.fillMaxWidth(), singleLine = true,
                    placeholder = { Text(stringResource(R.string.search_hint)) }, leadingIcon = { Icon(ImageVector.vectorResource(R.drawable.ic_search), null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton({ search.query.value = "" }) {
                            Icon(ImageVector.vectorResource(R.drawable.ic_clear), stringResource(R.string.clear_query))
                        }
                    }, shape = MaterialTheme.shapes.medium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val labels = listOf(R.string.all_items, R.string.videos, R.string.lives, R.string.articles, R.string.channels)
                    SearchFilter.entries.forEach {
                        Choice(stringResource(labels[it.ordinal]), filter == it) { search.filter.value = it }
                    }
                }
            }
        }
        if (query.isBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
            val tags = remember(channels) { channels.flatMap { it.hashtags }.distinct().take(16) }
            Column(Modifier.fillMaxWidth().padding(top = 36.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(ImageVector.vectorResource(R.drawable.ic_search), null, Modifier.size(72.dp)
                    .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape).padding(16.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Text(stringResource(R.string.discovery), style = MaterialTheme.typography.titleLarge)
                FlowRow(Modifier.widthIn(max = 600.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                    tags.forEach { tag ->
                        val keyword = tag.removePrefix("#")
                        Choice(stringResource(R.string.tag, keyword), false) { search.query.value = keyword }
                    }
                }
            }
        }
        items(data.channels) { ChannelRow(it, false, open) }
        items(data.videos) { VideoCard(it, model, play) }
        items(data.articles) { ArticleRow(it, read) }
        if (query.isNotBlank() && data == emptyResults) item(span = { GridItemSpan(maxLineSpan) }) {
            EmptyState(R.string.no_results) { search.retry.value++ }
        }
    }
}

@Composable
internal fun NotificationsScreen(home: HomeViewModel, notifications: List<NotificationItem>) {
    LaunchedEffect(Unit) { home.refreshNotifications() }
    val refreshing by home.refreshingNotifications.observe()
    val retry: () -> Unit = { home.refreshNotifications(force = true) }
    val headlines by home.headlines.observeData(emptyList())
    val news = remember(notifications, headlines) {
        val urls = notifications.mapNotNullTo(mutableSetOf()) { it.url }
        val extra = headlines.filter { it.url.isBlank() || urls.add(it.url) }.map {
            NotificationItem("headline/${it.id}", it.title, "", it.url, it.publishedAt.orEmpty(), isRead = true)
        }
        (notifications + extra).sortedByDescending { it.createdAt }
    }
    val context = LocalContext.current
    PullToRefreshBox(refreshing, retry, Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().wrapContentWidth().widthIn(max = 840.dp).fillMaxWidth(),
            contentPadding = PaddingValues(16.dp)) {
            if (news.isEmpty() && !refreshing) item { EmptyState(R.string.no_notifications, retry) }
            items(news, key = { it.id }) { alert ->
                val click: (() -> Unit)? = alert.url?.takeIf { it.toUri().scheme == "https" }?.let { url ->
                    { ExternalBrowserHelper.open(context, url) }
                }
                Column(Modifier.fillMaxWidth().then(if (click == null) Modifier else Modifier.clickable(onClick = click))
                    .padding(vertical = 14.dp)) {
                    if (!alert.isRead) Icon(ImageVector.vectorResource(R.drawable.ic_circle), stringResource(R.string.unread),
                        Modifier.size(10.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(alert.title, style = MaterialTheme.typography.titleMedium)
                    if (alert.body.isNotBlank()) Text(alert.body, style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary)
                    Text(alert.createdAt, style = MaterialTheme.typography.labelMedium)
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
internal fun ArticleList(id: Long, model: ChannelsViewModel, read: (String) -> Unit) {
    val articles by remember(id) { model.repo.articles(id) }.observeData(emptyList())
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(articles, key = { it.articleCode }) { ArticleRow(it, read) }
        if (articles.isEmpty()) item { EmptyState { model.runAction { model.repo.refreshChannel(id, force = true) } } }
    }
}

internal val LocalPlayDownload = compositionLocalOf<((OfflineDownload) -> Unit)?> { null }

internal enum class CardDownloadAction { DOWNLOAD, CANCEL, PLAY, DELETE, RETRY }

internal fun cardDownloadActions(status: DownloadStatus?, video: VideoSummary): List<CardDownloadAction> =
    when (status) {
        null -> if (video.isLiveNow || video.isScheduled) emptyList() else listOf(CardDownloadAction.DOWNLOAD)
        DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING, DownloadStatus.PAUSED -> listOf(CardDownloadAction.CANCEL)
        DownloadStatus.COMPLETED -> listOf(CardDownloadAction.PLAY, CardDownloadAction.DELETE)
        DownloadStatus.FAILED -> listOf(CardDownloadAction.RETRY, CardDownloadAction.DELETE)
    }

@Composable
internal fun VideoActionsSheet(video: VideoSummary, model: ChannelsViewModel, play: (String) -> Unit, dismiss: () -> Unit) {
    val store = LocalDownloads.current
    val playDownload = LocalPlayDownload.current
    val code = video.contentCode
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(video.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            HorizontalDivider()
            if (store != null) {
                // Wait for Room before offering an action on a potentially saved video.
                val rows by store.downloads.observe(initialValue = null)
                val row = rows?.find { it.contentCode == code }
                if (rows == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else for (action in cardDownloadActions(row?.status, video)) {
                    when (action) {
                        CardDownloadAction.DOWNLOAD -> FilledTonalButton({
                            store.enqueue(video)
                            dismiss()
                        }, Modifier.fillMaxWidth()) {
                            Icon(ImageVector.vectorResource(R.drawable.ic_download), null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.downloads))
                        }
                        CardDownloadAction.CANCEL -> TextButton({ store.delete(code); dismiss() }) {
                            Text(stringResource(R.string.download_cancel))
                        }
                        CardDownloadAction.PLAY -> FilledTonalButton({
                            if (playDownload != null) playDownload(requireNotNull(row)) else play(code)
                            dismiss()
                        }, Modifier.fillMaxWidth()) {
                            Icon(ImageVector.vectorResource(R.drawable.ic_playarrow), null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.download_play))
                        }
                        CardDownloadAction.DELETE -> DeleteButton(R.string.download_delete) { store.delete(code); dismiss() }
                        CardDownloadAction.RETRY -> TextButton({ store.retry(code); dismiss() }) {
                            Text(stringResource(R.string.retry))
                        }
                    }
                }
            }
            TextButton({ model.like(video); dismiss() }) {
                Icon(ImageVector.vectorResource(if (video.isLiked) R.drawable.ic_favorite else R.drawable.ic_favoriteborder), null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(if (video.isLiked) R.string.unlike else R.string.like))
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
