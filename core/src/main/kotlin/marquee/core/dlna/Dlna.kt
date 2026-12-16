package marquee.core.dlna

import marquee.core.net.Http
import marquee.core.net.HttpResponse
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/** An SSDP M-SEARCH reply. */
data class SsdpReply(val location: String, val usn: String, val st: String)

/**
 * SSDP discovery of UPnP media servers. The multicast address is a parameter
 * so the tests can answer from a local responder.
 */
object Ssdp {
    const val GROUP = "239.255.255.250"
    const val PORT = 1900

    fun searchText(): String =
        "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
            "ST: urn:schemas-upnp-org:device:MediaServer:1\r\n\r\n"

    /** A 200 reply with a LOCATION -> its fields; null otherwise. Header names are case-insensitive. */
    fun parseReply(text: String?): SsdpReply? {
        if (text.isNullOrEmpty()) return null
        val lines = text.split('\n')
        val first = lines[0].trim().uppercase()
        if (!first.startsWith("HTTP/") || !first.contains(" 200")) return null
        var location = ""
        var usn = ""
        var st = ""
        for (raw in lines.drop(1)) {
            val ln = raw.trim()
            val c = ln.indexOf(':')
            if (c <= 0) continue
            val value = ln.substring(c + 1).trim()
            when (ln.substring(0, c).trim().lowercase()) {
                "location" -> location = value
                "usn" -> usn = value
                "st" -> st = value
            }
        }
        if (location.isEmpty()) return null
        if (st.isNotEmpty() && !st.lowercase().contains("mediaserver")) return null
        return SsdpReply(location, usn, st)
    }

    /** Sends M-SEARCH (twice: UDP is lossy) and collects replies for [waitMs], one per LOCATION. */
    fun discover(waitMs: Int, target: InetSocketAddress = InetSocketAddress(GROUP, PORT)): List<SsdpReply> {
        val found = LinkedHashMap<String, SsdpReply>()
        val msg = searchText().toByteArray(Charsets.US_ASCII)
        try {
            DatagramSocket().use { sock ->
                sock.soTimeout = 200
                sock.send(DatagramPacket(msg, msg.size, target))
                val started = System.currentTimeMillis()
                var resent = false
                val buf = ByteArray(8192)
                while (System.currentTimeMillis() - started < waitMs) {
                    if (!resent && System.currentTimeMillis() - started >= 600) {
                        sock.send(DatagramPacket(msg, msg.size, target))
                        resent = true
                    }
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(pkt)
                    } catch (e: SocketTimeoutException) {
                        continue
                    }
                    val r = parseReply(String(pkt.data, 0, pkt.length, Charsets.UTF_8)) ?: continue
                    found.putIfAbsent(r.location, r)
                }
            }
        } catch (e: java.io.IOException) {
            // No network to multicast on: no servers found.
        }
        return found.values.toList()
    }
}

/** A media server's ContentDirectory. */
data class DlnaServer(
    val udn: String,
    val name: String,
    val location: String,
    /** The http origin the server's URLs are relative to. */
    val base: String,
    val control: String,
    val timeoutMs: Int = 15_000,
)

/** One child of a Browse: a folder or an item, with the URLs the server offers (absolute; "" absent). */
data class DidlEntry(
    val id: String,
    val folder: Boolean,
    val title: String,
    val video: String = "",
    val size: Long = 0,
    val srt: String = "",
    val art: String = "",
    val image: String = "",
    val season: Int = -1,
    val episode: Int = -1,
    val date: Long = 0,
)

data class BrowsePage(val returned: Int, val total: Int, val entries: List<DidlEntry>)

/** UPnP/DLNA: device description and ContentDirectory Browse with paging. */
object Dlna {
    private fun parseXml(text: String): Element? = runCatching {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = false
        f.isExpandEntityReferences = false
        try {
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        } catch (e: Exception) {
            // Android's parser has no such feature and expands no external entities anyway.
        }
        f.newDocumentBuilder().parse(InputSource(StringReader(text))).documentElement
    }.getOrNull()

