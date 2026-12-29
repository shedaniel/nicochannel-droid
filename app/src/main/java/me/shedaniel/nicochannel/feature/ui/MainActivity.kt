@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import android.content.Intent
import android.os.Bundle
import androidx.compose.animation.core.tween
import kotlinx.coroutines.CancellationException
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle as observe
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import me.shedaniel.nicochannel.NicoChannelApplication
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.data.*
import me.shedaniel.nicochannel.core.designsystem.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.*
import me.shedaniel.nicochannel.feature.downloads.OfflineDownloadRepository
import me.shedaniel.nicochannel.feature.player.PlayerLaunchRequest
import me.shedaniel.nicochannel.feature.player.PlayerScreen
import me.shedaniel.nicochannel.feature.player.applyPlayerOrientation
import me.shedaniel.nicochannel.feature.player.widePlayer

internal sealed class Page(val key: String) {
    data class Primary(val index: Int) : Page("tab$index")
    data class Detail(val id: Long) : Page("channel$id")
    data class Article(val code: String, val sourceId: Long?) : Page("reader$code")
    data object Alerts : Page("alerts")
}

private val Page.depth get() = when (this) {
    is Page.Primary -> 0
    is Page.Detail -> 1
    is Page.Article -> 2
    Page.Alerts -> 3
}

class MainActivity : ComponentActivity() {
    internal var pendingLink by mutableStateOf<PendingLink?>(null)
    private val openLink: (String) -> Unit = { pendingLink = PendingLink(it) }

    override fun onStart() {
        super.onStart()
        (application as NicoChannelApplication).container.downloads?.onAppForeground()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent, cold = false)
    }

    private fun receive(intent: Intent, cold: Boolean) {
        if (intent.action != Intent.ACTION_VIEW) return
        val url = intent.dataString ?: return
        pendingLink = null
        if (NicoChannelDeepLink.parse(url) == null || (application as NicoChannelApplication).container.repository == null) {
            ExternalBrowserHelper.open(this, url)
            if (cold) finish()
        } else pendingLink = PendingLink(url, cold)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) receive(intent, cold = true)
        if (isFinishing) return
        applyPlayerOrientation(fullscreen = false)
        enableEdgeToEdge()
        val container = (application as NicoChannelApplication).container
        setContent {
            val repository = container.repository
            val settings = container.settings
            val sync = container.syncEngine
            val session = container.session
            val network = container.networkMonitor
            val telemetry = container.telemetry
            val pkce = container.pkce
            if (repository != null && settings != null && sync != null && session != null &&
                network != null && telemetry != null) {
                val browser = remember {
                    object : UriHandler {
                        override fun openUri(uri: String) {
                            check(ExternalBrowserHelper.open(this@MainActivity, uri))
                        }
                    }
                }
                CompositionLocalProvider(LocalOpenLink provides openLink, LocalUriHandler provides browser) {
                    NicoChannelApp(
                        repository, settings, sync, session, network, telemetry,
                        downloads = container.downloads,
                        loginContent = { back ->
                            if (pkce == null) {
                                CrashFallbackScreen(back)
                            } else {
                                val scope = rememberCoroutineScope()
                                val authorization = remember(pkce) { pkce.authorize() }
                                var exchanging by remember { mutableStateOf(false) }
                                var exchangeFailed by remember { mutableStateOf(false) }
                                when {
                                    exchangeFailed -> EmptyState(R.string.login_error) {
                                        exchangeFailed = false
                                        back()
                                    }
                                    exchanging -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator()
                                    }
                                    else -> AuthWebViewScreen(
                                        authorizeUrl = authorization.url,
                                        onCodeCaptured = { code, state ->
                                            exchanging = true
                                            scope.launch {
                                                runCatching {
                                                    val callback = "$REDIRECT?code=${android.net.Uri.encode(code)}" +
                                                        (state?.let { "&state=${android.net.Uri.encode(it)}" } ?: "")
                                                    val tokens = pkce.exchange(callback, authorization)
                                                    session.signIn(tokens)
                                                    runCatching { repository.refreshNotifications(force = true) }
                                                    runCatching { repository.refreshPortal(force = true) }
                                                }.onSuccess {
                                                    back()
                                                }.onFailure {
                                                    exchanging = false
                                                    exchangeFailed = true
                                                }
                                            }
                                        },
                                        onCancel = back,
                                    )
                                }
                            }
                        },
                    )
                }
            } else NicoChannelTheme { Surface { CrashFallbackScreen { recreate() } } }
        }
    }
}

