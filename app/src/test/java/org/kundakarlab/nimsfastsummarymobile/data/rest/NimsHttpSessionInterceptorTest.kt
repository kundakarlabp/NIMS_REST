package org.kundakarlab.nimsfastsummarymobile.data.rest

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class NimsHttpSessionInterceptorTest {

    @Test(expected = IOException::class)
    fun blocksPlainHttpToNims() {
        val client = OkHttpClient.Builder()
            .addInterceptor(NimsHttpSessionInterceptor())
            .build()

        val request = Request.Builder()
            .url("http://nimsts.edu.in/HBIMS/services/restful/invService/reportList?crNo=331012600686532&hosCode=33101")
            .build()

        client.newCall(request).execute()
    }

    @Test(expected = IOException::class)
    fun blocksOffHostRequests() {
        val client = OkHttpClient.Builder()
            .addInterceptor(NimsHttpSessionInterceptor())
            .build()

        val request = Request.Builder()
            .url("https://untrusted.example.com/reportList")
            .build()

        client.newCall(request).execute()
    }

    @Test
    fun forwardsCookiesAndSavesSetCookieOnTrustedNimsHost() {
        var sentCookie: String? = null
        var savedUrl: String? = null
        var savedCookies: List<String> = emptyList()

        val interceptor = NimsHttpSessionInterceptor(
            cookieProvider = { "JSESSIONID=abc123" },
            cookieSaver = { url, cookies ->
                savedUrl = url
                savedCookies = cookies
            }
        )

        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor { chain ->
                val req = chain.request()
                sentCookie = req.header("Cookie")
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .addHeader("Set-Cookie", "NIMS_SESSION=fresh; Path=/; HttpOnly")
                    .body("{}".toResponseBody())
                    .build()
            }
            .build()

        val req = Request.Builder()
            .url("https://nimsts.edu.in/HBIMS/services/restful/invService/reportList?crNo=331012600686532&hosCode=33101")
            .build()

        client.newCall(req).execute().use { res ->
            assertEquals(200, res.code)
        }

        assertEquals("JSESSIONID=abc123", sentCookie)
        assertTrue(savedUrl.orEmpty().contains("nimsts.edu.in"))
        assertEquals(listOf("NIMS_SESSION=fresh; Path=/; HttpOnly"), savedCookies)
    }
}
