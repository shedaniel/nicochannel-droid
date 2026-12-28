package me.shedaniel.nicochannel.feature.ui

import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import me.shedaniel.nicochannel.core.designsystem.NicoChannelTheme

private val LocalFailureHandler = staticCompositionLocalOf<() -> Unit> { {} }

// An exception from a Room or preferences stream must not escape a composition coroutine.
// Leaving the failed subtree cancels its collectors. Retry creates fresh subscriptions.
@Composable
internal fun DataBoundary(content: @Composable () -> Unit) {
    var failed by remember { mutableStateOf(false) }
    if (failed) {
        NicoChannelTheme { Surface { CrashFallbackScreen { failed = false } } }
    } else {
        CompositionLocalProvider(LocalFailureHandler provides { failed = true }, content = content)
    }
}

@Composable
internal fun <T> Flow<T>.observeData(initial: T): State<T> {
    val failure = LocalFailureHandler.current
    return remember(this, failure) { catch { failure() } }.collectAsStateWithLifecycle(initial)
}