    private fun localName(n: Node): String = n.nodeName.substringAfter(':').lowercase()

    private fun kids(el: Element, local: String): List<Element> {
        val out = ArrayList<Element>()
        val nodes = el.childNodes
        for (i in 0 until nodes.length) {
            val n = nodes.item(i)
            if (n is Element && localName(n) == local.lowercase()) out += n
        }
        return out
    }

    private fun elements(el: Element): List<Element> {
        val out = ArrayList<Element>()
        val nodes = el.childNodes
        for (i in 0 until nodes.length) (nodes.item(i) as? Element)?.let { out += it }
        return out
    }

    private fun childText(el: Element, local: String): String = kids(el, local).firstOrNull()?.textContent?.trim() ?: ""

    private fun find(el: Element, local: String): Element? {
        if (localName(el) == local.lowercase()) return el
        for (k in elements(el)) find(k, local)?.let { return it }
        return null
    }

    private fun findAll(el: Element, local: String, out: MutableList<Element> = ArrayList()): List<Element> {
        if (localName(el) == local.lowercase()) out += el
        for (k in elements(el)) findAll(k, local, out)
        return out
    }

    /** "http://10.0.0.5:8200/rootDesc.xml" -> "http://10.0.0.5:8200". */
    fun origin(url: String): String {
        val s = url.indexOf("://")
        if (s < 0) return ""
        val slash = url.indexOf('/', s + 3)
        return if (slash < 0) url else url.substring(0, slash)
    }

    fun xmlEscape(s: String) =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")

    /** A device description -> the server, or null without a ContentDirectory service. */
    fun parseDescription(xml: String, location: String): DlnaServer? {
        val x = parseXml(xml) ?: return null
        val dev = find(x, "device") ?: return null
        var base = origin(location)
        val urlBase = childText(x, "URLBase")
        if (urlBase.isNotEmpty()) base = origin(urlBase)
        var control = ""
        for (svc in findAll(x, "service")) {
            if (control.isEmpty() && childText(svc, "serviceType").lowercase().contains("contentdirectory")) control = childText(svc, "controlURL")
        }
        if (control.isEmpty() || base.isEmpty()) return null
        if (!control.lowercase().startsWith("http")) control = base + (if (control.startsWith("/")) control else "/$control")
        val udn = childText(dev, "UDN").ifEmpty { location }
        return DlnaServer(udn, childText(dev, "friendlyName"), location, base, control)
    }

    fun describe(http: Http, location: String): DlnaServer? {
        val r = retry(2) { http.get(location, timeoutMs = 5000) }
        if (r.code != 200) return null
        return parseDescription(r.text, location)
    }

    fun browseBody(objectId: String, start: Int, count: Int): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:Browse xmlns:u=\"urn:schemas-upnp-org:service:ContentDirectory:1\">" +
            "<ObjectID>${xmlEscape(objectId)}</ObjectID><BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter>" +
            "<StartingIndex>$start</StartingIndex><RequestedCount>$count</RequestedCount><SortCriteria></SortCriteria></u:Browse></s:Body></s:Envelope>"

    /** A BrowseResponse envelope -> its page; null when the reply is not one. */
    fun parseBrowse(text: String): BrowsePage? {
        val env = parseXml(text) ?: return null
        val resp = find(env, "BrowseResponse") ?: return null
        val entries = ArrayList<DidlEntry>()
        val didlText = childText(resp, "Result")
        if (didlText.isNotEmpty()) {
            val didl = parseXml(didlText) ?: return null
            for (k in elements(didl)) {
                val nm = localName(k)
                if (nm == "container" || nm == "item") entries += entry(k, nm == "container")
            }
        }
        return BrowsePage(childText(resp, "NumberReturned").toIntOrNull() ?: 0, childText(resp, "TotalMatches").toIntOrNull() ?: 0, entries)
    }

