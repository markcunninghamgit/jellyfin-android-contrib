package org.jellyfin.mobile.setup

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jellyfin.mobile.R
import org.jellyfin.mobile.app.ServerHeadersManager
import org.jellyfin.mobile.ui.state.CheckUrlState
import org.jellyfin.sdk.Jellyfin
import org.jellyfin.sdk.discovery.LocalServerDiscovery
import org.jellyfin.sdk.discovery.RecommendedServerInfo
import org.jellyfin.sdk.discovery.RecommendedServerInfoScore
import org.jellyfin.sdk.model.api.ServerDiscoveryInfo
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val HTTP_FORBIDDEN = 403
private const val DIAGNOSTIC_TIMEOUT_SECONDS = 5L
private const val DIAGNOSTIC_DEADLINE_MS = 15_000L

class ConnectionHelper(
    private val context: Context,
    private val jellyfin: Jellyfin,
    private val serverHeadersManager: ServerHeadersManager,
    private val okHttpClient: OkHttpClient,
) {
    @Suppress("LongMethod")
    suspend fun checkServerUrl(enteredUrl: String, customHeaders: Map<String, String> = emptyMap()): CheckUrlState {
        Timber.i("checkServerUrlAndConnection $enteredUrl")

        val candidates = withContext(Dispatchers.IO) {
            jellyfin.discovery.getAddressCandidates(enteredUrl)
        }
        Timber.i("Address candidates are $candidates")

        // Make the custom headers available to the entered URL and all candidate hosts during
        // probing, before the server is persisted. Cleared again once the check finishes.
        val candidateHosts = buildSet {
            enteredUrl.toHttpUrlOrNull()?.host?.let(::add)
            candidates.forEach { candidate -> candidate.toHttpUrlOrNull()?.host?.let(::add) }
        }
        serverHeadersManager.setPendingHeaders(candidateHosts, customHeaders)

        try {
            val state = probeServerUrl(candidates)
            // When no server was reachable at all, check whether the candidates were rejected
            // by Cloudflare Access specifically, so the user gets a targeted error instead of
            // the generic network message. The pending headers are still registered at this
            // point, so the probe request carries the user's service token headers.
            if (state is CheckUrlState.Error && isCloudflareAccessRejection(candidates)) {
                return CheckUrlState.Error(context.getString(R.string.connection_error_cloudflare_access))
            }
            return state
        } finally {
            serverHeadersManager.clearPendingHeaders(candidateHosts)
        }
    }

    /**
     * Check whether any [candidates] was rejected by Cloudflare Access: either a redirect to
     * the Access login page, or a 403 carrying a `www-authenticate: Cloudflare-Access` header.
     *
     * This diagnostic pass runs after discovery has already failed, so it must never hold the
     * connect screen hostage: candidates are probed in parallel with short per-request
     * timeouts under an overall deadline, regardless of Cloudflare configuration.
     */
    private suspend fun isCloudflareAccessRejection(candidates: Collection<String>): Boolean {
        if (candidates.isEmpty()) return false
        return withTimeoutOrNull(DIAGNOSTIC_DEADLINE_MS) {
            coroutineScope {
                candidates.map { candidate ->
                    async(Dispatchers.IO) { isCloudflareAccessRejection(candidate) }
                }.awaitAll().any { rejected -> rejected }
            }
        } ?: false
    }

    private fun isCloudflareAccessRejection(url: String): Boolean {
        val httpUrl = url.toHttpUrlOrNull() ?: return false
        return try {
            // Do not follow redirects: the Access login redirect itself is the signal.
            // Short timeouts: an unreachable candidate must not delay the connect screen.
            val request = Request.Builder().url(httpUrl).build()
            val client = okHttpClient.newBuilder()
                .followRedirects(false)
                .connectTimeout(DIAGNOSTIC_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(DIAGNOSTIC_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code == HTTP_FORBIDDEN &&
                    response.header("www-authenticate")?.contains("cloudflare-access", ignoreCase = true) == true
                ) {
                    return true
                }
                val location = response.header("location").orEmpty()
                location.toHttpUrlOrNull()?.let { redirectUrl ->
                    redirectUrl.host.endsWith(".cloudflareaccess.com") ||
                        redirectUrl.encodedPath.startsWith("/cdn-cgi/access/login")
                } ?: location.startsWith("/cdn-cgi/access/login")
            }
        } catch (e: IOException) {
            Timber.e(e, "Cloudflare Access rejection check failed for %s", httpUrl.host)
            false
        }
    }

    @Suppress("LongMethod")
    private suspend fun probeServerUrl(candidates: Collection<String>): CheckUrlState {

        // Find servers and classify them into groups.
        // BAD servers are collected in case we need an error message,
        // GOOD are kept if there's no GREAT one.
        val badServers = mutableListOf<RecommendedServerInfo>()
        val goodServers = mutableListOf<RecommendedServerInfo>()
        val greatServer = withContext(Dispatchers.IO) {
            jellyfin.discovery.getRecommendedServers(candidates)
        }.firstOrNull { recommendedServer ->
            when (recommendedServer.score) {
                RecommendedServerInfoScore.GREAT -> true
                RecommendedServerInfoScore.GOOD -> {
                    goodServers += recommendedServer
                    false
                }
                RecommendedServerInfoScore.OK,
                RecommendedServerInfoScore.BAD,
                -> {
                    badServers += recommendedServer
                    false
                }
            }
        }

        val server = greatServer ?: goodServers.firstOrNull()
        if (server != null) {
            val systemInfo = requireNotNull(server.systemInfo)
            val serverVersion = systemInfo.getOrNull()?.version
            Timber.i("Found valid server at ${server.address} with rating ${server.score} and version $serverVersion")
            return CheckUrlState.Success(server.address)
        }

        // No valid server found, log and show error message
        val loggedServers = badServers.joinToString { "${it.address}/${it.systemInfo}" }
        Timber.i("No valid servers found, invalid candidates were: $loggedServers")

        val error = when {
            badServers.isNotEmpty() -> {
                val count = badServers.size
                val (unreachableServers, incompatibleServers) = badServers.partition { result -> result.systemInfo.getOrNull() == null }

                StringBuilder().apply {
                    append(context.resources.getQuantityString(R.plurals.connection_error_prefix, count, count))
                    if (unreachableServers.isNotEmpty()) {
                        append("\n\n")
                        append(context.getString(R.string.connection_error_unable_to_reach_sever))
                        append(":\n")
                        append(
                            unreachableServers.joinToString(separator = "\n") { result ->
                                "\u00b7 ${result.address}"
                            },
                        )
                    }
                    if (incompatibleServers.isNotEmpty()) {
                        append("\n\n")
                        append(context.getString(R.string.connection_error_unsupported_version_or_product))
                        append(":\n")
                        append(
                            incompatibleServers.joinToString(separator = "\n") { result ->
                                "\u00b7 ${result.address}"
                            },
                        )
                    }
                }.toString()
            }
            else -> null
        }

        return CheckUrlState.Error(error)
    }

    fun discoverServersAsFlow(): Flow<ServerDiscoveryInfo> =
        jellyfin.discovery
            .discoverLocalServers(maxServers = LocalServerDiscovery.DISCOVERY_MAX_SERVERS)
            .flowOn(Dispatchers.IO)
}
