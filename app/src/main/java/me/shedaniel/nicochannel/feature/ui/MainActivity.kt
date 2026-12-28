@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle as observe
import androidx.lifecycle.viewmodel.compose.viewModel
import me.shedaniel.nicochannel.NicoChannelApplication
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.data.*
import me.shedaniel.nicochannel.core.designsystem.*
import me.shedaniel.nicochannel.core.model.*
import me.shedaniel.nicochannel.core.network.*
import me.shedaniel.nicochannel.feature.player.PlayerLaunchRequest
import me.shedaniel.nicochannel.feature.player.PlayerScreen
import kotlinx.coroutines.launch

private sealed class Page(val key: String) {
    data class Primary(val index: Int) : Page("tab$index")
    data class Detail(val id: Long) : Page("channel$id")
    data class Article(val code: String, val sourceId: Long?) : Page("reader$code")
    data object Alerts : Page("alerts")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
                NicoChannelApp(
                    repository, settings, sync, session, network, telemetry,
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
                                                val callback = "https://nicochannel.jp/auth/callback?code=${android.net.Uri.encode(code)}" +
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
                    playerContent = { contentCode, back, onSettings ->
                        BackHandler(onBack = back)
                        PlayerScreen(request = PlayerLaunchRequest(contentCode), onSettings = onSettings)
                    },
                )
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
    playerContent: @Composable (contentCode: String, onBack: () -> Unit, onSettings: () -> Unit) -> Unit,
) {
    val home = viewModel { HomeViewModel(repository, networkMonitor) }
    val channels = viewModel { ChannelsViewModel(repository) }
    val search = viewModel { SearchViewModel(repository, networkMonitor) }
    val prefs = viewModel { SettingsViewModel(settings, session, telemetry, repository) }
    DataBoundary {
        AppShell(home, channels, search, prefs, syncEngine, loginContent, playerContent)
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
    playerContent: @Composable (contentCode: String, onBack: () -> Unit, onSettings: () -> Unit) -> Unit,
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
            var login by rememberSaveable { mutableStateOf(false) }
            var alerts by rememberSaveable { mutableStateOf(false) }
            val back: () -> Unit = {
                when {
                    video != null -> video = null
                    login -> login = false
                    alerts -> alerts = false
                    article != null -> article = null
                    channel != null -> channel = null
                    else -> tab = 0
                }
            }
            val nested = alerts || article != null || channel != null
            BackHandler(nested || tab != 0 || video != null || login, back)
            val holder = rememberSaveableStateHolder()
            val notifications by home.notifications.observeData(emptyList())
            val connection by home.connection.observe()
            val status by syncEngine.status.observe()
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
                val rail = maxWidth >= 600.dp
                val split = maxWidth >= 840.dp
                val large = LocalDensity.current.fontScale > 1.3f
                val labels = listOf(R.string.home, R.string.channels, R.string.search, R.string.settings)
                val icons = listOf(Icons.Default.Home, Icons.Default.Subscriptions, Icons.Default.Search, Icons.Default.Settings)
                val select: (Int) -> Unit = {
                    tab = it
                    channel = null
                    article = null
                    alerts = false
                }
                val play: (String) -> Unit = { video = it }
                val read: (String) -> Unit = { articleSource = channel; article = it }
                val open: (Long) -> Unit = { channel = it; article = null }
                val main: @Composable (Int) -> Unit = { index ->
                    when (index) {
                        0 -> HomeScreen(home, channels, play)
                        1 -> ChannelsScreen(channels, channel, open, { source, code ->
                            articleSource = source
                            article = code
                        }, play, split)
                        2 -> SearchScreen(search, channels, open, read, play)
                        else -> SettingsScreen(prefs, config) { login = true }
                    }
                }
                when {
                    video != null -> playerContent(video!!, back) { video = null; select(3) }
                    login -> loginContent(back)
                    else -> Row(Modifier.safeDrawingPadding()) {
                        if (rail) NavigationRail(windowInsets = WindowInsets(0)) {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                labels.forEachIndexed { i, label ->
                                    NavigationRailItem(tab == i, { select(i) },
                                        icon = { Icon(icons[i], stringResource(label)) },
                                        label = if (large) null else ({ Text(stringResource(label)) }))
                                }
                            }
                        }
                        Scaffold(Modifier.weight(1f), contentWindowInsets = WindowInsets(0),
                            snackbarHost = { SnackbarHost(snackbar) },
                            topBar = {
                                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    if (nested) IconButton(back) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                                    }
                                    val title = when {
                                        alerts -> R.string.notifications
                                        article != null -> R.string.articles
                                        channel != null -> R.string.channels
                                        tab == 0 -> R.string.app_name
                                        else -> labels[tab]
                                    }
                                    Text(stringResource(title), Modifier.weight(1f).padding(start = 8.dp),
                                        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                    SyncStatusDot(if (connection == ConnectionState.OFFLINE) SyncStatus.OFFLINE else status) {
                                        home.runAction { syncEngine.sync() }
                                    }
                                    IconButton({ alerts = !alerts }) {
                                        BadgedBox(badge = {
                                            if (notifications.any { !it.isRead }) {
                                                val unread = stringResource(R.string.unread)
                                                Badge(Modifier.semantics { contentDescription = unread })
                                            }
                                        }) { Icon(Icons.Default.Notifications, stringResource(R.string.notifications)) }
                                    }
                                }
                            }, bottomBar = {
                                if (!rail && !nested) NavigationBar(windowInsets = WindowInsets(0)) {
                                    labels.forEachIndexed { i, label ->
                                        NavigationBarItem(tab == i, { select(i) },
                                            icon = { Icon(icons[i], stringResource(label)) },
                                            label = if (large) null else ({ Text(stringResource(label)) }))
                                    }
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
                                transitionSpec = {
                                    (fadeIn() + slideInHorizontally { it / 12 }) togetherWith
                                        (fadeOut() + slideOutHorizontally { -it / 12 })
                                }) { page ->
                                holder.SaveableStateProvider(page.key) {
                                    when (page) {
                                        Page.Alerts -> {
                                            LaunchedEffect(Unit) { home.refreshNotifications() }
                                            NotificationsScreen(notifications) { home.refreshNotifications(force = true) }
                                        }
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
        }
    }
}
