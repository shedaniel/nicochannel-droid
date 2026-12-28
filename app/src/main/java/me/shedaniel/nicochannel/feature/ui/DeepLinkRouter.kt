package me.shedaniel.nicochannel.feature.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.compose.runtime.staticCompositionLocalOf

internal object ExternalBrowserHelper {
    fun open(context: Context, url: String): Boolean {
        val uri = Uri.parse(url)
        if (uri.scheme?.lowercase() !in listOf("http", "https") || uri.host.isNullOrBlank()) return false
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE)
        val browsers = context.packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
        for (browser in browsers) {
            val name = browser.activityInfo.packageName
            if (name == context.packageName || !browser.activityInfo.exported) continue
            val intent = Intent(probe).setData(uri.normalizeScheme()).setPackage(name)
            if (runCatching { context.startActivity(intent) }.isSuccess) return true
        }
        return false
    }
}

internal class PendingLink(val url: String, val cold: Boolean = false)
internal val LocalOpenLink = staticCompositionLocalOf<((String) -> Unit)?> { null }
