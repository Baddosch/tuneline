package com.example

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Minimal WebView container serving the standalone static TuneLine WebApp (web/) directly.
 */
class MainActivity : ComponentActivity() {

    private companion object {
        const val APP_HOST = "tuneline.app"
        const val APP_ENTRY_URL = "https://$APP_HOST/index.html"
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        setContent {
            var isFullscreen by rememberSaveable { mutableStateOf(false) }

            LaunchedEffect(isFullscreen) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (isFullscreen) {
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
            }

            DisposableEffect(Unit) {
                onDispose {
                    WindowCompat.getInsetsController(window, window.decorView)
                        .show(WindowInsetsCompat.Type.systemBars())
                }
            }

            MaterialTheme {
                Scaffold(
                    contentWindowInsets = if (isFullscreen) WindowInsets(0, 0, 0, 0) else WindowInsets.safeDrawing
                ) { innerPadding ->
                    AndroidView(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .testTag("tuneline_webapp_view"),
                        factory = { context ->
                            WebView(context).apply {
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mediaPlaybackRequiresUserGesture = false
                                settings.allowFileAccess = false
                                webChromeClient = WebChromeClient()
                                addJavascriptInterface(
                                    object {
                                        @JavascriptInterface
                                        fun toggleFullscreen() {
                                            post { isFullscreen = !isFullscreen }
                                        }
                                    },
                                    "TuneLineHost"
                                )
                                webViewClient = object : WebViewClient() {
                                    override fun shouldInterceptRequest(
                                        view: WebView,
                                        request: WebResourceRequest
                                    ): WebResourceResponse? {
                                        val uri = request.url ?: return null
                                        if (!uri.host.equals(APP_HOST, ignoreCase = true)) {
                                            return null
                                        }
                                        val cleanPath = (uri.path ?: "/index.html")
                                            .trimStart('/')
                                            .ifBlank { "index.html" }
                                        return try {
                                            val stream = context.assets.open(cleanPath)
                                            WebResourceResponse(
                                                mimeTypeForPath(cleanPath),
                                                "UTF-8",
                                                stream
                                            )
                                        } catch (_: Exception) {
                                            null
                                        }
                                    }
                                }
                                loadUrl(APP_ENTRY_URL)
                            }
                        },
                        update = { webView ->
                            webView.evaluateJavascript(
                                "window.onTuneLineHostFullscreenChanged && window.onTuneLineHostFullscreenChanged(${if (isFullscreen) "true" else "false"});",
                                null
                            )
                        }
                    )
                }
            }
        }
    }

    private fun mimeTypeForPath(path: String): String = when {
        path.endsWith(".html", ignoreCase = true) -> "text/html"
        path.endsWith(".js", ignoreCase = true) -> "application/javascript"
        path.endsWith(".css", ignoreCase = true) -> "text/css"
        path.endsWith(".json", ignoreCase = true) -> "application/json"
        path.endsWith(".svg", ignoreCase = true) -> "image/svg+xml"
        path.endsWith(".png", ignoreCase = true) -> "image/png"
        else -> "application/octet-stream"
    }
}
