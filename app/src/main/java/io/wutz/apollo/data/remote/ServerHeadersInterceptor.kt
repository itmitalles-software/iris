package io.wutz.apollo.data.remote

import io.wutz.apollo.data.config.ScopedServerHeaders
import io.wutz.apollo.data.config.ServerHeaders
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * HTTP uses this as a network interceptor so redirects are checked before every exchange.
 * OkHttp skips network interceptors for WebSockets, which use it as an application interceptor
 * with redirects disabled. Credentials never follow a request outside its original server scope.
 */
class ServerHeadersInterceptor(
    private val resolve: (HttpUrl) -> ScopedServerHeaders? = ServerHeaders::forRequest,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val scope = resolve(chain.call().request().url) ?: return chain.proceed(request)
        val builder = request.newBuilder()
        val withinScope = scope.contains(request.url) && resolve(request.url)?.baseUrl == scope.baseUrl
        scope.headers.entries.forEach { (name, value) ->
            if (withinScope) builder.header(name, value) else builder.removeHeader(name)
        }
        return chain.proceed(builder.build())
    }
}
