package org.jellyfin.mobile.webapp

import android.util.Base64
import android.webkit.CookieManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.jellyfin.mobile.app.AppPreferences
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Manages the Cloudflare Access (Zero Trust) session cookie for the WebView.
 *
 * Cloudflare Access is cookie-first for browser-like clients: the WebView authenticates via the
 * `CF_Authorization` cookie, while the `CF-Access-Client-Id` / `CF-Access-Client-Secret` headers
 * are intended for non-browser clients (which is how the app's native OkHttp/Media3 traffic
 * authenticates, via [org.jellyfin.mobile.app.CustomHeadersInterceptor]).
 *
 * This manager bridges the two: when the configured custom headers contain a Cloudflare Access
 * service token, it performs a single request with those headers and captures the
 * `CF_Authorization` cookie Cloudflare sets in the response. The cookie (and its JWT expiry) is
 * persisted and injected into the WebView's [CookieManager], so the jellyfin-web session behaves
 * exactly like an authenticated browser session. Refresh happens automatically when the JWT is
 * about to expire.
 *
 * The exchange result is reported explicitly via [CloudflareAccessOutcome] so the caller can
 * surface a targeted error (e.g. a Bypass policy never issuing a cookie) instead of failing
 * into the generic connection timeout.
 */
class CloudflareAccessManager(
    private val okHttpClient: OkHttpClient,
    private val appPreferences: AppPreferences,
) {
    /**
     * Ensure a valid CF_Authorization cookie for [serverUrl] exists and is injected into the
     * WebView cookie store. Never throws; failures are returned as outcomes to be surfaced.
     */
    suspend fun ensureAccessCookie(serverUrl: String, customHeaders: Map<String, String>): CloudflareAccessOutcome {
        val clientId = customHeaders[CLIENT_ID_HEADER]
        val clientSecret = customHeaders[CLIENT_SECRET_HEADER]
        if (clientId == null || clientSecret == null) return CloudflareAccessOutcome.NotConfigured

        val host = serverUrl.toHttpUrl().host
        if (hasValidStoredCookie(host)) return CloudflareAccessOutcome.Success

        return withContext(Dispatchers.IO) {
            exchangeServiceTokenForCookie(serverUrl, host, clientId, clientSecret)
        }
    }

    /**
     * Drop the persisted CF_Authorization cookie so the next [ensureAccessCookie] performs a
     * fresh exchange. Used before retrying after the Access policy rejected the session.
     */
    fun invalidateStoredCookie() {
        appPreferences.cfAccessCookie = null
        appPreferences.cfAccessCookieHost = null
        appPreferences.cfAccessCookieExpiry = 0
    }

    private fun hasValidStoredCookie(host: String): Boolean {
        val cookie = appPreferences.cfAccessCookie
        val storedHost = appPreferences.cfAccessCookieHost
        val expiry = appPreferences.cfAccessCookieExpiry

        val valid = cookie != null &&
            storedHost == host &&
            expiry > System.currentTimeMillis() + EXPIRY_MARGIN_MS

        if (valid) setWebViewCookie(serverUrl = "https://$host", cookie = cookie!!)
        return valid
    }

    private fun exchangeServiceTokenForCookie(
        serverUrl: String,
        host: String,
        clientId: String,
        clientSecret: String,
    ): CloudflareAccessOutcome {
        Timber.i("Exchanging Cloudflare Access service token for a session cookie")

        val request = Request.Builder()
            .url(serverUrl)
            .header(CLIENT_ID_HEADER, clientId)
            .header(CLIENT_SECRET_HEADER, clientSecret)
            .build()

        // Cloudflare Access answers a valid service token with a redirect carrying the
        // CF_Authorization cookie, so redirects must not be followed for the exchange.
        val exchangeClient = okHttpClient.newBuilder().followRedirects(false).build()

        val response = try {
            exchangeClient.newCall(request).execute()
        } catch (e: IOException) {
            Timber.e(e, "Cloudflare Access token exchange request failed")
            return CloudflareAccessOutcome.NetworkError
        }

        response.use {
            if (it.code == HTTP_UNAUTHORIZED || it.code == HTTP_FORBIDDEN) {
                // Token invalid, expired, disabled, or not authorized for this application.
                Timber.e(
                    "Cloudflare Access rejected the service token with HTTP %d; " +
                        "check the service token values and the Access policy",
                    it.code,
                )
                return CloudflareAccessOutcome.InvalidCredentials(it.code)
            }

            if (it.code !in HTTP_SUCCESS_MIN..HTTP_REDIRECT_MAX) {
                // Unexpected server-side failure (e.g. 502/503 from the edge or origin): report
                // it as such instead of misclassifying it as an Access configuration problem.
                Timber.e("Cloudflare Access token exchange failed with unexpected HTTP %d", it.code)
                return CloudflareAccessOutcome.ServerError(it.code)
            }

            val cookie = it.headers.values("Set-Cookie")
                .firstNotNullOfOrNull { header -> COOKIE_NAME_PREFIX_REGEX.find(header)?.value }

            if (cookie == null) {
                // A successful (or login-redirect) response without a session cookie. Strict
                // service token authentication never issues one (the WebView then cannot
                // authenticate, while native traffic still works with the headers); a Bypass
                // policy also never issues one, but does not enforce authentication either,
                // so the WebView should load normally in that case.
                Timber.e(
                    "Cloudflare Access responded with HTTP %d but did not issue a %s cookie; " +
                        "strict service token authentication may be enabled (no browser " +
                        "session cookie is ever issued), or the policy action may be Bypass " +
                        "(authentication not enforced)",
                    it.code,
                    COOKIE_NAME,
                )
                return CloudflareAccessOutcome.CookieNotIssued
            }

            val jwt = cookie.removePrefix("$COOKIE_NAME=")
            val expiry = parseJwtExpiry(jwt)

            appPreferences.cfAccessCookie = jwt
            appPreferences.cfAccessCookieHost = host
            appPreferences.cfAccessCookieExpiry = expiry
            setWebViewCookie(serverUrl = serverUrl, cookie = cookie)
            Timber.i("Obtained Cloudflare Access session cookie, valid until %d", expiry)
        }
        return CloudflareAccessOutcome.Success
    }

    private fun setWebViewCookie(serverUrl: String, cookie: String) {
        val cookieManager = CookieManager.getInstance()
        cookieManager.setCookie(serverUrl, "$cookie; Path=/; Secure; SameSite=None")
        cookieManager.flush()
    }

    private fun parseJwtExpiry(jwt: String): Long {
        val segments = jwt.split(".")
        if (segments.size != JWT_SEGMENTS) return 0

        return try {
            val decodedPayload = Base64.decode(
                segments[1],
                Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP,
            )
            val payload = String(decodedPayload, Charsets.UTF_8)
            val expSeconds = Json.parseToJsonElement(payload).jsonObject["exp"]?.jsonPrimitive?.content?.toLongOrNull()
            TimeUnit.SECONDS.toMillis(expSeconds ?: 0)
        } catch (e: Exception) {
            Timber.e(e, "Failed to parse Cloudflare Access JWT expiry")
            0
        }
    }

    private companion object {
        const val CLIENT_ID_HEADER = "CF-Access-Client-Id"
        const val CLIENT_SECRET_HEADER = "CF-Access-Client-Secret"
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_SUCCESS_MIN = 200
        const val HTTP_REDIRECT_MAX = 399
        const val COOKIE_NAME = "CF_Authorization"
        const val JWT_SEGMENTS = 3
        // TimeUnit.MINUTES.toMillis is not a compile-time constant; 5 min in ms.
        const val EXPIRY_MARGIN_MS = 5 * 60_000L
        val COOKIE_NAME_PREFIX_REGEX = Regex("$COOKIE_NAME=[^;]+")
    }
}