@Composable
fun NicoChannelApp(
    repository: NicoChannelRepository,
    settings: SettingsRepository,
    syncEngine: SyncEngine,
    session: AuthSessionManager,
    networkMonitor: NetworkMonitor,
    telemetry: NetworkTelemetry,
    loginContent: @Composable (onBack: () -> Unit) -> Unit,
    downloads: OfflineDownloadRepository? = null,
    playerContent: (@Composable (contentCode: String, onBack: () -> Unit, onSettings: () -> Unit) -> Unit)? = null,
) {
    val home = viewModel { HomeViewModel(repository, networkMonitor) }
    val channels = viewModel { ChannelsViewModel(repository) }
    val search = viewModel { SearchViewModel(repository, networkMonitor) }
    val prefs = viewModel { SettingsViewModel(settings, session, telemetry, repository) }
    DataBoundary {
        CompositionLocalProvider(LocalDownloads provides downloads) {
            AppShell(home, channels, search, prefs, syncEngine, loginContent, playerContent)
        }
    }
}

@Composable
private fun AppShell(
    home: HomeViewModel,
    channels: ChannelsViewModel,
    search: SearchViewModel,
    prefs: SettingsViewModel,
    syncEngine: SyncEngine,
    loginContent: @Composable (onBack: () -> Unit) -> Unit,
    playerContent: (@Composable (contentCode: String, onBack: () -> Unit, onSettings: () -> Unit) -> Unit)? = null,
) {
    val config by prefs.settings.observeData(AppSettings())
    val dark = when (config.themeMode) {
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
        else -> isSystemInDarkTheme()
    }
    NicoChannelTheme(dark) {
        Surface(Modifier.fillMaxSize()) {
            var tab by rememberSaveable { mutableIntStateOf(0) }
            var channel by rememberSaveable { mutableStateOf<Long?>(null) }
            var article by rememberSaveable { mutableStateOf<String?>(null) }
            var articleSource by rememberSaveable { mutableStateOf<Long?>(null) }
            var video by rememberSaveable { mutableStateOf<String?>(null) }
            var downloadEpoch by rememberSaveable { mutableStateOf<Long?>(null) }
            var minimized by rememberSaveable { mutableStateOf(false) }
            val expanded = video != null && !minimized
            val window = LocalActivity.current?.window
            var login by rememberSaveable { mutableStateOf(false) }
            var alerts by rememberSaveable { mutableStateOf(false) }
            val back: () -> Unit = {
                when {
                    login -> login = false
                    expanded -> video = null
                    alerts -> alerts = false
                    article != null -> article = null
                    channel != null -> channel = null
                    else -> tab = 0
                }
            }
            val nested = alerts || article != null || channel != null
            BackHandler(nested || tab != 0 || expanded || login, back)
            val holder = rememberSaveableStateHolder()
            val notifications by home.notifications.observeData(emptyList())
            val connection by home.connection.observe()
            val status by syncEngine.status.observe()
            val signedIn by prefs.session.isSignedIn.observe()
            val snackbar = remember { SnackbarHostState() }
            val error = stringResource(R.string.action_failed)
            for (model in listOf(home, channels, search, prefs)) {
                val failed by model.failed.observe()
                LaunchedEffect(failed) {
                    if (failed) {
                        snackbar.showSnackbar(error)
                        model.failed.value = false
                    }
                }
            }
            LaunchedEffect(Unit) { home.refresh(force = false) }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                SideEffect {
                    if (window != null) {
                        val bars = WindowCompat.getInsetsController(window, window.decorView)
                        bars.isAppearanceLightStatusBars = !dark && (!expanded || widePlayer)
                        bars.isAppearanceLightNavigationBars = !dark
                    }
                }
                val split = maxWidth >= 840.dp
                val large = LocalDensity.current.fontScale > 1.3f
                val desktop = maxWidth >= 960.dp && !large
                val select: (Int) -> Unit = {
                    tab = it
                    channel = null
                    article = null
                    alerts = false
                }
                val play: (String) -> Unit = { video = it; downloadEpoch = null; minimized = false }
                val read: (String) -> Unit = { articleSource = channel; article = it }
                val open: (Long) -> Unit = { channel = it; article = null }
                val activity = LocalActivity.current as? MainActivity
                val pending = activity?.pendingLink
                LaunchedEffect(pending) {
                    if (pending == null) return@LaunchedEffect
                    val route = NicoChannelDeepLink.parse(pending.url)
                    val id = try {
                        route?.let { (channels.repo as? LocalFirstNicoChannelRepository)?.resolveLink(it) }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) { null }
                    if (activity.pendingLink !== pending) return@LaunchedEffect
                    activity.pendingLink = null
                    if (route == null || (route is NicoChannelDeepLink.Channel && id == null)) {
                        ExternalBrowserHelper.open(activity, pending.url)
                        if (pending.cold) activity.finish()
                        return@LaunchedEffect
                    }
                    login = false
                    alerts = false
                    minimized = video != null
                    when (route) {
                        NicoChannelDeepLink.Home -> select(0)
                        is NicoChannelDeepLink.Video -> play(route.contentCode)
                        is NicoChannelDeepLink.Channel -> open(requireNotNull(id))
                        is NicoChannelDeepLink.Article -> {
                            articleSource = id
                            article = route.articleCode
                        }
                    }
                }
                val playDownload: (OfflineDownload) -> Unit = { row ->
                    play(row.contentCode)
                    downloadEpoch = row.downloadedAtEpochMs
                }
                val main: @Composable (Int) -> Unit = { index ->
                    when (index) {
                        0 -> HomeScreen(home, channels, play, open)
                        1 -> ChannelsScreen(channels, channel, open, { source, code ->
                            articleSource = source
                            article = code
                        }, play, split)
                        2 -> SearchScreen(search, channels, open, read, play)
                        4 -> VideoDirectory(home, channels, live = true, play)
                        5 -> VideoDirectory(home, channels, live = false, play)
                        6 -> NotificationsScreen(home, notifications)
                        7 -> DownloadsScreen(playDownload)
                        else -> SettingsScreen(prefs, config) { login = true }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(!expanded && !login,
                    enter = fadeIn() + scaleIn(initialScale = .96f) + slideInHorizontally { -it / 12 },
                    exit = fadeOut(tween(300)) + scaleOut(targetScale = .96f)) {
                    Row(Modifier.safeDrawingPadding()) {
                        Scaffold(Modifier.weight(1f), contentWindowInsets = WindowInsets(0),
                            snackbarHost = { SnackbarHost(snackbar) },
                            topBar = {
                                Column {
                                    Row(Modifier.fillMaxWidth().padding(horizontal = if (desktop) 20.dp else 8.dp)
                                        .heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                                        if (nested || tab == 3 || tab == 7) IconButton(back) {
                                            Icon(ImageVector.vectorResource(R.drawable.ic_arrowback), stringResource(R.string.back))
                                        }
                                        val title = when {
                                            alerts -> R.string.notifications
                                            article != null -> R.string.articles
                                            channel != null -> R.string.channels
                                            tab == 7 -> R.string.downloads
                                            tab == 3 -> R.string.settings
                                            else -> R.string.app_name
                                        }
                                        val label = stringResource(title)
                                        val accent = MaterialTheme.colorScheme.primary
                                        Text(buildAnnotatedString {
                                            if (title == R.string.app_name && label.endsWith('+')) {
                                                append(label.dropLast(1))
                                                withStyle(SpanStyle(color = accent)) { append(label.last()) }
                                            } else append(label)
                                        }, (if (desktop) Modifier else Modifier.weight(1f))
                                            .clickable { select(0) }.padding(horizontal = 8.dp, vertical = 8.dp),
                                            fontWeight = FontWeight.Black,
                                            style = if (large) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
                                        if (desktop) {
                                            Spacer(Modifier.width(20.dp))
                                            PortalNavigation(tab, select, Modifier.weight(1f))
                                        }
                                        if (tab != 7 && (signedIn || tab == 3 || connection == ConnectionState.OFFLINE)) {
                                            SyncStatusDot(if (connection == ConnectionState.OFFLINE) SyncStatus.OFFLINE else status) {
                                                home.runAction { syncEngine.sync() }
                                            }
                                        } else if (desktop && tab != 7) {
                                            Button({ login = true }, shape = MaterialTheme.shapes.small) {
                                                Text(stringResource(R.string.login))
                                            }
                                        }
                                        IconButton({ alerts = !alerts }) {
                                            BadgedBox(badge = {
                                                if (notifications.any { !it.isRead }) {
                                                    val unread = stringResource(R.string.unread)
                                                    Badge(Modifier.semantics { contentDescription = unread })
                                                }
                                            }) { Icon(ImageVector.vectorResource(R.drawable.ic_notificationsnone), stringResource(R.string.notifications)) }
                                        }
                                        if (tab != 7 && LocalDownloads.current != null) IconButton({ select(7) }) {
                                            val active = downloadRows().any { it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.QUEUED }
                                            BadgedBox(badge = {
                                                if (active) {
                                                    val description = stringResource(R.string.download_active)
                                                    Badge(Modifier.semantics { contentDescription = description })
                                                }
                                            }) { Icon(ImageVector.vectorResource(R.drawable.ic_download), stringResource(R.string.downloads)) }
                                        }
                                        IconButton({ select(3) }) {
                                            Icon(ImageVector.vectorResource(R.drawable.ic_settings), stringResource(R.string.settings))
                                        }
                                    }
                                    if (!desktop && !nested && tab != 3 && tab != 7) PortalNavigation(tab, select, Modifier.fillMaxWidth())
                                    HorizontalDivider()
                                }
                            }) { padding ->
                            val detail = channel?.takeUnless { split && tab == 1 }
                            val route = when {
                                alerts -> Page.Alerts
                                article != null -> Page.Article(article!!, articleSource)
                                detail != null -> Page.Detail(detail)
                                else -> Page.Primary(tab)
                            }
                            AnimatedContent(route, Modifier.fillMaxSize().padding(padding),
                                contentKey = Page::key,
                                transitionSpec = {
                                    val from = initialState
                                    val to = targetState
                                    when {
                                        from is Page.Primary && to is Page.Primary -> {
                                            val direction = if (to.index > from.index) 1 else -1
                                            slideInHorizontally { direction * it } togetherWith
                                                slideOutHorizontally { -direction * it }
                                        }
                                        to.depth < from.depth -> ((slideInHorizontally { -it / 8 } + fadeIn()) togetherWith
                                            slideOutHorizontally { it }).apply { targetContentZIndex = -1f }
                                        else -> slideInHorizontally { it } togetherWith
                                            (scaleOut(targetScale = .95f) + fadeOut())
                                    }
                                }) { page ->
                                CompositionLocalProvider(LocalPlayDownload provides playDownload) {
                                    holder.SaveableStateProvider(page.key) {
                                        when (page) {
                                            Page.Alerts -> NotificationsScreen(home, notifications)
                                            is Page.Article -> Row {
                                                if (split) {
                                                    Box(Modifier.weight(.42f)) {
                                                        if (page.sourceId != null) {
                                                            ArticleList(page.sourceId, channels) { article = it }
                                                        } else main(2)
                                                    }
                                                    VerticalDivider()
                                                }
                                                Box(Modifier.weight(.58f)) { ReaderScreen(page.code, channels) }
                                            }
                                            is Page.Detail -> ChannelScreen(page.id, channels, read, play)
                                            is Page.Primary -> main(page.index)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                androidx.compose.animation.AnimatedVisibility(login,
                    enter = slideInHorizontally { it }, exit = slideOutHorizontally { it }) {
                    Surface(Modifier.fillMaxSize()) { loginContent(back) }
                }
                if (!login) video?.let { code ->
                    val settings: () -> Unit = { video = null; select(3) }
                    if (playerContent != null) playerContent(code, back, settings)
                    else PlayerScreen(
                        request = PlayerLaunchRequest(code, downloadEpochMs = downloadEpoch), onSettings = settings, onBack = { video = null },
                        signedIn = signedIn, onLogin = { login = true },
                        minimized = minimized, onMinimized = { minimized = it },
                        channelRow = { summary ->
                            PlayerChannelRow(summary, channels) {
                                open(summary.siteId)
                                minimized = true
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PortalNavigation(tab: Int, select: (Int) -> Unit, modifier: Modifier) {
    val pages = listOf(0 to R.string.home, 2 to R.string.search, 4 to R.string.lives,
        5 to R.string.videos, 6 to R.string.headlines, 1 to R.string.site_directory)
    val compact = LocalConfiguration.current.screenWidthDp < 600
    val state = rememberLazyListState()
    LaunchedEffect(tab) {
        val index = pages.indexOfFirst { it.first == tab }
        if (index >= 0) state.animateScrollToItem((index - 1).coerceAtLeast(0))
    }
    LazyRow(modifier, state = state, contentPadding = PaddingValues(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        items(pages.size) { i ->
            val (page, label) = pages[i]
            val selected = page == tab
            val ink = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            Column(Modifier.selectable(selected, role = Role.Tab) { select(page) }.width(IntrinsicSize.Max),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.padding(horizontal = if (compact) 7.dp else 14.dp).heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (page == 2) Icon(ImageVector.vectorResource(R.drawable.ic_search), null, Modifier.size(19.dp), tint = ink)
                    Text(stringResource(label), color = ink, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleSmall)
                }
                Spacer(Modifier.fillMaxWidth().height(3.dp).background(if (selected) ink else Color.Transparent))
            }
        }
    }
}
