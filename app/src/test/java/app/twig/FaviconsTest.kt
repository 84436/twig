package app.twig

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.twig.data.Favicons
import app.twig.data.Store
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.IOException

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FaviconsTest {
    /** A pretend web: URL to bytes; anything else answers 404. */
    private var web = mapOf<String, ByteArray>()
    private val asked = mutableListOf<String>()

    @Before
    fun setup() {
        Store.awaitLoaded()
        online()
    }

    private fun online() {
        Favicons.get = { url, _ ->
            asked += url
            web[url]
        }
    }

    private fun png(size: Int, color: Int): ByteArray {
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun decode(host: String) = Favicons.pngs.getValue(host).let { BitmapFactory.decodeByteArray(it, 0, it.size) }

    /** Mostly Twitter blue, not the X's black and white. */
    private fun bird(host: String): Boolean {
        val b = decode(host)
        val blue = (0 until b.width * b.height).map { b.getPixel(it % b.width, it / b.width) }
            .count { Color.alpha(it) > 200 && Color.blue(it) > 200 && Color.red(it) < 100 }
        return blue > b.width * b.height / 8
    }

    /** Lets a fetch finish: it runs on a background thread and lands on the main thread. */
    private fun waitFor(done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!done() && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun restart() {
        Store.init(ApplicationProvider.getApplicationContext())
        Store.awaitLoaded()
        online()
    }

    @Test
    fun theFourSitesComeWithTwig() {
        for (host in listOf("youtube.com", "m.youtube.com", "youtu.be", "github.com", "twitter.com", "mobile.twitter.com", "x.com", "mobile.x.com", "osu.ppy.sh")) {
            assertEquals(host, 64, decode(host).width)
            Favicons.request(host)
        }
        assertTrue(asked.isEmpty()) // nothing to fetch
        assertTrue(bird("twitter.com") && bird("x.com"))
    }

    @Test
    fun newBundledIconsReplaceAnOldCache() {
        // icons.db from twenty four: version 1, with the X for Twitter and a fetched site
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        ctx.deleteDatabase("icons.db")
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath("icons.db"), null).use { old ->
            old.execSQL("CREATE TABLE icons (host TEXT PRIMARY KEY, png BLOB NOT NULL)")
            old.execSQL("INSERT INTO icons VALUES ('twitter.com', ?), ('fetched.example', ?)", arrayOf(png(64, Color.BLACK), png(64, Color.RED)))
            old.version = 1
        }
        restart()
        assertTrue(bird("twitter.com"))
        assertFalse("fetched.example" in Favicons.pngs) // fetched again when it shows
    }

    @Test
    fun aNewSiteIsFetchedOnceAndKept() {
        web = mapOf(
            "https://example.com/" to """
                <link rel="icon" href="/small.png" sizes="16x16">
                <link rel="icon" type="image/svg+xml" href="/logo.svg">
                <link rel="apple-touch-icon" href="https://cdn.example.com/big.png">
            """.toByteArray(),
            "https://example.com/small.png" to png(16, Color.RED),
            "https://cdn.example.com/big.png" to png(180, Color.BLUE),
        )
        Favicons.request("example.com")
        Favicons.request("example.com")
        waitFor { "example.com" in Favicons.pngs }
        val icon = decode("example.com")
        assertEquals(64, icon.width) // the home-screen icon, made small
        assertEquals(Color.BLUE, icon.getPixel(32, 32))
        assertEquals(listOf("https://example.com/", "https://cdn.example.com/big.png"), asked) // once, and no SVG
        asked.clear()
        restart()
        assertEquals(Color.BLUE, decode("example.com").getPixel(32, 32)) // kept in icons.db
        Favicons.request("example.com")
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aSharedLinkBringsItsIcon() {
        web = mapOf("https://shared.example/favicon.ico" to png(32, Color.GREEN), "https://titled.example/favicon.ico" to png(32, Color.GREEN))
        Store.fetchTitle = { null }
        Store.addShared(Store.root, "", "https://shared.example/a")
        Store.addShared(Store.root, "Has a title already", "https://titled.example/b")
        waitFor { "shared.example" in Favicons.pngs && "titled.example" in Favicons.pngs }
        assertEquals(Color.GREEN, decode("titled.example").getPixel(16, 16))
    }

    @Test
    fun refreshFetchesAgainButKeepsWhatItHas() {
        web = mapOf("https://example.com/favicon.ico" to png(32, Color.RED))
        Favicons.request("example.com")
        waitFor { "example.com" in Favicons.pngs }
        web = mapOf("https://example.com/favicon.ico" to png(32, Color.BLUE))
        Favicons.refresh("example.com")
        waitFor { Favicons.pngs["example.com"]?.let { BitmapFactory.decodeByteArray(it, 0, it.size).getPixel(16, 16) } == Color.BLUE }
        assertEquals(Color.BLUE, decode("example.com").getPixel(16, 16))
        web = emptyMap() // the site lost its icon: keep the one we have
        asked.clear()
        Favicons.refresh("example.com")
        waitFor { asked.size >= 2 }
        assertEquals(Color.BLUE, decode("example.com").getPixel(16, 16))
        asked.clear()
        Favicons.refresh("twitter.com") // Twig's own icons stay, the bird stays
        assertTrue(asked.isEmpty())
        assertTrue(bird("twitter.com") && bird("mobile.x.com"))
    }

    @Test
    fun aPlainFaviconIcoWorks() {
        web = mapOf("https://ico.example/favicon.ico" to javaClass.getResourceAsStream("/youtube.ico")!!.readBytes())
        Favicons.request("ico.example")
        waitFor { "ico.example" in Favicons.pngs }
        assertTrue(decode("ico.example").width >= 16)
    }

    @Test
    fun noIconIsRememberedButNoNetworkIsNot() {
        Favicons.request("plain.example") // no links, no favicon.ico
        waitFor { "plain.example" in Favicons.pngs }
        assertEquals(0, Favicons.pngs.getValue("plain.example").size)
        Favicons.get = { url, _ ->
            asked += url
            throw IOException("offline")
        }
        Favicons.request("away.example")
        waitFor { asked.isNotEmpty() }
        restart()
        assertTrue("plain.example" in Favicons.pngs)
        assertFalse("away.example" in Favicons.pngs) // tried again next time
    }
}
