package org.kundakarlab.nimsfastsummarymobile.data.rest

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Enforces HTTPS + trusted NIMS hosts (`nimsts.edu.in`, `www.nimsts.edu.in`) across every hop,
 * forwards optional session cookies only to trusted NIMS hosts, and prevents cookie leakage
 * on any off-host redirect.
 */
class NimsHttpSessionInterceptor(
    private val cookieProvider: (String) -> String? = { null },
    private val cookieSaver: (String, List<String>) -> Unit = { _, _ -> }
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val url = original.url
        val host = url.host.lowercase()
        if (!url.isHttps || host !in NimsUrls.HOSTS) {
            throw IOException("Blocked non-NIMS or non-HTTPS host: $host")
        }

        val builder = original.newBuilder()
            .header("User-Agent", NimsUrls.DESKTOP_UA)

        val cookies = cookieProvider(url.toString())?.trim().orEmpty()
        if (cookies.isNotBlank() && original.header("Cookie").isNullOrBlank()) {
            builder.header("Cookie", cookies)
        }

        val response = chain.proceed(builder.build())
        val responseHost = response.request.url.host.lowercase()
        if (!response.request.url.isHttps || responseHost !in NimsUrls.HOSTS) {
            response.close()
            throw IOException("Redirected off trusted NIMS host: $responseHost")
        }

        val setCookies = response.headers("Set-Cookie")
        if (setCookies.isNotEmpty()) {
            cookieSaver(response.request.url.toString(), setCookies)
        }
        return response
    }
}
