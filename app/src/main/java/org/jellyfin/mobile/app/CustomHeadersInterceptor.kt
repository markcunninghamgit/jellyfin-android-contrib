package org.jellyfin.mobile.app

import okhttp3.Interceptor
import okhttp3.Response
import timber.log.Timber

/**
 * OkHttp interceptor that attaches the per-server custom headers resolved by
 * [ServerHeadersManager] to every outgoing request. Installed on the shared OkHttp client
 * so it applies to SDK API calls, websockets, image loading and downloads alike.
 */
class CustomHeadersInterceptor(
    private val serverHeadersManager: ServerHeadersManager,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val headers = serverHeadersManager.headersFor(request.url)
        if (headers.isEmpty()) return chain.proceed(request)

        val builder = request.newBuilder()
        for ((name, value) in headers) {
            // A malformed header entry (e.g. a name with a stray space typed
            // in the editor, or a corrupted DB row) must never crash the app:
            // okhttp validates names/values and THROWS, and this runs on the
            // OkHttp dispatcher thread - an uncaught IllegalArgumentException
            // here kills the whole process at connect time. Skip invalid
            // entries instead; the request then fails the boundary check and
            // surfaces as a normal connection error.
            try {
                builder.header(name, value)
            } catch (e: IllegalArgumentException) {
                Timber.w(e, "Skipping invalid custom header (name=%s)", name)
            }
        }
        return chain.proceed(builder.build())
    }
}
