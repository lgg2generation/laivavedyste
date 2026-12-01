package lt.ekdev.learnunlock.media

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

/** FR-23: the image fetch sends nothing personal and stays in bounds. */
class ImageFetcherTest {

    private val url = "https://img.example.org/d.png"
    private val requests = mutableListOf<HttpRequestData>()

    private fun fetcher(answer: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData) =
        ImageFetcher(MockEngine { request -> requests += request; answer(request) })

    private fun png(length: Long? = null) = headersOf(
        *listOfNotNull(
            HttpHeaders.ContentType to listOf("image/png"),
            length?.let { HttpHeaders.ContentLength to listOf(it.toString()) },
        ).toTypedArray(),
    )

    private suspend fun failure(f: ImageFetcher, target: String = url): ImageFailure =
        assertIs<ImageFetch.Failed>(f.fetch(target)).kind

    @Test
    fun fr23_loadsAnImageWithoutPersonalHeaders() = runTest {
        val result = fetcher { respond(ByteArray(1024) { 7 }, HttpStatusCode.OK, png()) }.fetch(url)
        assertEquals(1024, assertIs<ImageFetch.Ok>(result).bytes.size)
        val headers = requests.single().headers
        for (name in listOf(HttpHeaders.Authorization, HttpHeaders.Cookie, HttpHeaders.Referrer)) assertNull(headers[name], name)
        assertEquals(url, requests.single().url.toString())
    }

    @Test
    fun fr23_redirectToHttpIsBlocked() = runTest {
        val f = fetcher { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://img.example.org/d.png")) }
        assertEquals(ImageFailure.BLOCKED_URL, failure(f))
        assertEquals(1, requests.size)
    }

    @Test
    fun fr23_atMostThreeRedirects() = runTest {
        var n = 0
        val f = fetcher { n++; respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/next$n.png")) }
        assertEquals(ImageFailure.TOO_MANY_REDIRECTS, failure(f))
        assertEquals(4, requests.size)
        assertEquals("https://img.example.org/next1.png", requests[1].url.toString())
    }

    @Test
    fun fr23_followsOneRedirect() = runTest {
        val f = fetcher { req ->
            if (req.url.encodedPath == "/d.png") {
                respond("", HttpStatusCode.MovedPermanently, headersOf(HttpHeaders.Location, "https://cdn.example.org/e.png"))
            } else {
                respond(ByteArray(3), HttpStatusCode.OK, png())
            }
        }
        assertIs<ImageFetch.Ok>(f.fetch(url))
        assertEquals(2, requests.size)
        assertNull(requests[1].headers[HttpHeaders.Referrer])
    }

    @Test
    fun fr23_otherRedirectStatusesAreRefused() = runTest {
        val f = fetcher { respond("", HttpStatusCode.NotModified, headersOf(HttpHeaders.Location, "/x.png")) }
        assertEquals(ImageFailure.HTTP_STATUS, failure(f))
    }

    @Test
    fun fr23_tooLargeByLengthOrByReading() = runTest {
        val byLength = fetcher { respond(ByteArray(10), HttpStatusCode.OK, png(length = 10_485_761)) }
        assertEquals(ImageFailure.TOO_LARGE, failure(byLength))
        val byReading = fetcher { respond(ByteReadChannel(ByteArray(10_485_761)), HttpStatusCode.OK, png()) }
        assertEquals(ImageFailure.TOO_LARGE, failure(byReading))
    }

    @Test
    fun fr23_onlyImageContentTypes() = runTest {
        for (type in listOf("text/html", "image/svg+xml")) {
            val f = fetcher { respond("<svg/>", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, type)) }
            assertEquals(ImageFailure.NOT_AN_IMAGE, failure(f), type)
        }
        val withParams = fetcher { respond(ByteArray(4), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/JPEG; q=1")) }
        assertIs<ImageFetch.Ok>(withParams.fetch(url))
    }

    @Test
    fun fr23_statusNetworkErrorAndBlockedUrl() = runTest {
        assertEquals(ImageFailure.HTTP_STATUS, failure(fetcher { respond("", HttpStatusCode.NotFound) }))
        assertEquals(ImageFailure.OFFLINE, failure(fetcher { throw IllegalStateException("connection refused") }))
        requests.clear()
        assertEquals(ImageFailure.BLOCKED_URL, failure(fetcher { respond("", HttpStatusCode.OK) }, "http://img.example.org/d.png"))
        assertEquals(0, requests.size)
    }
}
