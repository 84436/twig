package app.twig.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.twig.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Each site's own icon for its links, by host (lower case, no "www."), as a small PNG. They live in
 * icons.db, a file of their own: it's a cache that can always be fetched again, so a change to it
 * never touches the notes. YouTube, GitHub, Twitter (the blue bird, for x.com too) and osu! come with
 * the app; any other host is fetched once, the first time one of its links shows.
 */
object Favicons {
    private val seeds = mapOf(
        "youtube.com" to R.raw.favicon_youtube,
        "m.youtube.com" to R.raw.favicon_youtube,
        "youtu.be" to R.raw.favicon_youtube,
        "github.com" to R.raw.favicon_github,
        "twitter.com" to R.raw.favicon_twitter,
        "mobile.twitter.com" to R.raw.favicon_twitter,
        "x.com" to R.raw.favicon_twitter,
        "mobile.x.com" to R.raw.favicon_twitter,
        "osu.ppy.sh" to R.raw.favicon_osu,
    )
    private const val SIZE = 64

    /** Network: a URL's bytes, at most [max]; null when the site answers with an error. Throws when it can't be reached. Swappable for tests. */
    var get: (url: String, max: Int) -> ByteArray? = ::download

    /** Every known host's PNG; an empty one means the site has no icon Twig can show. */
    var pngs by mutableStateOf(emptyMap<String, ByteArray>())
        private set

    private lateinit var db: IconDb
    private val asked = HashSet<String>()

    /** Called from [Store.init]; [load] follows on its loading thread. */
    fun init(ctx: Context) {
        db = IconDb(ctx.applicationContext)
        pngs = emptyMap()
        asked.clear()
        get = ::download
    }

    fun load() {
        pngs = db.all()
    }

    /** Fetches [host]'s icon if it isn't known yet. Main thread. */
    fun request(host: String) {
        if (host in pngs || !asked.add(host)) return
        Store.appScope.launch {
            val png = withContext(Dispatchers.IO) { find(host)?.also { db.put(host, it) } } ?: return@launch
            pngs = pngs + (host to png)
        }
    }

    /**
     * Fetches [host]'s icon again, even if it's known ("use page title & refresh favicon"). Keeps the
     * old one when the site has none or can't be reached. Twig's own icons (the bird!) stay. Main thread.
     */
    fun refresh(host: String) {
        if (host in seeds) return
        asked += host
        Store.appScope.launch {
            val png = withContext(Dispatchers.IO) { find(host)?.takeIf { it.isNotEmpty() }?.also { db.put(host, it) } } ?: return@launch
            pngs = pngs + (host to png)
        }
    }

    private val linkTag = Regex("""<link\b[^>]*>""", RegexOption.IGNORE_CASE)

    private fun attr(tag: String, name: String) =
        Regex("""\b$name\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)?.replace("&amp;", "&")

    /**
     * The site's icon as a small PNG, empty when it has none. Home-screen icons first: they're big and
     * have a background of their own, so they show on light and dark alike. Null when the site can't be reached.
     */
    private fun find(host: String): ByteArray? {
        val home = URL("https://$host/")
        val html = try {
            get(home.toString(), 256 * 1024)?.let { String(it) }.orEmpty()
        } catch (e: IOException) {
            return null
        }
        val declared = linkTag.findAll(html).mapNotNull { m ->
            val rel = attr(m.value, "rel")?.lowercase()?.split(' ') ?: return@mapNotNull null
            val href = attr(m.value, "href")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val svg = href.substringBefore('?').endsWith(".svg", ignoreCase = true) || attr(m.value, "type")?.contains("svg") == true
            if (svg || rel.none { it == "icon" || it.startsWith("apple-touch-icon") }) return@mapNotNull null
            val size = attr(m.value, "sizes")?.substringBefore('x')?.toIntOrNull() ?: 16
            val score = if (rel.any { it.startsWith("apple-touch-icon") }) 1000 + size else size
            score to runCatching { URL(home, href).toString() }.getOrNull()
        }.sortedByDescending { it.first }.mapNotNull { it.second }.toList()
        var unreachable = false
        for (url in declared + URL(home, "/favicon.ico").toString()) {
            val bytes = try {
                get(url, 512 * 1024)
            } catch (e: IOException) {
                unreachable = true
                null
            } ?: continue
            small(bytes)?.let { return it }
        }
        return if (unreachable) null else ByteArray(0)
    }

    /** Any image Android can read (PNG, ICO, JPEG, WebP, ...) as a PNG at most [SIZE] pixels wide. */
    private fun small(bytes: ByteArray): ByteArray? {
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val scale = minOf(1f, SIZE.toFloat() / maxOf(b.width, b.height))
        val s = if (scale < 1f) Bitmap.createScaledBitmap(b, maxOf(1, (b.width * scale).toInt()), maxOf(1, (b.height * scale).toInt()), true) else b
        return ByteArrayOutputStream().also { s.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun download(url: String, max: Int): ByteArray? {
        // Android blocks cleartext; most http:// sites answer on https:// too
        val c = URL(url.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")).openConnection() as HttpURLConnection
        c.connectTimeout = 4000
        c.readTimeout = 5000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36")
        try {
            if (c.responseCode !in 200..299) return null
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(16 * 1024)
                while (out.size() < max) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            return out.toByteArray()
        } finally {
            c.disconnect()
        }
    }

    /** Bump the version when [seeds] change: the cache starts over with them. */
    private class IconDb(private val ctx: Context) : SQLiteOpenHelper(ctx, "icons.db", null, 3) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL("CREATE TABLE icons (host TEXT PRIMARY KEY, png BLOB NOT NULL)")
            for ((host, res) in seeds) db.insert("icons", null, row(host, ctx.resources.openRawResource(res).use { it.readBytes() }))
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            db.execSQL("DROP TABLE IF EXISTS icons")
            onCreate(db)
        }

        fun all(): Map<String, ByteArray> = readableDatabase.rawQuery("SELECT host, png FROM icons", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), c.getBlob(1)) }
        }

        fun put(host: String, png: ByteArray) {
            writableDatabase.insertWithOnConflict("icons", null, row(host, png), SQLiteDatabase.CONFLICT_REPLACE)
        }

        private fun row(host: String, png: ByteArray) = ContentValues().apply {
            put("host", host)
            put("png", png)
        }
    }
}
