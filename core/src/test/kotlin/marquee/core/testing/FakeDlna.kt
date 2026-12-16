package marquee.core.testing

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

/** One file of the fixture library, as the drive lays it out. */
data class FixtureFile(val path: String, val size: Long = 1000, val date: String = "2024-05-01T20:15:00")

/**
 * The fixture library, laid out like the Tape Machine drive:
 *   <root>/MOVIES/<Genre>/<Title (Year)>/<video> + poster.jpg, fanart.jpg, <video>.srt
 *   <root>/TV/<Show>/poster.jpg, fanart.jpg, Season N/<episode> + <episode>.jpg + <episode>.srt
 */
class FixtureLibrary(val files: List<FixtureFile>) {
    companion object {
        fun standard(extraComedies: Int = 0, longSeason: Int = 0): FixtureLibrary {
            val f = ArrayList<FixtureFile>()
            fun movie(genre: String, folder: String, ext: String = "mp4", poster: Boolean = true, fanart: Boolean = true, srt: Boolean = false, date: String = "2024-05-01T20:15:00", size: Long = 5_000_000) {
                val dir = "Tape-Machine/MOVIES/$genre/$folder"
                f += FixtureFile("$dir/$folder.$ext", size, date)
                if (poster) f += FixtureFile("$dir/poster.jpg", 100)
                if (fanart) f += FixtureFile("$dir/fanart.jpg", 100)
                if (srt) f += FixtureFile("$dir/$folder.srt", 10)
            }
            movie("Action", "The Matrix (1999)", srt = true, date = "2024-01-02T10:00:00")
            f += FixtureFile("Tape-Machine/MOVIES/Action/The Matrix (1999)/The Matrix Trailer.mp4", 20, "2024-01-02T10:00:00")
            movie("Action", "The Matrix Reloaded (2003)", ext = "mkv", date = "2024-01-03T10:00:00")
            movie("Family", "Paddington (2014)", date = "2024-03-01T10:00:00")
            movie("Kids", "Bluey The Movie (2024)", fanart = false, date = "2024-06-01T10:00:00")
            movie("Horror", "Halloween (1978)", poster = false, date = "2023-10-01T10:00:00")
            movie("Comedy", "Home Alone (1990)", date = "2023-12-01T10:00:00")
            movie("Drama", "Black Mirror Bandersnatch (2018)", ext = "mkv", date = "2024-02-01T10:00:00")
            for (i in 1..extraComedies) movie("Comedy", "Comedy Film %03d (2001)".format(i), poster = false, fanart = false, date = "2022-01-01T10:00:00")
            fun ep(show: String, season: String, name: String, ext: String = "mkv", thumb: Boolean = true, srt: Boolean = false, date: String = "2024-04-01T10:00:00") {
                val dir = "Tape-Machine/TV/$show/$season"
                f += FixtureFile("$dir/$name.$ext", 3_000_000, date)
                if (thumb) f += FixtureFile("$dir/$name.jpg", 100)
                if (srt) f += FixtureFile("$dir/$name.srt", 10)
            }
            f += FixtureFile("Tape-Machine/TV/Bluey (2018)/poster.jpg", 100)
            f += FixtureFile("Tape-Machine/TV/Bluey (2018)/fanart.jpg", 100)
            ep("Bluey (2018)", "Season 1", "Bluey - S01E01 - Magic Xylophone", srt = true, date = "2024-04-01T10:00:00")
            ep("Bluey (2018)", "Season 1", "Bluey.S01E02.Hospital.720p.WEB-DL.x264", date = "2024-04-02T10:00:00")
            ep("Bluey (2018)", "Season 2", "Bluey - S02E01 - Dance Mode", thumb = false, date = "2024-04-03T10:00:00")
            f += FixtureFile("Tape-Machine/TV/The Office (US)/poster.jpg", 100)
            ep("The Office (US)", "Season 1", "The Office - 1x01 - Pilot", ext = "mp4", date = "2024-05-01T10:00:00")
            ep("The Office (US)", "Season 1", "The Office - 1x02 - Diversity Day", ext = "mp4", date = "2024-05-02T10:00:00")
            ep("The Office (US)", "Season 2", "S02E01 The Dundies", ext = "mp4", date = "2024-05-03T10:00:00")
            ep("The Office (US)", "Specials", "The Office - S00E01 - Blooper Reel", ext = "mp4")
            for (i in 1..longSeason) ep("Long Show", "Season 1", "Long Show - S01E%03d - Part %d".format(i, i), thumb = false, date = "2021-01-01T10:00:00")
            return FixtureLibrary(f)
        }
    }
}

private fun xmlEscape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

