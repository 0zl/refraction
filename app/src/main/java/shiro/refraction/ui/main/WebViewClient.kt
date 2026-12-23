package shiro.refraction.ui.main

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import shiro.refraction.data.model.NetworkRequest
import shiro.refraction.data.model.RequestSource
import shiro.refraction.util.Constants

class RefractionWebChromeClient(
    private val onProgressChanged: (Int) -> Unit,
    private val userAgentProvider: () -> String = { "" },
    private val onPopupUrl: (String) -> Unit = {}
) : WebChromeClient() {

    private var popupWebView: WebView? = null

    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        onProgressChanged(newProgress)
    }

    /**
     * Routes window.open()/target=_blank navigations (OAuth, checkpoint and login
     * popups) into the main WebView. The popup WebView is attached through the
     * WebViewTransport and its first http(s) URL is immediately handed off, because
     * an unattached popup is invisible and would otherwise look like a dead end.
     */
    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
    ): Boolean {
        val hostView = view ?: return false
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false

        val popup = WebView(hostView.context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            val ua = userAgentProvider()
            if (ua.isNotEmpty()) settings.userAgentString = ua
            webViewClient = object : WebViewClient() {
                private var routed = false

                private fun route(target: WebView?, url: String?) {
                    if (routed || url.isNullOrBlank()) return
                    if (!url.startsWith("http://", ignoreCase = true) &&
                        !url.startsWith("https://", ignoreCase = true)
                    ) {
                        return
                    }
                    routed = true
                    popupWebView = null
                    onPopupUrl(url)
                    target?.stopLoading()
                    target?.destroy()
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    route(view, url)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    route(view, request?.url?.toString())
                    return true
                }
            }
        }

        popupWebView = popup
        transport.webView = popup
        resultMsg.sendToTarget()
        return true
    }
}

class RefractionWebViewClient(
    private val onPageFinished: (String) -> Unit,
    private val onPageStarted: (String) -> Unit = {},
    private val isRecording: () -> Boolean = { false },
    private val onRequestIntercepted: ((NetworkRequest) -> Unit)? = null
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val webView = view ?: return false
        val uri = request?.url ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val context = webView.context

        if (scheme == "http" || scheme == "https") {
            // Facebook/Messenger session cookies are Secure, so never stay on cleartext.
            if (scheme == "http" && Constants.isTargetHost(uri.host)) {
                webView.loadUrl(uri.buildUpon().scheme("https").build().toString())
                return true
            }
            return false
        }

        // WebView-internal schemes must be left to the WebView (popups, inline JS/data).
        if (scheme in WEBVIEW_SCHEMES) {
            return false
        }

        if (scheme == "intent") {
            return handleIntentScheme(webView, uri)
        }

        if (scheme in UTILITY_SCHEMES) {
            return try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                true
            } catch (e: Exception) {
                // Swallow the navigation instead of showing an error page.
                true
            }
        }

        // App deep links (fb://, fb-messenger://, instagram://, google://, ...) cannot be
        // opened here. Continue with an http(s) URL embedded in the link so the
        // login/checkpoint flow doesn't dead-end, then drop the deep link.
        val fallback = webFallbackFromUri(uri)
        if (fallback != null) {
            webView.loadUrl(fallback)
        }
        return true
    }

    private fun handleIntentScheme(view: WebView, uri: Uri): Boolean {
        return try {
            val intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME)
            val fallback = intent.getStringExtra("browser_fallback_url")
            if (!fallback.isNullOrBlank() && isHttpUrl(fallback)) {
                view.loadUrl(fallback)
                return true
            }
            val data = intent.dataString
            if (data != null && isHttpUrl(data)) {
                view.loadUrl(data)
                return true
            }
            val queryFallback = webFallbackFromUri(uri)
            if (queryFallback != null) {
                view.loadUrl(queryFallback)
            }
            true
        } catch (e: Exception) {
            true
        }
    }

    internal companion object {
        val WEBVIEW_SCHEMES = setOf("about", "data", "blob", "javascript", "file", "content")
        val UTILITY_SCHEMES = setOf(
            "mailto", "tel", "sms", "smsto", "whatsapp", "tg", "market", "geo"
        )
        private val FALLBACK_PARAMS = listOf("browser_fallback_url", "next", "u", "url", "target_url")

        fun isHttpUrl(url: String): Boolean =
            url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

        /**
         * Extracts an http(s) continuation URL from a deep link, either from a query
         * parameter (fb://... ?next=https%3A%2F%2F...) or an embedded http substring.
         */
        fun webFallbackFromUri(uri: Uri): String? {
            FALLBACK_PARAMS.forEach { param ->
                val value = runCatching { uri.getQueryParameter(param) }.getOrNull()
                if (!value.isNullOrBlank() && isHttpUrl(value)) return value
            }
            val raw = uri.toString()
            val marker = raw.indexOf("http://").takeIf { it >= 0 }
                ?: raw.indexOf("https://").takeIf { it >= 0 }
                ?: return null
            val candidate = raw.substring(marker)
            return candidate.takeIf { isHttpUrl(it) }
        }
    }

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        url?.let { onPageStarted(it) }
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        url?.let { onPageFinished(it) }
    }

    override fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?
    ): WebResourceResponse? {
        if (isRecording() && onRequestIntercepted != null && request != null) {
            onRequestIntercepted(
                NetworkRequest(
                    method = request.method,
                    url = request.url.toString(),
                    headers = request.requestHeaders ?: emptyMap(),
                    source = RequestSource.RESOURCE
                )
            )
        }
        return null
    }
}
