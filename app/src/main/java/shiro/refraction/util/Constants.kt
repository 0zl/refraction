package shiro.refraction.util

import android.content.Context
import android.webkit.WebSettings
import java.net.URI

object Constants {
    const val TARGET_DOMAIN = "https://www.facebook.com"
    const val TARGET_URL = "https://www.facebook.com/"

    /**
     * Cookies are stored per registered domain, not per URL. A Facebook session cookie
     * is valid for every facebook.com subdomain (www, m, web, mbasic), and restoring it
     * as a host-only www.facebook.com cookie is what used to bounce mobile sessions
     * back to the login screen.
     */
    const val FACEBOOK_COOKIE_DOMAIN = ".facebook.com"
    const val MESSENGER_COOKIE_DOMAIN = ".messenger.com"

    /** URLs whose CookieManager jars are merged when capturing a session. */
    val FACEBOOK_COOKIE_URLS = listOf(
        "https://www.facebook.com",
        "https://m.facebook.com",
        "https://web.facebook.com",
        "https://mbasic.facebook.com"
    )

    val MESSENGER_COOKIE_URLS = listOf(
        "https://www.messenger.com"
    )

    /** Hosts that belong to the Facebook/Messenger web session. */
    private val TARGET_HOSTS = setOf(
        "facebook.com",
        "www.facebook.com",
        "m.facebook.com",
        "web.facebook.com",
        "mbasic.facebook.com",
        "free.facebook.com",
        "messenger.com",
        "www.messenger.com"
    )

    /** Cookie names that together mean a profile is actually logged in. */
    val SESSION_COOKIE_NAMES = listOf("c_user", "xs")

    /** Cookies Meta marks HttpOnly; restored with the same flag. */
    val HTTP_ONLY_COOKIES = setOf("xs", "datr", "fr", "sb", "presence")

    fun isTargetHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = host.lowercase().trimEnd('.')
        return normalized in TARGET_HOSTS || normalized.endsWith(".facebook.com") ||
            normalized.endsWith(".messenger.com")
    }

    fun isTargetUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = runCatching { URI(url).host }.getOrNull() ?: return false
        return isTargetHost(host)
    }

    val MATERIAL_COLORS = listOf(
        "#2196F3",
        "#F44336",
        "#4CAF50",
        "#9C27B0",
        "#FF9800",
        "#009688",
        "#E91E63",
        "#3F51B5",
        "#00BCD4",
        "#FFC107",
        "#CDDC39",
        "#FF5722"
    )
}

object UserAgent {
    private const val FALLBACK_CHROME_VERSION = "126.0.6478.71"

    private const val FALLBACK_MOBILE =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$FALLBACK_CHROME_VERSION Mobile Safari/537.36"

    private val WV_TOKEN = Regex("; wv\\b")
    private val VERSION_TOKEN = Regex("Version/[0-9.]+ ")
    private val CHROME_VERSION = Regex("Chrome/([0-9.]+)")

    /**
     * WebView's own UA without the "; wv" and "Version/4.0" markers that make sites
     * like Google and Facebook treat the browser as an embedded WebView. Keeping the
     * real Chrome version makes the UA agree with the Sec-CH-UA client hints the
     * engine still sends, unlike a hardcoded UA with an outdated Chrome version.
     */
    fun mobile(context: Context): String {
        val default = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
        val cleaned = default
            .replace(WV_TOKEN, "")
            .replace(VERSION_TOKEN, "")
            .trim()
        return cleaned.ifEmpty { FALLBACK_MOBILE }
    }

    fun desktop(context: Context): String {
        val chromeVersion = CHROME_VERSION.find(mobile(context))?.groupValues?.getOrNull(1)
            ?: FALLBACK_CHROME_VERSION
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/$chromeVersion Safari/537.36"
    }

    fun forDesktop(context: Context, desktop: Boolean): String =
        if (desktop) desktop(context) else mobile(context)
}
