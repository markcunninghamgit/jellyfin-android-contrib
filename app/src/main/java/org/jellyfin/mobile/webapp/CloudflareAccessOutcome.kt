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
     * a CF_Authorization cookie. Causes include a Bypass policy action and strict service token
     * authentication, both of which never issue a browser session cookie; native traffic still
     * authenticates with the headers, but the WebView cannot authenticate in these modes.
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
