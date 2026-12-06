package org.jellyfin.mobile.app

import android.net.Uri
import okhttp3.HttpUrl
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves the custom HTTP headers that should be attached to outgoing requests.
 *
 * Two states are tracked:
 * - The headers of the currently selected server, matched by comparing the request's
 *   authority (host + port) against the server URL's authority.
 * - "Pending" headers registered for the hosts being probed while a new server is being
 *   added. Those are needed because a server is only persisted after it has been
 *   successfully reached, but it cannot be reached without the headers.
 */
class ServerHeadersManager {
    @Volatile
    private var currentServerAuthority: String? = null

    @Volatile
    var currentServerHeaders: Map<String, String> = emptyMap()
        private set

    private val pendingHostHeaders = ConcurrentHashMap<String, Map<String, String>>()

    fun setCurrentServer(serverUrl: String?, headers: Map<String, String>) {
        currentServerAuthority = serverUrl?.let(Uri::parse)?.authority?.lowercase()
        currentServerHeaders = headers
    }

    fun setPendingHeaders(hosts: Set<String>, headers: Map<String, String>) {
        if (headers.isEmpty()) return
        hosts.forEach { host -> pendingHostHeaders[host.lowercase()] = headers }
    }

    fun clearPendingHeaders(hosts: Set<String>) {
        hosts.forEach(pendingHostHeaders::remove)
    }

    /**
     * Return the custom headers to attach to [url], or an empty map when none apply.
     */
    fun headersFor(url: HttpUrl): Map<String, String> {
        val currentAuthority = currentServerAuthority
        if (currentAuthority != null && url.authority() == currentAuthority) return currentServerHeaders

        val requestHost = url.host.lowercase()
        return pendingHostHeaders[requestHost].orEmpty()
    }
}
