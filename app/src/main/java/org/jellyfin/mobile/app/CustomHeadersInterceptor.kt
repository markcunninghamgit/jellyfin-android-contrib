package org.jellyfin.mobile.app

import okhttp3.Interceptor
import okhttp3.Response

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
        for ((name, value) in headers) builder.header(name, value)
        return chain.proceed(builder.build())
    }
}
