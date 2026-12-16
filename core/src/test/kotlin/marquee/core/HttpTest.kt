package marquee.core

import com.sun.net.httpserver.HttpServer
import marquee.core.net.UrlConnectionHttp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections

/** The device token stays with the server it is for, across redirects too. */
class HttpTest {
    private val seen = Collections.synchronizedList(ArrayList<Pair<String, String?>>())
    private val servers = ArrayList<HttpServer>()

    private fun server(handle: (String, HttpServer) -> Pair<Int, String>): HttpServer {
        val s = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        s.createContext("/") { ex ->
            val path = ex.requestURI.path
            seen += "${s.address.port}$path" to ex.requestHeaders.getFirst("Authorization")
            val (code, location) = handle(path, s)
            if (location.isNotEmpty()) ex.responseHeaders.add("Location", location)
            val body = "ok".toByteArray()
            ex.sendResponseHeaders(code, if (code in 300..399) -1 else body.size.toLong())
            if (code !in 300..399) ex.responseBody.use { it.write(body) }
            ex.close()
        }
        s.start()
        servers += s
        return s
    }

    @After fun close() = servers.forEach { it.stop(0) }

    @Test fun `a redirect to another host loses the Authorization header`() {
        val other = server { _, _ -> 200 to "" }
        val home = server { path, _ -> if (path == "/api/v1/stream/x") 302 to "http://localhost:${other.address.port}/elsewhere" else 200 to "" }
        val r = UrlConnectionHttp().request("http://127.0.0.1:${home.address.port}/api/v1/stream/x", "GET", null, mapOf("Authorization" to "Bearer secret-token-123456"), 5000)
        assertEquals(200, r.code)
        assertEquals("Bearer secret-token-123456", seen.first { it.first.endsWith("/api/v1/stream/x") }.second)
        assertNull(seen.first { it.first.endsWith("/elsewhere") }.second)
    }

    @Test fun `a redirect on the same server keeps it`() {
        val home = server { path, s -> if (path == "/a") 307 to "http://127.0.0.1:${s.address.port}/b" else 200 to "" }
        val r = UrlConnectionHttp().request("http://127.0.0.1:${home.address.port}/a", "GET", null, mapOf("Authorization" to "Bearer t"), 5000)
        assertEquals(200, r.code)
        assertEquals("Bearer t", seen.first { it.first.endsWith("/b") }.second)
    }

    @Test fun `a redirect loop ends`() {
        val home = server { path, _ -> 302 to path }
        val r = UrlConnectionHttp().request("http://127.0.0.1:${home.address.port}/loop", "GET", null, emptyMap(), 5000)
        assertTrue(r.code < 0)
        assertEquals(UrlConnectionHttp.MAX_REDIRECTS + 1, seen.size)
    }

    @Test fun `origins compare scheme, host and port`() {
        assertTrue(UrlConnectionHttp.sameOrigin("http://Host:80/a", "http://host/b"))
        assertTrue(UrlConnectionHttp.sameOrigin("https://h/a", "https://h:443/b"))
        assertFalse(UrlConnectionHttp.sameOrigin("http://h/a", "https://h/a"))
        assertFalse(UrlConnectionHttp.sameOrigin("http://h:8420/a", "http://h:8421/a"))
        assertFalse(UrlConnectionHttp.sameOrigin("http://h/a", "http://h.evil.example/a"))
    }
}
