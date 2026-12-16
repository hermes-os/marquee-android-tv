package app.marquee.tv.testing

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.robolectric.shadows.ShadowLooper
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * Real media over real HTTP, for the real Media3 player's tests.
 *
 * `/film.mp4` is a 3-second H.264 + AAC film. `/hls/index.m3u8` is a
 * server's conversion of a 24-second film as both servers serve it while
 * ffmpeg writes it: an EVENT playlist of 2-second segments that holds the
 * first [converted] of them and gains `#EXT-X-ENDLIST` only when [done]. Like
 * Tape Machine's, it has no `#EXT-X-START`. [segments] lists every segment
 * the player asked for, in order.
 *
 * The files in `src/test/resources/media` were made with ffmpeg:
 *
 *     ffmpeg -f lavfi -i testsrc=duration=24:size=64x36:rate=10 \
 *       -f lavfi -i sine=frequency=440:duration=24:sample_rate=22050 \
 *       -c:v libx264 -profile:v baseline -pix_fmt yuv420p -g 20 -keyint_min 20 \
 *       -sc_threshold 0 -b:v 20k -c:a aac -ac 1 -b:a 16k -f hls -hls_time 2 \
 *       -hls_list_size 0 -hls_playlist_type event \
 *       -hls_segment_filename 'seg_%05d.ts' index.m3u8
 *     ffmpeg -f lavfi -i testsrc=duration=3:size=64x36:rate=10 \
 *       -f lavfi -i sine=frequency=440:duration=3:sample_rate=22050 \
 *       -c:v libx264 -profile:v baseline -pix_fmt yuv420p -b:v 20k \
 *       -c:a aac -ac 1 -b:a 16k -movflags +faststart film.mp4
 */
class MediaFiles : AutoCloseable {
    companion object {
        const val SEGMENTS = 12
        const val SEGMENT_MS = 2000L
        const val FILM_MS = SEGMENTS * SEGMENT_MS
    }

    @Volatile var converted = SEGMENTS
    @Volatile var done = true
    val segments: MutableList<String> = Collections.synchronizedList(ArrayList())

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { ex -> ex.use { serve(it) } }
        start()
    }
    val url = "http://127.0.0.1:${server.address.port}"

    private fun resource(name: String): ByteArray? = MediaFiles::class.java.getResourceAsStream("/media/$name")?.use { it.readBytes() }

    private fun playlist(): String = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:0\n#EXT-X-PLAYLIST-TYPE:EVENT\n")
        for (i in 0 until converted.coerceAtMost(SEGMENTS)) append("#EXTINF:2.000000,\nseg_%05d.ts\n".format(i))
        if (done) append("#EXT-X-ENDLIST\n")
    }

    private fun serve(ex: HttpExchange) {
        val path = ex.requestURI.path
        val (body, type) = when {
            path == "/film.mp4" -> resource("film.mp4") to "video/mp4"
            path == "/hls/index.m3u8" -> playlist().toByteArray() to "application/vnd.apple.mpegurl"
            path.startsWith("/hls/seg_") -> {
                val name = path.removePrefix("/hls/")
                val n = name.removePrefix("seg_").removeSuffix(".ts").toIntOrNull() ?: -1
                segments += name
                (if (n in 0 until converted) resource("hls/$name") else null) to "video/mp2t"
            }
            else -> null to ""
        }
        if (body == null) {
            ex.sendResponseHeaders(404, -1)
            return
        }
        ex.responseHeaders.add("Content-Type", type)
        ex.responseHeaders.add("Accept-Ranges", "bytes")
        val range = ex.requestHeaders.getFirst("Range")?.let { Regex("bytes=(\\d+)-(\\d*)").find(it) }
        if (range != null) {
            val from = range.groupValues[1].toInt()
            val to = range.groupValues[2].toIntOrNull()?.coerceAtMost(body.size - 1) ?: (body.size - 1)
            if (from >= body.size) {
                ex.sendResponseHeaders(416, -1)
                return
            }
            ex.responseHeaders.add("Content-Range", "bytes $from-$to/${body.size}")
            ex.sendResponseHeaders(206, (to - from + 1).toLong())
            ex.responseBody.write(body, from, to - from + 1)
        } else {
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.write(body)
        }
    }

    override fun close() = server.stop(0)
}

/**
 * Runs the main looper until [cond], for up to [ms]. Media3 works on its own
 * thread and reports on the main one; the main looper's clock (the one
 * Media3 plays and polls by) is moved on as much as real time passes, so a
 * playlist that grows in real time is polled as on a TV.
 */
fun runMainUntil(what: String, ms: Long = 15_000, cond: () -> Boolean) {
    if (!runMain(ms, cond)) throw AssertionError("timed out waiting for $what")
}

/** Runs the main looper for [ms]. */
fun runMainFor(ms: Long) {
    runMain(ms) { false }
}

private fun runMain(ms: Long, cond: () -> Boolean): Boolean {
    val start = System.nanoTime()
    var ran = 0L
    while (ran < ms) {
        val now = (System.nanoTime() - start) / 1_000_000
        if (now > ran) {
            ShadowLooper.idleMainLooper(now - ran, TimeUnit.MILLISECONDS)
            ran = now
        }
        if (cond()) return true
        Thread.sleep(5)
    }
    return false
}