    private fun entry(el: Element, folder: Boolean): DidlEntry {
        var video = ""
        var size = 0L
        var srt = ""
        var image = ""
        for (r in kids(el, "res")) {
            val url = r.textContent.trim()
            val parts = r.getAttribute("protocolInfo").lowercase().split(':')
            val mime = if (parts.size >= 3) parts[2] else ""
            when {
                mime.startsWith("video/") -> if (video.isEmpty()) { video = url; size = r.getAttribute("size").toLongOrNull() ?: 0 }
                mime == "text/srt" || mime == "text/x-srt" || mime == "application/x-subrip" -> if (srt.isEmpty()) srt = url
                mime.startsWith("image/") -> if (image.isEmpty()) image = url
            }
        }
        var art = childText(el, "albumArtURI")
        if (srt.isEmpty()) srt = childText(el, "CaptionInfoEx")
        if (srt.isEmpty()) srt = childText(el, "CaptionInfo")
        if (video.isNotEmpty() && art.isEmpty()) art = image
        return DidlEntry(
            id = el.getAttribute("id"), folder = folder, title = childText(el, "title"), video = video, size = size,
            srt = srt, art = art, image = image,
            season = childText(el, "episodeSeason").toIntOrNull() ?: -1,
            episode = childText(el, "episodeNumber").toIntOrNull() ?: -1,
            date = date(childText(el, "date")),
        )
    }

    /** "2024-05-01T20:15:00" or "2024-05-01" -> epoch seconds (UTC); 0 when not a date. */
    fun date(text: String): Long {
        val t = text.trim()
        if (!Regex("^\\d{4}-\\d{2}-\\d{2}").containsMatchIn(t)) return 0
        return runCatching {
            if (t.length == 10) LocalDate.parse(t).atStartOfDay().toEpochSecond(ZoneOffset.UTC)
            else LocalDateTime.parse(t.substring(0, 19)).toEpochSecond(ZoneOffset.UTC)
        }.getOrDefault(0L).coerceAtLeast(0)
    }

    private fun retry(tries: Int, call: () -> HttpResponse): HttpResponse {
        var r = HttpResponse(HttpResponse.UNREACHABLE, ByteArray(0), 0)
        for (i in 1..tries) {
            r = call()
            if (r.code in 200..499) return r
            if (i < tries) Thread.sleep(500L * i)
        }
        return r
    }

    fun browsePage(http: Http, server: DlnaServer, objectId: String, start: Int, count: Int): BrowsePage? {
        val headers = mapOf(
            "Content-Type" to "text/xml; charset=\"utf-8\"",
            "SOAPACTION" to "\"urn:schemas-upnp-org:service:ContentDirectory:1#Browse\"",
        )
        val body = browseBody(objectId, start, count).toByteArray(Charsets.UTF_8)
        val r = retry(3) { http.request(server.control, "POST", body, headers, server.timeoutMs) }
        if (r.code != 200) return null
        return parseBrowse(r.text)
    }

    /**
     * Every child of one container across as many pages as it takes, each
     * object once; null when any page fails: a partial folder is never the whole.
     */
    fun browseAll(http: Http, server: DlnaServer, objectId: String, pageSize: Int): List<DidlEntry>? {
        val first = browseRun(http, server, objectId, pageSize) ?: return null
        if (first.second) return first.first
        // Fewer objects than the server said: read again. A folder that changed under the
        // scan answers differently and fails; a server that over-counts answers the same.
        val again = browseRun(http, server, objectId, pageSize) ?: return null
        if (again.first.size != first.first.size) return null
        return again.first
    }

    private fun browseRun(http: Http, server: DlnaServer, objectId: String, pageSize: Int): Pair<List<DidlEntry>, Boolean>? {
        val out = ArrayList<DidlEntry>()
        val seen = HashSet<String>()
        var start = 0
        var total = 0
        for (pages in 1..2000) {
            val r = browsePage(http, server, objectId, start, pageSize) ?: return null
            total = r.total
            for (e in r.entries) if (seen.add(e.id)) out += e
            start += r.entries.size
            if (r.entries.isEmpty()) break
            if (total > 0 && out.size >= total) break
        }
        return out to (total == 0 || out.size >= total)
    }
}
