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

/**
 * java.net's HttpURLConnection: on the JVM for the tests and on Android for the app.
 * Redirects are followed here, not by the platform, so a device token in the
 * Authorization header goes to the server's own origin only: a redirect to
 * another scheme, host or port drops it.
 */
class UrlConnectionHttp(private val maxBody: Int = 256 * 1024 * 1024) : Http {
    override fun request(url: String, method: String, body: ByteArray?, headers: Map<String, String>, timeoutMs: Int): HttpResponse {
        val started = System.nanoTime()
        var at = url
        var sent = headers
        var verb = method
        var payload = body
        repeat(MAX_REDIRECTS + 1) {
            val r = once(at, verb, payload, sent, timeoutMs, started)
            val next = r.headers["location"]
            if (r.code !in REDIRECTS || next.isNullOrEmpty()) return r
            val target = try {
                java.net.URI(at).resolve(next.trim()).toString()
            } catch (e: IllegalArgumentException) {
                return r
            }
            if (!sameOrigin(at, target)) sent = sent.filterKeys { !it.equals("Authorization", ignoreCase = true) }
            // 303, and 301/302 after a POST, continue as a GET without the body (as browsers do).
            if (r.code == 303 || ((r.code == 301 || r.code == 302) && verb == "POST")) {
                verb = "GET"
                payload = null
            }
            at = target
        }
        return HttpResponse(HttpResponse.UNREACHABLE, ByteArray(0), (System.nanoTime() - started) / 1_000_000)
    }

    private fun once(url: String, method: String, body: ByteArray?, headers: Map<String, String>, timeoutMs: Int, started: Long): HttpResponse {
        fun ms() = (System.nanoTime() - started) / 1_000_000
        val conn = try {
            java.net.URI(url).toURL().openConnection() as HttpURLConnection
        } catch (e: Exception) {
            return HttpResponse(HttpResponse.UNREACHABLE, ByteArray(0), ms())
        }
        try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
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

    companion object {
        const val MAX_REDIRECTS = 5
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        /** Same scheme, host and port (the default port spelled or not). */
        fun sameOrigin(a: String, b: String): Boolean {
            fun origin(u: String): Triple<String, String, Int>? = try {
                val uri = java.net.URI(u)
                val scheme = uri.scheme?.lowercase() ?: return null
                val port = if (uri.port >= 0) uri.port else if (scheme == "https") 443 else 80
                Triple(scheme, uri.host?.lowercase() ?: return null, port)
            } catch (e: java.net.URISyntaxException) {
                null
            }
            val x = origin(a) ?: return false
            return x == origin(b)
        }
    }
}
