package app.marquee.tv.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.database.sqlite.transaction
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import marquee.core.Catalog
import marquee.core.Profile
import marquee.core.RememberedServer
import marquee.core.Settings
import marquee.core.Watch

/**
 * Everything the TV keeps, in one SQLite database in the app's private
 * storage: the catalog cache (so a cold start shows the library at once and
 * an unreachable server never empties it), the settings with the servers'
 * device tokens, the profiles, each profile's watch state, its saved story,
 * and what has been sent to a /api/v1 server.
 *
 * Watch state lives in its own table and nothing that refreshes or replaces
 * the catalog touches it.
 */
class Store(context: Context, name: String? = "marquee.db") : SQLiteOpenHelper(context, name, null, VERSION) {
    companion object {
        const val VERSION = 1
        private val json = Json { ignoreUnknownKeys = true }
        private val profileList = ListSerializer(Profile.serializer())
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE kv (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        db.execSQL("CREATE TABLE watch (profile TEXT NOT NULL, id TEXT NOT NULL, p INTEGER NOT NULL, d INTEGER NOT NULL, w INTEGER NOT NULL, t INTEGER NOT NULL, PRIMARY KEY (profile, id))")
        db.execSQL("CREATE TABLE story (profile TEXT PRIMARY KEY, text TEXT NOT NULL)")
        db.execSQL("CREATE TABLE sent (profile TEXT NOT NULL, server TEXT NOT NULL, id TEXT NOT NULL, t INTEGER NOT NULL, PRIMARY KEY (profile, server, id))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    private fun get(k: String): String? =
        readableDatabase.rawQuery("SELECT v FROM kv WHERE k = ?", arrayOf(k)).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun put(k: String, v: String?) {
        if (v == null) writableDatabase.delete("kv", "k = ?", arrayOf(k))
        else writableDatabase.insertWithOnConflict("kv", null, ContentValues().apply { put("k", k); put("v", v) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    // ---------- catalog cache ----------

    fun loadCatalog(): Catalog? = Catalog.decode(get("catalog"))
    fun saveCatalog(cat: Catalog) = put("catalog", cat.encode())

    fun remembered(): RememberedServer = RememberedServer(get("server.udn") ?: "", get("server.location") ?: "")
    fun setRemembered(r: RememberedServer) {
        put("server.udn", r.udn)
        put("server.location", r.location)
    }

    // ---------- settings ----------

    /** A value that cannot be read starts over from the defaults, leaving the watch state alone. */
    fun loadSettings(): Settings = Settings.parse(get("settings"))
    fun saveSettings(s: Settings) = put("settings", s.encode())

    // ---------- profiles ----------

    fun loadProfiles(): List<Profile> =
        get("profiles")?.let { runCatching { json.decodeFromString(profileList, it) }.getOrNull() }?.takeIf { it.isNotEmpty() }
            ?: marquee.core.Profiles.defaults.also { saveProfiles(it) }

    fun saveProfiles(list: List<Profile>) = put("profiles", json.encodeToString(profileList, list))

    fun activeProfile(): String = get("profile.active") ?: ""
    fun setActiveProfile(id: String) = put("profile.active", id)

    /** Deleting a profile removes its watch progress, story and sync marks. */
    fun deleteProfileData(id: String) {
        writableDatabase.delete("watch", "profile = ?", arrayOf(id))
        writableDatabase.delete("story", "profile = ?", arrayOf(id))
        writableDatabase.delete("sent", "profile = ?", arrayOf(id))
    }

    // ---------- watch state ----------

    fun loadWatch(profile: String): MutableMap<String, Watch> {
        val out = HashMap<String, Watch>()
        readableDatabase.rawQuery("SELECT id, p, d, w, t FROM watch WHERE profile = ?", arrayOf(profile)).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = Watch(c.getInt(1), c.getInt(2), c.getInt(3) == 1, c.getLong(4))
        }
        return out
    }

    fun putWatch(profile: String, records: Map<String, Watch>) {
        writableDatabase.transaction {
            for ((id, v) in records) {
                insertWithOnConflict("watch", null, ContentValues().apply {
                    put("profile", profile); put("id", id); put("p", v.p); put("d", v.d); put("w", if (v.w) 1 else 0); put("t", v.t)
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    // ---------- the interactive film's story, per profile ----------

    fun loadStory(profile: String): String? =
        readableDatabase.rawQuery("SELECT text FROM story WHERE profile = ?", arrayOf(profile)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun saveStory(profile: String, text: String) {
        writableDatabase.insertWithOnConflict("story", null, ContentValues().apply { put("profile", profile); put("text", text) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun forgetStory(profile: String) {
        writableDatabase.delete("story", "profile = ?", arrayOf(profile))
    }

    // ---------- what a /api/v1 server has been sent ----------

    fun loadSent(profile: String, server: String): MutableMap<String, Long> {
        val out = HashMap<String, Long>()
        readableDatabase.rawQuery("SELECT id, t FROM sent WHERE profile = ? AND server = ?", arrayOf(profile, server)).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = c.getLong(1)
        }
        return out
    }

    fun saveSent(profile: String, server: String, marks: Map<String, Long>) {
        writableDatabase.transaction {
            for ((id, t) in marks) {
                insertWithOnConflict("sent", null, ContentValues().apply { put("profile", profile); put("server", server); put("id", id); put("t", t) }, SQLiteDatabase.CONFLICT_REPLACE)
            }
        }
    }

    /** Forget this server: its sync marks go with its token (the settings), the watch state stays. */
    fun forgetServer(server: String) {
        writableDatabase.delete("sent", "server = ?", arrayOf(server))
    }
}
