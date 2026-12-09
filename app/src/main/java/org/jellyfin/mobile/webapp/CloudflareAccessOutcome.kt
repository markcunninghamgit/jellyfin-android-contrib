package org.jellyfin.mobile.webapp

/**
 * Explicit outcome of a Cloudflare Access session-cookie attempt, so callers can surface a
 * targeted error to the user instead of failing into a generic connection timeout.
 */
sealed class CloudflareAccessOutcome {
    /** No Cloudflare Access service token headers configured; nothing to do. */
    object NotConfigured : CloudflareAccessOutcome()

    /** A valid CF_Authorization cookie is present (cached or freshly exchanged) and injected. */
    object Success : CloudflareAccessOutcome()

    /** Cloudflare rejected the service token (HTTP 401/403): invalid, expired or disabled. */
    data class InvalidCredentials(val httpCode: Int) : CloudflareAccessOutcome()

    /**
     * Cloudflare answered successfully (or with the expected login redirect) but did not issue
     * a CF_Authorization cookie. With strict service token authentication no browser session
     * cookie is ever issued, so native traffic still authenticates with the headers but the
     * WebView cannot. A Bypass policy action also never issues a cookie, but it does not
     * enforce authentication either, so the WebView should load normally in that case.
     */
    object CookieNotIssued : CloudflareAccessOutcome()

    /**
     * The exchange failed with an unexpected server-side HTTP error (e.g. 502/503), which should
     * not be mistaken for an Access configuration problem.
     */
    data class ServerError(val httpCode: Int) : CloudflareAccessOutcome()

    /** The exchange request failed on the network (e.g. unreachable Cloudflare edge). */
    object NetworkError : CloudflareAccessOutcome()
}
