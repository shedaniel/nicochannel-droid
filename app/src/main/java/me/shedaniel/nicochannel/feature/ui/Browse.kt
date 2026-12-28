@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle as observe
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.designsystem.*
import me.shedaniel.nicochannel.core.model.*

@Composable
private fun link(url: String): () -> Unit {
    val handler = LocalUriHandler.current
    return {
        if (url.toUri().scheme == "https") runCatching { handler.openUri(url) }
    }
}

@Composable
internal fun HomeScreen(home: HomeViewModel, model: ChannelsViewModel, play: (String) -> Unit) {
    val videos by home.videos.observeData(emptyList())
    val banners by home.banners.observeData(emptyList())
    val headlines by home.headlines.observeData(emptyList())
    val refreshing by home.refreshing.observe()
    val live = videos.filter { it.isLiveNow }
    val latest = videos.filterNot { it.isLiveNow }
    PullToRefreshBox(refreshing, { home.refresh() }, Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = when {
                maxWidth >= 1040.dp -> 3
                maxWidth >= 520.dp && LocalConfiguration.current.screenWidthDp >= 600 -> 2
                else -> 1
            }
            val cardWidth = minOf(340.dp, maxWidth * .78f)
            LazyVerticalGrid(GridCells.Fixed(columns), Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                        if (live.isNotEmpty()) {
                            Heading(R.string.live_now)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(live, key = { it.contentCode }) {
                                    Box(Modifier.width(cardWidth)) { VideoCard(it, model, play) }
                                }
                            }
                        }
                        if (latest.isNotEmpty()) Heading(R.string.latest)
                        if (!refreshing && videos.isEmpty() && headlines.isEmpty() && banners.isEmpty())
                            EmptyState(retry = { home.refresh() })
                    }
                }
                items(latest, key = { it.contentCode }) { VideoCard(it, model, play) }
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
        LazyColumn(Modifier.weight(if (split) .4f else 1f).fillMaxHeight(), contentPadding = PaddingValues(12.dp)) {
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val labels = listOf(R.string.all_items, R.string.following, R.string.live_now)
                    ChannelFilter.entries.forEach {
                        Choice(stringResource(labels[it.ordinal]), it == filter) { model.filter.value = it }
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items((all.flatMap { it.hashtags } + listOfNotNull(tag)).distinct()) { value ->
                        Choice(stringResource(R.string.tag, value.removePrefix("#")), value == tag) {
                            model.hashtag.value = value.takeUnless { it == tag }
                        }
                    }
                }
            }
            items(list, key = { it.id }) { ChannelRow(it, split && current == it.id, open) }
            if (list.isEmpty()) item { EmptyState { model.runAction { model.repo.refreshPortal(force = true) } } }
        }
        if (split && current != null) {
            VerticalDivider()
            Box(Modifier.weight(.6f)) { key(current) { ChannelScreen(current, model, { read(current, it) }, play) } }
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
    var expanded by rememberSaveable { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme.withChannelAccent(detail?.customAccentHex ?: channel?.accentColorHex)
    MaterialTheme(colorScheme = scheme) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (channel != null) item {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = scheme.primaryContainer,
                    contentColor = scheme.onPrimaryContainer) {
                    Column(Modifier.fillMaxWidth().animateContentSize()) {
                        (channel.coverUrl ?: detail?.banners?.firstOrNull()?.imageUrl)?.let {
                            Artwork(it, Modifier.fillMaxWidth().aspectRatio(3f))
                        }
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Artwork(channel.iconUrl, Modifier.size(64.dp).clip(CircleShape))
                            Text(channel.name, style = MaterialTheme.typography.headlineSmall)
                            Button(haptic { model.follow(channel) }) {
                                Icon(if (channel.isFollowing) Icons.Default.Check else Icons.Default.Add, null)
                                Text(stringResource(if (channel.isFollowing) R.string.following else R.string.follow))
                            }
                            if (channel.description.isNotBlank()) {
                                Text(channel.description, maxLines = if (expanded) Int.MAX_VALUE else 3,
                                    overflow = TextOverflow.Ellipsis)
                                TextButton({ expanded = !expanded }) {
                                    Text(stringResource(if (expanded) R.string.less else R.string.more), color = scheme.onPrimaryContainer)
                                }
                            }
                        }
                    }
                }
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.selectableGroup()) {
                    listOf(R.string.videos, R.string.lives, R.string.articles).forEachIndexed { i, label ->
                        Choice(stringResource(label), tab == i) { tab = i }
                    }
                }
            }
            if (tab == 2) {
                items(articles, key = { it.articleCode }) { ArticleRow(it, read) }
                if (articles.isEmpty()) item { EmptyState(retry = retry) }
            } else {
                val filtered = videos.filter { (it.type == ContentType.LIVE) == (tab == 1) }
                items(filtered, key = { it.contentCode }) { VideoCard(it, model, play) }
                if (filtered.isEmpty()) item { EmptyState(retry = retry) }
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
    LazyColumn(Modifier.fillMaxSize().imePadding(), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            OutlinedTextField(query, { search.query.value = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.search)) }, leadingIcon = { Icon(Icons.Default.Search, null) },
                shape = MaterialTheme.shapes.extraLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val labels = listOf(R.string.all_items, R.string.videos, R.string.lives, R.string.articles, R.string.channels)
                SearchFilter.entries.forEach {
                    Choice(stringResource(labels[it.ordinal]), filter == it) { search.filter.value = it }
                }
            }
        }
        items(data.channels) { ChannelRow(it, false, open) }
        items(data.videos) { VideoCard(it, model, play) }
        items(data.articles) { ArticleRow(it, read) }
        if (query.isNotBlank() && data == emptyResults) item {
            EmptyState(R.string.no_results) { search.retry.value++ }
        }
    }
}

@Composable
internal fun NotificationsScreen(items: List<NotificationItem>, retry: () -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
        if (items.isEmpty()) item { EmptyState(R.string.no_notifications, retry) }
        items(items, key = { it.id }) { alert ->
            val click = alert.url?.let { link(it) }
            Column(Modifier.fillMaxWidth().then(if (click == null) Modifier else Modifier.clickable(onClick = click))
                .padding(vertical = 14.dp)) {
                if (!alert.isRead) Icon(Icons.Default.Circle, stringResource(R.string.unread),
                    Modifier.size(10.dp), tint = MaterialTheme.colorScheme.primary)
                Text(alert.title, style = MaterialTheme.typography.titleMedium)
                Text(alert.body)
                Text(alert.createdAt, style = MaterialTheme.typography.labelMedium)
            }
            HorizontalDivider()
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
