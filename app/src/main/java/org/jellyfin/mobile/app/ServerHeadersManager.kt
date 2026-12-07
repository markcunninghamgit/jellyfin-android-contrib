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
    private var currentServerHost: String? = null

    @Volatile
    private var currentServerPort: Int? = null

    @Volatile
    var currentServerHeaders: Map<String, String> = emptyMap()
        private set

    private val pendingHostHeaders = ConcurrentHashMap<String, Map<String, String>>()

    fun setCurrentServer(serverUrl: String?, headers: Map<String, String>) {
        val uri = serverUrl?.let(Uri::parse)
        currentServerHost = uri?.host?.lowercase()
        // Uri.getPort is -1 when the URL omits the port; null then means
        // "match any port on this host", mirroring authority semantics.
        currentServerPort = uri?.port?.takeIf { it > 0 }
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
        val host = currentServerHost
        if (host != null && url.host.lowercase() == host) {
            val port = currentServerPort
            if (port == null || url.port == port) return currentServerHeaders
        }

        return pendingHostHeaders[url.host.lowercase()].orEmpty()
    }
}
