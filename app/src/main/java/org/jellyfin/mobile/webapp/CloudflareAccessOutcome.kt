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
     * Cloudflare answered without issuing a CF_Authorization cookie. This happens when the
     * Access policy action is Bypass, which never issues a session cookie; the WebView cannot
     * authenticate in that configuration.
     */
    object CookieNotIssued : CloudflareAccessOutcome()

    /** The exchange request failed on the network (e.g. unreachable Cloudflare edge). */
    object NetworkError : CloudflareAccessOutcome()
}
