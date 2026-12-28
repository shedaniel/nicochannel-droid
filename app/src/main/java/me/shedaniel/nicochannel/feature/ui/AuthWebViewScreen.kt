@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package me.shedaniel.nicochannel.feature.ui

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import me.shedaniel.nicochannel.R
import me.shedaniel.nicochannel.core.network.REDIRECT

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AuthWebViewScreen(
    authorizeUrl: String,
    redirectPrefix: String = REDIRECT,
    onCodeCaptured: (code: String, state: String?) -> Unit,
    onCancel: () -> Unit,
) {
    val capture by rememberUpdatedState(onCodeCaptured)
    val cancel by rememberUpdatedState(onCancel)
    BackHandler { cancel() }
    key(authorizeUrl, redirectPrefix) {
        val redirect = remember { Uri.parse(redirectPrefix) }
        var progress by remember { mutableIntStateOf(0) }
        var failed by remember { mutableStateOf(false) }
        var delivered by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.login), Modifier.weight(1f).padding(start = 16.dp))
                IconButton(onCancel) { Icon(ImageVector.vectorResource(R.drawable.ic_close), stringResource(R.string.cancel)) }
            }
            if (failed) EmptyState(R.string.login_error) { failed = false }
            else {
                if (progress < 100) LinearProgressIndicator({ progress / 100f }, Modifier.fillMaxWidth())
                AndroidView(modifier = Modifier.fillMaxWidth().weight(1f), factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView, newProgress: Int) {
                                progress = newProgress
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            private fun intercept(url: Uri): Boolean {
                                if (url.scheme != redirect.scheme || url.encodedAuthority != redirect.encodedAuthority ||
                                    url.encodedPath != redirect.encodedPath) return url.scheme != "https"
                                if (!delivered) {
                                    val code = url.getQueryParameter("code")
                                    if (code.isNullOrBlank()) failed = true else {
                                        delivered = true
                                        capture(code, url.getQueryParameter("state"))
                                    }
                                }
                                return true
                            }
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                                request.isForMainFrame && intercept(request.url)

                            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                                if (intercept(Uri.parse(url))) view.stopLoading()
                            }

                            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                if (request.isForMainFrame && !delivered) failed = true
                            }
                        }
                        if (Uri.parse(authorizeUrl).scheme == "https") loadUrl(authorizeUrl) else failed = true
                    }
                }, onRelease = {
                    it.stopLoading()
                    it.webChromeClient = null
                    it.webViewClient = WebViewClient()
                    it.destroy()
                })
            }
        }
    }
}
