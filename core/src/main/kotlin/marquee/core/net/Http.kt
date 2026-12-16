package marquee.core.net

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException

/**
 * One HTTP exchange. [code] is the status, [UNREACHABLE] when the request
 * could not be made (no route, refused, DNS, TLS) and [TIMEOUT] when it
 * timed out.
 */
class HttpResponse(val code: Int, val body: ByteArray, val ms: Long, val headers: Map<String, String> = emptyMap()) {
    val text: String get() = body.toString(Charsets.UTF_8)
    val reached get() = code > 0

    companion object {
        const val UNREACHABLE = -1
        const val TIMEOUT = -2
    }
}

/** The transport. Everything that calls it blocks, so it runs off the UI thread. */
fun interface Http {
    fun request(url: String, method: String, body: ByteArray?, headers: Map<String, String>, timeoutMs: Int): HttpResponse

    fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = 10_000) =
        request(url, "GET", null, headers, timeoutMs)
}

/** Where the network code says what it did. Lines never hold a token, a ticket or a query. */
fun interface NetLog {
    fun line(text: String)

    companion object {
        val NONE = NetLog { }
    }
}

/** java.net's HttpURLConnection: on the JVM for the tests and on Android for the app. */
class UrlConnectionHttp(private val maxBody: Int = 256 * 1024 * 1024) : Http {
    override fun request(url: String, method: String, body: ByteArray?, headers: Map<String, String>, timeoutMs: Int): HttpResponse {
        val started = System.nanoTime()
        fun ms() = (System.nanoTime() - started) / 1_000_000
        val conn = try {
            java.net.URI(url).toURL().openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return HttpResponse(HttpResponse.UNREACHABLE, ByteArray(0), ms())
        }
        try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = true
            conn.useCaches = false
            conn.requestMethod = method
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val stream: InputStream? = if (code >= 400) conn.errorStream else conn.inputStream
            val bytes = stream?.use { readAll(it) } ?: ByteArray(0)
            val hdrs = conn.headerFields.filterKeys { it != null }.mapKeys { it.key.lowercase() }.mapValues { it.value.firstOrNull() ?: "" }
            return HttpResponse(code, bytes, ms(), hdrs)
        } catch (e: SocketTimeoutException) {
            return HttpResponse(HttpResponse.TIMEOUT, ByteArray(0), ms())
        } catch (e: java.net.HttpRetryException) {
            // A 401 to a streamed body: the JVM will not read the answer, but the status is known.
            return HttpResponse(e.responseCode(), ByteArray(0), ms())
        } catch (e: IOException) {
            return HttpResponse(HttpResponse.UNREACHABLE, ByteArray(0), ms())
        } catch (e: IllegalArgumentException) {
            return HttpResponse(HttpResponse.UNREACHABLE, ByteArray(0), ms())
        } finally {
            conn.disconnect()
        }
    }

    private fun readAll(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > maxBody) throw IOException("body too large")
        }
        return out.toByteArray()
    }
}
