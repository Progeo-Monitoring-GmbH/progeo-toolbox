package com.progeo.toolbox.ui

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

@SuppressLint("SetJavaScriptEnabled")
@Composable
actual fun RouterWebView(url: String, reload: Int, modifier: Modifier) {
    var view by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    AndroidView(
        factory = { context ->
            // Debug builds: inspect the router's pages from Chrome (chrome://inspect).
            WebView.setWebContentsDebuggingEnabled(context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadWithOverviewMode = true
                settings.useWideViewPort = true
                settings.builtInZoomControls = true
                settings.displayZoomControls = false
                webViewClient = object : WebViewClient() {
                    override fun doUpdateVisitedHistory(v: WebView, u: String?, isReload: Boolean) {
                        canGoBack = v.canGoBack()
                    }
                }
                loadUrl(url)
                view = this
            }
        },
        onRelease = { it.destroy() },
        modifier = modifier,
    )
    LaunchedEffect(reload) { if (reload > 0) view?.reload() }
    BackHandler(enabled = canGoBack) { view?.goBack() }
}
