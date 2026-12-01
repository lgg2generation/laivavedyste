package lt.ekdev.learnunlock.media

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.http.takeFrom
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import lt.ekdev.learnunlock.domain.media.ImagePolicy

/** Largest image body read, in bytes (10 MiB). */
const val MAX_IMAGE_BYTES = 10L * 1024 * 1024

private const val MAX_REDIRECTS = 3
private val REDIRECTS = setOf(301, 302, 303, 307, 308)
private val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")

/** Why an image did not load; no exception text and no URL. */
enum class ImageFailure { BLOCKED_URL, HTTP_STATUS, NOT_AN_IMAGE, TOO_LARGE, TOO_MANY_REDIRECTS, OFFLINE }

sealed interface ImageFetch {
    class Ok(val bytes: ByteArray) : ImageFetch
    data class Failed(val kind: ImageFailure) : ImageFetch
}

/**
 * Fetches an image lesson's bytes (FR-23, `add-rich-media` design §3) with its own client
 * on [engine] — never the backend client: no auth, cookies or Referer, redirects followed
 * by hand (301/302/303/307/308, at most 3, each re-checked by [ImagePolicy]), only a 200
 * with an image content type, at most [MAX_IMAGE_BYTES] by length and while reading.
 */
class ImageFetcher(engine: HttpClientEngine) {

    private val client = HttpClient(engine) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            requestTimeoutMillis = 30_000
            socketTimeoutMillis = 10_000
        }
    }

    suspend fun fetch(url: String): ImageFetch {
        var current = url
        var hops = 0
        while (true) {
            if (!ImagePolicy.check(current)) return ImageFetch.Failed(ImageFailure.BLOCKED_URL)
            val step = try {
                fetchOnce(current)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return ImageFetch.Failed(ImageFailure.OFFLINE)
            }
            when (step) {
                is Step.Done -> return step.result
                is Step.Redirect -> {
                    if (++hops > MAX_REDIRECTS) return ImageFetch.Failed(ImageFailure.TOO_MANY_REDIRECTS)
                    current = resolve(current, step.location) ?: return ImageFetch.Failed(ImageFailure.BLOCKED_URL)
                }
            }
        }
    }

    private sealed interface Step {
        class Done(val result: ImageFetch) : Step
        class Redirect(val location: String) : Step
    }

    private suspend fun fetchOnce(url: String): Step =
        client.prepareGet(url) {
            header(HttpHeaders.Accept, "image/png, image/jpeg, image/webp, image/gif")
        }.execute { response ->
            val status = response.status.value
            val location = response.headers[HttpHeaders.Location]
            when {
                status in REDIRECTS && location != null -> Step.Redirect(location)
                status != 200 -> Step.Done(ImageFetch.Failed(ImageFailure.HTTP_STATUS))
                response.contentType()?.withoutParameters()?.toString()?.lowercase() !in IMAGE_TYPES ->
                    Step.Done(ImageFetch.Failed(ImageFailure.NOT_AN_IMAGE))
                (response.contentLength() ?: 0L) > MAX_IMAGE_BYTES -> Step.Done(ImageFetch.Failed(ImageFailure.TOO_LARGE))
                else -> Step.Done(readCapped(response.bodyAsChannel()))
            }
        }

    private suspend fun readCapped(channel: io.ktor.utils.io.ByteReadChannel): ImageFetch {
        val out = ByteArrayBuilder()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = channel.readAvailable(buffer, 0, buffer.size)
            if (n < 0) break
            out.append(buffer, n)
            if (out.size > MAX_IMAGE_BYTES) return ImageFetch.Failed(ImageFailure.TOO_LARGE)
        }
        return ImageFetch.Ok(out.toByteArray())
    }

    // A Location resolved against the URL that sent it; null when it cannot be parsed.
    private fun resolve(base: String, location: String): String? {
        // Printable ASCII only: nothing hidden that the URL builder would percent-encode past the policy.
        if (location.isEmpty() || location.any { it.code !in 0x21..0x7E }) return null
        return try {
            URLBuilder(base).takeFrom(location).buildString()
        } catch (e: Exception) {
            null
        }
    }
}

/** A growable byte buffer. */
private class ByteArrayBuilder {
    private var data = ByteArray(64 * 1024)
    var size = 0
        private set

    fun append(src: ByteArray, length: Int) {
        if (size + length > data.size) data = data.copyOf(maxOf(data.size * 2, size + length))
        src.copyInto(data, size, 0, length)
        size += length
    }

    fun toByteArray(): ByteArray = data.copyOf(size)
}
