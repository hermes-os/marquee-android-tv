package app.marquee.tv.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import android.util.Log
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import marquee.core.Redact
import marquee.core.Text
import marquee.core.dlna.Ssdp
import marquee.core.net.Http
import marquee.core.net.NetLog
import java.io.File

/** The network code's lines in logcat, with anything secret taken out first. */
class AndroidNetLog(private val secrets: () -> Collection<String>) : NetLog {
    override fun line(text: String) {
        Log.i("Marquee", Redact.text(text, secrets()))
    }
}

/**
 * SSDP on a TV: Android drops multicast replies unless a multicast lock is
 * held, so discovery holds one for its few seconds.
 */
class AndroidDiscovery(private val context: Context) : () -> List<String> {
    override fun invoke(): List<String> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wifi?.createMulticastLock("marquee-ssdp")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
        try {
            return Ssdp.discover(3000).map { it.location }
        } finally {
            try {
                lock?.release()
            } catch (e: RuntimeException) {
                // Released already: nothing to do.
            }
        }
    }
}

/**
 * Pictures for cards and backdrops: a memory cache of decoded bitmaps and a
 * disk cache in the app's cache folder, downsampled to the size a card needs.
 * A request to the /api/v1 server in use carries the device token in its
 * header ([authFor]); no other host ever sees it.
 */
class ImageLoader(context: Context, private val http: Http, private val authFor: (String) -> String?) {
    private val dir = File(context.cacheDir, "art").apply { mkdirs() }
    private val memory = object : LruCache<String, ImageBitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }
    private val gate = Semaphore(4)

    fun cached(url: String, maxWidth: Int): ImageBitmap? = memory.get("$maxWidth|$url")

    /** Drops the disk copies (Refresh catalog cache reads the pictures anew). */
    fun clear() {
        memory.evictAll()
        dir.listFiles()?.forEach { it.delete() }
    }

    suspend fun load(url: String, maxWidth: Int): ImageBitmap? {
        if (url.isEmpty()) return null
        val key = "$maxWidth|$url"
        memory.get(key)?.let { return it }
        return gate.withPermit {
            withContext(Dispatchers.IO) {
                val file = File(dir, Text.sha1Hex(url))
                if (!file.exists()) {
                    val headers = authFor(url)?.let { mapOf("Authorization" to "Bearer $it") } ?: emptyMap()
                    val r = http.get(url, headers, 15_000)
                    if (r.code != 200 || r.body.isEmpty()) return@withContext null
                    val tmp = File(dir, file.name + ".part")
                    tmp.writeBytes(r.body)
                    tmp.renameTo(file)
                }
                decode(file, maxWidth)?.asImageBitmap()?.also { memory.put(key, it) }
            }
        }
    }

    private fun decode(file: File, maxWidth: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2
        return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}