private fun respond(ex: HttpExchange, code: Int, body: ByteArray, type: String, extra: Map<String, String> = emptyMap()) {
    ex.responseHeaders.add("Content-Type", type)
    extra.forEach { (k, v) -> ex.responseHeaders.add(k, v) }
    if (ex.requestMethod == "HEAD" || code == 204) {
        ex.sendResponseHeaders(code, -1)
    } else {
        ex.sendResponseHeaders(code, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) ex.responseBody.use { it.write(body) }
    }
    ex.close()
}

/**
 * A stand-in for minidlna: a UPnP device description and a ContentDirectory
 * whose Browse is paged (and capped at [pageCap] objects a page), serving the
 * fixture library's folder view untyped (pictures and subtitles listed beside
 * the videos), with its media folder under "Browse Folders".
 */
class FakeDlnaServer(
    private val lib: FixtureLibrary,
    val friendlyName: String = "Tape Machine (iMac)",
    val udn: String = "uuid:4d696e69-444c-164e-9d41-001122334455",
    private val pageCap: Int = 50,
) : AutoCloseable {
    private class Node(val id: String, val title: String, val parent: String, val file: FixtureFile? = null) {
        val kids = ArrayList<Node>()
    }

    private val nodes = LinkedHashMap<String, Node>()
    private val server: HttpServer = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    val browseCalls = AtomicInteger()
    /** Fail every Browse after this many (a server that dies mid-scan); -1 never. */
    @Volatile var failAfter = -1
    /** Pages overlap their predecessor by one object (a server whose index shifts). */
    @Volatile var overlap = false

    val base get() = "http://127.0.0.1:${server.address.port}"
    val location get() = "$base/rootDesc.xml"

    init {
        val root = Node("0", "root", "-1")
        nodes["0"] = root
        add(root, Node("1", "Music", "0"))
        val video = Node("2", "Video", "0")
        add(root, video)
        add(video, Node("2$8", "All Video", "2"))
        val browse = Node("64", "Browse Folders", "0")
        add(root, browse)
        val media = Node("64$0", "Media", "64")
        add(browse, media)
        var next = 0
        val folders = HashMap<String, Node>()
        for (file in lib.files) {
            var parent = media
            val parts = file.path.split('/')
            var acc = ""
            for (dir in parts.dropLast(1)) {
                acc = if (acc.isEmpty()) dir else "$acc/$dir"
                parent = folders.getOrPut(acc) {
                    val n = Node(parent.id + "$" + (next++), dir, parent.id)
                    add(parent, n)
                    n
                }
            }
            val name = parts.last()
            add(parent, Node("64$" + "f" + (next++), name.substringBeforeLast('.'), parent.id, file))
        }
        server.createContext("/") { ex -> handle(ex) }
        server.start()
    }

    private fun add(parent: Node, n: Node) {
        parent.kids += n
        nodes[n.id] = n
    }

    private fun mime(name: String) = when (name.substringAfterLast('.').lowercase()) {
        "mp4" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "jpg" -> "image/jpeg"
        "srt" -> "text/srt"
        else -> "application/octet-stream"
    }

    private fun mediaUrl(n: Node) = "$base/MediaItems/${n.id.substringAfterLast('$')}.${n.file!!.path.substringAfterLast('.')}"

    private fun didl(n: Node): String {
        if (n.file == null) {
            return "<container id=\"${xmlEscape(n.id)}\" parentID=\"${xmlEscape(n.parent)}\" restricted=\"1\" childCount=\"${n.kids.size}\">" +
                "<dc:title>${xmlEscape(n.title)}</dc:title><upnp:class>object.container.storageFolder</upnp:class></container>"
        }
        val name = n.file.path.substringAfterLast('/')
        val m = mime(name)
        val sb = StringBuilder("<item id=\"${xmlEscape(n.id)}\" parentID=\"${xmlEscape(n.parent)}\" restricted=\"1\"><dc:title>${xmlEscape(n.title)}</dc:title>")
        sb.append("<dc:date>${n.file.date}</dc:date>")
        if (m.startsWith("video/")) {
            sb.append("<upnp:class>object.item.videoItem</upnp:class>")
            val parent = nodes[n.parent]!!
            parent.kids.firstOrNull { it.file != null && it.title == n.title && it.file.path.endsWith(".srt") }?.let {
                sb.append("<sec:CaptionInfoEx sec:type=\"srt\">${xmlEscape(mediaUrl(it))}</sec:CaptionInfoEx>")
            }
            parent.kids.firstOrNull { it.file != null && it.title == n.title && it.file.path.endsWith(".jpg") }?.let {
                sb.append("<upnp:albumArtURI>${xmlEscape("$base/AlbumArt/${it.id.substringAfterLast('$')}-160.jpg")}</upnp:albumArtURI>")
            }
            sb.append("<res size=\"${n.file.size}\" protocolInfo=\"http-get:*:$m:DLNA.ORG_OP=01\">${xmlEscape(mediaUrl(n))}</res>")
        } else {
            sb.append("<upnp:class>object.item.imageItem.photo</upnp:class>")
            sb.append("<res size=\"${n.file.size}\" protocolInfo=\"http-get:*:$m:*\">${xmlEscape(mediaUrl(n))}</res>")
        }
        sb.append("</item>")
        return sb.toString()
    }

    private fun handle(ex: HttpExchange) {
        val path = ex.requestURI.path
        when {
            path == "/rootDesc.xml" -> respond(ex, 200, description().toByteArray(), "text/xml")
            path == "/ctl/ContentDir" && ex.requestMethod == "POST" -> browse(ex)
            path.startsWith("/MediaItems/") || path.startsWith("/AlbumArt/") -> respond(ex, 200, "x".repeat(16).toByteArray(), "application/octet-stream")
            else -> respond(ex, 404, ByteArray(0), "text/plain")
        }
    }

    private fun description() = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0"><specVersion><major>1</major><minor>0</minor></specVersion>
<device><deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType><friendlyName>${xmlEscape(friendlyName)}</friendlyName>
<manufacturer>Justin Maggard</manufacturer><modelName>Windows Media Connect compatible (MiniDLNA)</modelName><UDN>$udn</UDN>
<serviceList><service><serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType><serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId>
<controlURL>/ctl/ContentDir</controlURL><eventSubURL>/evt/ContentDir</eventSubURL><SCPDURL>/ContentDir.xml</SCPDURL></service></serviceList></device></root>"""

    private fun browse(ex: HttpExchange) {
        val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
        val n = browseCalls.incrementAndGet()
        if (failAfter in 0 until n) {
            respond(ex, 500, ByteArray(0), "text/plain")
            return
        }
        fun field(name: String) = Regex("<$name>(.*?)</$name>").find(body)?.groupValues?.get(1) ?: ""
        val objectId = field("ObjectID").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
        var start = field("StartingIndex").toIntOrNull() ?: 0
        val count = field("RequestedCount").toIntOrNull() ?: 0
        val node = nodes[objectId]
        if (node == null) {
            respond(ex, 500, ByteArray(0), "text/plain")
            return
        }
        if (overlap && start > 0) start -= 1
        val want = minOf(if (count <= 0) pageCap else count, pageCap)
        val page = node.kids.drop(start).take(want)
        val didlText = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
            "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:sec=\"http://www.sec.co.kr/\">" + page.joinToString("") { didl(it) } + "</DIDL-Lite>"
        val env = "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:BrowseResponse xmlns:u=\"urn:schemas-upnp-org:service:ContentDirectory:1\">" +
            "<Result>${xmlEscape(didlText)}</Result><NumberReturned>${page.size}</NumberReturned><TotalMatches>${node.kids.size}</TotalMatches><UpdateID>1</UpdateID>" +
            "</u:BrowseResponse></s:Body></s:Envelope>"
        respond(ex, 200, env.toByteArray(Charsets.UTF_8), "text/xml; charset=\"utf-8\"")
    }

    override fun close() = server.stop(0)
}

/** Answers SSDP M-SEARCH on a loopback UDP port with the given locations. */
class SsdpResponder(private val locations: List<String>) : AutoCloseable {
    private val sock = DatagramSocket(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
    val address: InetSocketAddress get() = InetSocketAddress(InetAddress.getLoopbackAddress(), sock.localPort)
    @Volatile private var running = true
    val searches = AtomicInteger()
    private val thread = Thread {
        val buf = ByteArray(2048)
        while (running) {
            val p = DatagramPacket(buf, buf.size)
            try {
                sock.receive(p)
            } catch (e: Exception) {
                break
            }
            val text = String(p.data, 0, p.length)
            if (!text.startsWith("M-SEARCH")) continue
            searches.incrementAndGet()
            for ((i, loc) in locations.withIndex()) {
                val reply = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1810\r\nST: urn:schemas-upnp-org:device:MediaServer:1\r\n" +
                    "USN: uuid:test-$i::urn:schemas-upnp-org:device:MediaServer:1\r\nEXT:\r\nSERVER: Linux UPnP/1.0 MiniDLNA/1.3.3\r\nLOCATION: $loc\r\n\r\n"
                val b = reply.toByteArray()
                sock.send(DatagramPacket(b, b.size, p.socketAddress))
            }
            // A reply from something that is not a media server, which discovery ignores.
            val other = "HTTP/1.1 200 OK\r\nST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\nLOCATION: http://127.0.0.1:1/igd.xml\r\n\r\n".toByteArray()
            sock.send(DatagramPacket(other, other.size, p.socketAddress))
        }
    }.apply { isDaemon = true; start() }

    override fun close() {
        running = false
        sock.close()
        thread.join(1000)
    }
}
