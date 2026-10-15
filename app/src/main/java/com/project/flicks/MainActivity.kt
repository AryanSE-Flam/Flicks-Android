package com.project.flicks

import android.annotation.SuppressLint
import android.os.Bundle
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.project.flicks.ui.theme.FlicksTheme

private const val TAG = "FlicksWebView"

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            FlicksTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    FlicksWebView(
                        url = "https://flicks.flamapp.live/vuvvqo",
                        // Makes the player's own feature detection pick its already-preloaded
                        // WebGL bundle instead of WebGPU. Kept as a toggle in case the web
                        // team's WebGPU path stops needing it later.
                        forceWebGlFallback = true,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    )
                }
            }
        }
    }
}

@Composable
fun Greeting(name: String, modifier: Modifier = Modifier) {
    Text(
        text = "Hello $name!",
        modifier = modifier
    )
}

/**
 * Script injected before any page script runs (document-start), so it can't race the
 * player's own feature detection. Works around two real bugs found in this WebView build:
 * the player's own responsive-sizing CSS collapses <vertex-player> to 0x0, and nothing
 * inside its Shadow DOM ever reaches the composited screen.
 */
private fun buildDocumentStartScript(forceWebGlFallback: Boolean): String {
    val fallback = if (forceWebGlFallback) {
        """
        try {
            Object.defineProperty(navigator, 'gpu', { get: function () { return undefined; }, configurable: true });
            console.log('[FlicksDiag] navigator.gpu stripped to force WebGL fallback');
        } catch (e) {
            console.log('[FlicksDiag] failed to strip navigator.gpu: ' + e);
        }
        """.trimIndent()
    } else {
        ""
    }
    return """
        (function() {
            $fallback

            // The page's own CSS (`html.ar vertex-player{ width:min(100vw,calc(100dvh*var(--ar)))!important }`)
            // fails to resolve in this WebView (computes to 0x0) even though window.innerWidth/innerHeight
            // are correct, collapsing the whole shadow-DOM player to zero size. Recompute the same
            // aspect-ratio-constrained box in JS and force it on with an inline !important, which
            // outranks the stylesheet's !important in the cascade regardless of why it fails.
            function applySizeFix() {
                var vp = document.querySelector('vertex-player');
                if (!vp) return;
                var root = vp.shadowRoot;
                var container = root && root.getElementById && root.getElementById('vp-container');
                var ar = 0;
                var arAttr = container && container.style && container.style.aspectRatio;
                var m = arAttr && /([\d.]+)\s*\/\s*([\d.]+)/.exec(arAttr);
                if (m && +m[1] > 0 && +m[2] > 0) {
                    ar = +m[1] / +m[2];
                } else {
                    var c = root && root.querySelector('canvas');
                    if (c && c.width > 0 && c.height > 0) ar = c.width / c.height;
                }
                if (!ar) return;
                var vw = window.innerWidth, vh = window.innerHeight;
                var w = Math.min(vw, vh * ar);
                var h = w / ar;
                if (w <= 0 || h <= 0) return;
                vp.style.setProperty('width', w + 'px', 'important');
                vp.style.setProperty('height', h + 'px', 'important');
                vp.style.setProperty('max-width', 'none', 'important');
                vp.style.setProperty('max-height', 'none', 'important');
                // The player ends up vertically offset by roughly half its own height
                // (rect.y around -h/2) regardless of the body's flex centering -- some
                // internal positioning logic of the player computed against the page's
                // originally-broken (0x0) layout. Force it centered in the viewport
                // directly rather than relying on that logic to self-correct.
                vp.style.setProperty('position', 'fixed', 'important');
                vp.style.setProperty('top', '50%', 'important');
                vp.style.setProperty('left', '50%', 'important');
                vp.style.setProperty('transform', 'translate(-50%, -50%)', 'important');
                vp.style.setProperty('margin', '0', 'important');
            }
            // Confirmed via a plain light-DOM marker div: light-DOM content composites to
            // the screen fine on this WebView build, but ANYTHING inside <vertex-player>'s
            // Shadow DOM never reaches the screen (true even for a freshly-created, vanilla
            // 2D canvas placed there) -- a Shadow-DOM-specific compositing bug. Workaround:
            // mirror the real rendered frames onto a 2D canvas placed in the LIGHT DOM
            // (document.body), tracking the host element's screen position every frame.
            var mirrorStarted = false;
            function startMirrorIfNeeded() {
                if (mirrorStarted) return;
                var vp = document.querySelector('vertex-player');
                var root = vp && vp.shadowRoot;
                var src = root && root.querySelector('canvas');
                if (!src || !src.width || !src.height) return;
                var overlay = document.createElement('canvas');
                overlay.setAttribute('data-flicks-mirror', '1');
                overlay.style.position = 'fixed';
                overlay.style.pointerEvents = 'none';
                overlay.style.zIndex = '2147483647';
                overlay.width = src.width;
                overlay.height = src.height;
                document.body.appendChild(overlay);
                var octx = overlay.getContext('2d', { willReadFrequently: true });
                mirrorStarted = true;
                console.log('[Flicks] mirror canvas attached, src=' + src.width + 'x' + src.height);
                function tick() {
                    try {
                        var vr = vp.getBoundingClientRect();
                        overlay.style.left = vr.left + 'px';
                        overlay.style.top = vr.top + 'px';
                        overlay.style.width = vr.width + 'px';
                        overlay.style.height = vr.height + 'px';
                        if (overlay.width !== src.width) overlay.width = src.width;
                        if (overlay.height !== src.height) overlay.height = src.height;
                        octx.drawImage(src, 0, 0);
                    } catch (e) {
                        console.log('[Flicks] mirror draw failed: ' + e);
                    }
                    requestAnimationFrame(tick);
                }
                requestAnimationFrame(tick);
            }
            // The player's layout and canvas appear asynchronously after this script runs,
            // so keep nudging both fixes until they take hold.
            window.addEventListener('resize', applySizeFix);
            window.addEventListener('orientationchange', applySizeFix);
            var ticks = 0;
            var timer = setInterval(function () {
                applySizeFix();
                startMirrorIfNeeded();
                if (++ticks >= 20) clearInterval(timer);
            }, 750);
        })();
    """.trimIndent()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun FlicksWebView(
    url: String,
    forceWebGlFallback: Boolean = false,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        AndroidView(
            factory = { context ->
                WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)

                WebView(context).apply {
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        databaseEnabled = true
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        mediaPlaybackRequiresUserGesture = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        // Surface the app identity to the web team without masquerading
                        // as a different browser (a full UA swap can break other
                        // server-side logic on the player).
                        userAgentString = "$userAgentString FlicksApp/1.0"
                    }

                    if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                        WebViewCompat.addDocumentStartJavaScript(
                            this,
                            buildDocumentStartScript(forceWebGlFallback),
                            setOf("https://flicks.flamapp.live")
                        )
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                            Log.d(TAG, "${message.messageLevel()} ${message.message()} " +
                                "(${message.sourceId()}:${message.lineNumber()})")
                            return true
                        }

                        override fun onPermissionRequest(request: PermissionRequest) {
                            // Grant only protected-media (EME/DRM) by default; deny camera/mic
                            // unless the player explicitly needs them.
                            val resources = request.resources.filter {
                                it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
                            }
                            if (resources.isNotEmpty()) {
                                request.grant(resources.toTypedArray())
                            } else {
                                request.deny()
                            }
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError
                        ) {
                            super.onReceivedError(view, request, error)
                            if (request.isForMainFrame) {
                                Log.e(TAG, "Main frame load error: ${error.description} for ${request.url}")
                            }
                        }
                    }

                    loadUrl(url)
                }
            },
            update = { webView ->
                if (webView.url != url) {
                    webView.loadUrl(url)
                }
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}


@Preview(showBackground = true)
@Composable
fun GreetingPreview() {
    FlicksTheme {
        Greeting("Android")
    }
}
