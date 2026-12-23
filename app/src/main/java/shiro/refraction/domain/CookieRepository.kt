package shiro.refraction.domain

import android.content.Context
import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import shiro.refraction.data.local.CookieStorage
import shiro.refraction.util.Constants
import java.net.URI
import kotlin.coroutines.resume

class CookieRepository(context: Context) {

    private val cookieStorage = CookieStorage(context)

    /**
     * Snapshots the WebView cookie jar into the profile.
     *
     * Cookies are read from every Facebook/Messenger host and merged into one bundle per
     * registered domain (".facebook.com", ".messenger.com"). The write is skipped when the
     * current jar has no session cookies but the stored profile still does, so a login,
     * logout or checkpoint page can never wipe a working session.
     */
    suspend fun captureAndSave(profileId: String) {
        val bundle = withContext(Dispatchers.Main) { captureBundle() }
        if (bundle.isEmpty()) return
        val hasSession = bundleHasSession(bundle)
        withContext(Dispatchers.IO) {
            val existing = cookieStorage.loadCookies(profileId)
            if (!hasSession && bundleHasSession(existing)) return@withContext
            cookieStorage.saveCookies(profileId, bundle)
        }
    }

    /**
     * Injects the stored cookies into the WebView cookie jar.
     *
     * Every cookie is restored with its registered domain ("Domain=.facebook.com") so it is
     * sent to www, m, web and mbasic, matching what Meta itself set during login.
     */
    suspend fun restore(profileId: String) {
        val cookies = withContext(Dispatchers.IO) {
            cookieStorage.loadCookies(profileId)
        }
        if (cookies.isEmpty()) return
        withContext(Dispatchers.Main) {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookies.forEach { (key, cookieString) ->
                val domain = cookieDomainFor(key)
                val baseUrl = "https://${domain.removePrefix(".")}"
                parseCookiePairs(cookieString).forEach { (name, value) ->
                    cookieManager.setCookie(baseUrl, buildCookieString(name, value, domain))
                }
            }
            cookieManager.flush()
        }
    }

    suspend fun delete(profileId: String) {
        cookieStorage.deleteCookies(profileId)
    }

    suspend fun clearAllCookies() = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            CookieManager.getInstance().removeAllCookies {
                continuation.resume(Unit)
            }
        }
    }

    /** Returns the current Facebook cookie header, merged across all facebook.com hosts. */
    suspend fun getCurrentCookies(): String = withContext(Dispatchers.Main) {
        mergeCookies(Constants.FACEBOOK_COOKIE_URLS.mapNotNull { CookieManager.getInstance().getCookie(it) })
    }

    private fun captureBundle(): Map<String, String> {
        val manager = CookieManager.getInstance()
        val bundle = linkedMapOf<String, String>()
        val facebook = mergeCookies(Constants.FACEBOOK_COOKIE_URLS.mapNotNull { manager.getCookie(it) })
        if (facebook.isNotEmpty()) {
            bundle[Constants.FACEBOOK_COOKIE_DOMAIN] = facebook
        }
        val messenger = mergeCookies(Constants.MESSENGER_COOKIE_URLS.mapNotNull { manager.getCookie(it) })
        if (messenger.isNotEmpty()) {
            bundle[Constants.MESSENGER_COOKIE_DOMAIN] = messenger
        }
        return bundle
    }

    private fun mergeCookies(rawCookies: List<String>): String {
        val merged = linkedMapOf<String, String>()
        rawCookies.forEach { raw ->
            parseCookiePairs(raw).forEach { (name, value) ->
                val existing = merged[name]
                if (existing == null || (existing.isEmpty() && value.isNotEmpty())) {
                    merged[name] = value
                }
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun parseCookiePairs(cookieString: String): List<Pair<String, String>> {
        val pairs = mutableListOf<Pair<String, String>>()
        cookieString.split(";").forEach { part ->
            val trimmed = part.trim()
            if (trimmed.isEmpty()) return@forEach
            val eqIndex = trimmed.indexOf('=')
            if (eqIndex > 0) {
                val name = trimmed.substring(0, eqIndex).trim()
                val value = trimmed.substring(eqIndex + 1).trim()
                pairs.add(name to value)
            }
        }
        return pairs
    }

    /**
     * Legacy bundles were keyed by URL ("https://www.facebook.com"), newer ones by domain
     * (".facebook.com"). Normalize both to a registered cookie domain.
     */
    private fun cookieDomainFor(key: String): String {
        val host = if (key.contains("://")) {
            runCatching { URI(key).host }.getOrNull() ?: key
        } else {
            key
        }
        val cleanHost = host.removePrefix(".").lowercase()
        return when {
            cleanHost.endsWith("messenger.com") -> Constants.MESSENGER_COOKIE_DOMAIN
            cleanHost.endsWith("facebook.com") -> Constants.FACEBOOK_COOKIE_DOMAIN
            else -> ".$cleanHost"
        }
    }

    private fun buildCookieString(name: String, value: String, domain: String): String = buildString {
        append(name).append('=').append(value)
        append("; Domain=").append(domain)
        append("; Path=/")
        append("; Secure")
        // SameSite=None keeps cookies usable from cross-site frames (checkpoint/login
        // iframes and the Messenger web app).
        append("; SameSite=None")
        if (name in Constants.HTTP_ONLY_COOKIES) {
            append("; HttpOnly")
        }
    }

    private fun bundleHasSession(bundle: Map<String, String>): Boolean {
        if (bundle.isEmpty()) return false
        val facebook = bundle[Constants.FACEBOOK_COOKIE_DOMAIN]
            ?: bundle.entries.firstOrNull { it.key.contains("facebook.com", ignoreCase = true) }?.value
            ?: return false
        val names = parseCookiePairs(facebook).map { it.first }.toSet()
        return Constants.SESSION_COOKIE_NAMES.all { names.contains(it) }
    }
}
