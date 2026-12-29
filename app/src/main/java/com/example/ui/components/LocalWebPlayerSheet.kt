package com.example.ui.components

import android.annotation.SuppressLint
import android.util.Log
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

private const val TAG_WEB_PLAYER = "TuneLineWebView"

private class HostWebBridge(
    private val onToggleFullscreen: () -> Unit
) {
    @JavascriptInterface
    fun toggleFullscreen() {
        onToggleFullscreen()
    }
}

/**
 * First-class embedded browser view hosted directly inside the TuneLine Host app.
 * Supports landscape tabletop mode, true immersive fullscreen synced with the Web UI,
 * and automatic WebView recovery if the Chromium renderer process ever crashes.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EmbeddedBrowserScreen(
    url: String,
    isServerRunning: Boolean,
    isFullscreen: Boolean,
    onToggleFullscreen: () -> Unit,
    onStartServer: () -> Unit,
    modifier: Modifier = Modifier
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webViewInstanceKey by remember { mutableIntStateOf(0) }
    val latestIsFullscreen by rememberUpdatedState(isFullscreen)
    val latestOnToggleFullscreen by rememberUpdatedState(onToggleFullscreen)

    // Exit fullscreen on system Back press first
    BackHandler(enabled = isFullscreen) {
        latestOnToggleFullscreen()
    }

    // Sync Host immersive fullscreen state into the embedded webpage UI
    LaunchedEffect(isFullscreen, webViewRef) {
        webViewRef?.evaluateJavascript(
            "window.onHostFullscreenChanged && window.onHostFullscreenChanged($isFullscreen);",
            null
        )
    }

    if (!isServerRunning) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Lokaler Webserver ist pausiert", style = MaterialTheme.typography.titleLarge)
                    Text(
                        "Starte den lokalen Server, um die eingebettete Browser-Ansicht zu laden.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = onStartServer,
                        modifier = Modifier.testTag("embedded_start_server_button")
                    ) {
                        Icon(Icons.Rounded.PowerSettingsNew, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Server starten")
                    }
                }
            }
        }
        return
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Compact Host toolbar when not in immersive fullscreen
            if (!isFullscreen) {
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.Rounded.ScreenRotation,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Eingebettet · Querformat-Ansicht",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { webViewRef?.reload() },
                                modifier = Modifier.testTag("embedded_reload_button")
                            ) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Ansicht neu laden")
                            }
                            IconButton(
                                onClick = latestOnToggleFullscreen,
                                modifier = Modifier.testTag("embedded_fullscreen_button")
                            ) {
                                Icon(Icons.Rounded.Fullscreen, contentDescription = "Vollbild im Querformat")
                            }
                        }
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                key(webViewInstanceKey) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.cacheMode = WebSettings.LOAD_NO_CACHE
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = false
                                settings.mediaPlaybackRequiresUserGesture = false
                                addJavascriptInterface(
                                    HostWebBridge {
                                        post { latestOnToggleFullscreen() }
                                    },
                                    "TuneLineHost"
                                )
                                webViewClient = object : WebViewClient() {
                                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                                        super.onPageFinished(view, loadedUrl)
                                        view?.evaluateJavascript(
                                            "window.onHostFullscreenChanged && window.onHostFullscreenChanged(${latestIsFullscreen});",
                                            null
                                        )
                                    }

                                    override fun onRenderProcessGone(
                                        view: WebView?,
                                        detail: RenderProcessGoneDetail?
                                    ): Boolean {
                                        Log.w(TAG_WEB_PLAYER, "WebView renderer gone — recreating cleanly")
                                        if (view != null) {
                                            if (webViewRef === view) {
                                                webViewRef = null
                                            }
                                            (view.parent as? ViewGroup)?.removeView(view)
                                            view.destroy()
                                        }
                                        webViewInstanceKey += 1
                                        return true
                                    }
                                }
                                webChromeClient = WebChromeClient()
                                tag = url
                                loadUrl(url)
                                webViewRef = this
                            }
                        },
                        update = { view ->
                            val lastRequestedUrl = view.tag as? String
                            if (lastRequestedUrl != url) {
                                view.tag = url
                                view.loadUrl(url)
                            }
                        },
                        onRelease = { view ->
                            if (webViewRef === view) {
                                webViewRef = null
                            }
                            view.stopLoading()
                            view.webChromeClient = null
                            view.webViewClient = WebViewClient()
                            view.removeJavascriptInterface("TuneLineHost")
                            (view.parent as? ViewGroup)?.removeView(view)
                            view.destroy()
                        }
                    )
                }

                // Discreet floating exit-fullscreen button in bottom-start corner when immersive
                if (isFullscreen) {
                    FilledTonalIconButton(
                        onClick = latestOnToggleFullscreen,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(12.dp)
                            .testTag("embedded_exit_fullscreen_fab")
                    ) {
                        Icon(
                            Icons.Rounded.FullscreenExit,
                            contentDescription = "Vollbild verlassen"
                        )
                    }
                }
            }
        }
    }
}

/**
 * Hidden 1x1 spoiler-free YouTube embed fallback player used ONLY when a custom
 * YouTube Music track has no iTunes/Deezer 30-second audio preview.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HiddenYouTubeFallbackPlayer(
    videoId: String?,
    isPlaying: Boolean
) {
    if (videoId.isNullOrBlank()) return
    var fallbackKey by remember { mutableIntStateOf(0) }
    val embedUrl = remember(videoId, isPlaying) {
        if (isPlaying) {
            "https://www.youtube-nocookie.com/embed/$videoId?autoplay=1&start=40&controls=0&playsinline=1"
        } else {
            "about:blank"
        }
    }
    key(fallbackKey) {
        AndroidView(
            modifier = Modifier.size(1.dp),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.mediaPlaybackRequiresUserGesture = false
                    settings.domStorageEnabled = true
                    webViewClient = object : WebViewClient() {
                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?
                        ): Boolean {
                            Log.w(TAG_WEB_PLAYER, "Fallback WebView renderer gone — recreating cleanly")
                            if (view != null) {
                                (view.parent as? ViewGroup)?.removeView(view)
                                view.destroy()
                            }
                            fallbackKey += 1
                            return true
                        }
                    }
                    tag = embedUrl
                    loadUrl(embedUrl)
                }
            },
            update = { view ->
                val lastRequestedUrl = view.tag as? String
                if (lastRequestedUrl != embedUrl) {
                    view.tag = embedUrl
                    view.loadUrl(embedUrl)
                }
            },
            onRelease = { view ->
                view.stopLoading()
                view.webViewClient = WebViewClient()
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
            }
        )
    }
}
