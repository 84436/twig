package app.twig

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import android.os.Looper
import app.twig.data.Markup
import app.twig.data.Node
import org.robolectric.Shadows.shadowOf
import app.twig.data.Store
import app.twig.data.TextFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [37])
class StoreTest {
    private val root get() = Store.root
    private val main = android.os.Handler(Looper.getMainLooper())

    @Before
    fun setup() {
        Store.awaitLoaded()
    }

    private fun mk(vararg texts: String, parent: Node = root): List<Node> =
        texts.map { Store.create(parent, parent.children.size, it) }

    private fun names(p: Node) = p.children.joinToString(",") { it.plain }

    @Test
    fun twoLevelsDeep() {
        val (a, loose) = mk("a", "loose")
        val (b) = mk("b", parent = a)
        assertTrue(Store.canHold(a, listOf(loose)))
        assertTrue(Store.canHold(root, listOf(a))) // Home takes lists too
        assertFalse(Store.canHold(b, listOf(loose))) // a third level
        assertFalse(Store.canHold(a, listOf(a))) // into itself
        val (list) = mk("list")
        mk("item", parent = list)
        assertFalse(Store.canHold(a, listOf(list))) // its item would be 3 deep
        assertFalse(Store.move(listOf(list), a))
        assertSame(root, list.parent)
        assertNull(Store.notice)
    }

    @Test
    fun batchMoveKeepsOrderAndUndoes() {
        val (p, dest) = mk("p", "dest")
        val (x1, x2, x3, x4) = mk("x1", "x2", "x3", "x4", parent = p)
        mk("d1", parent = dest)
        assertTrue(Store.move(listOf(x2, x4), dest))
        assertEquals("x1,x3", names(p))
        assertEquals("d1,x2,x4", names(dest))
        assertEquals("Moved 2 to dest", Store.notice!!.message)
        Store.notice!!.undo()
        assertEquals("x1,x2,x3,x4", names(p))
        assertEquals("d1", names(dest))
        assertTrue(Store.move(listOf(x1), dest))
        assertEquals("Moved to dest", Store.notice!!.message)
        assertSame(x3, p.children[1])
    }

    @Test
    fun undoMoveRespectsTwoLevels() {
        val (a) = mk("a")
        val (x) = mk("x", parent = a)
        assertTrue(Store.move(listOf(x), root))
        val undo = Store.notice!!.undo
        mk("y", parent = x) // x is a list now; back under a, y would be 3 deep
        undo()
        assertSame(root, x.parent)
    }

    @Test
    fun batchDeleteUndoes() {
        val (x1, _, x3) = mk("x1", "x2", "x3")
        mk("kid", parent = x3)
        Store.delete(listOf(x1, x3))
        assertEquals("x2", names(root))
        assertFalse(Store.isAlive(x3.children[0]))
        assertEquals("Deleted 2 bullets", Store.notice!!.message)
        Store.notice!!.undo()
        assertEquals("x1,x2,x3", names(root))
        assertTrue(Store.isAlive(x3.children[0]))
        Store.delete(listOf(x1))
        assertEquals("Deleted “x1”", Store.notice!!.message)
    }

    @Test
    fun deletingTheOpenListGoesUp() {
        val (a) = mk("a")
        mk("b", parent = a)
        Store.zoom = a
        Store.delete(listOf(a))
        assertSame(root, Store.zoom)
    }

    @Test
    fun aFileFromAnotherVersionStartsOver() {
        // Twig three's tables, under the same name
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        Store.flushBlocking()
        ctx.deleteDatabase("twig.db")
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(ctx.getDatabasePath("twig.db"), null).use { old ->
            old.execSQL(
                "CREATE TABLE nodes (id INTEGER PRIMARY KEY, parent INTEGER NOT NULL, rank REAL NOT NULL, text TEXT NOT NULL, " +
                    "url TEXT, note TEXT, kind INTEGER NOT NULL, done INTEGER NOT NULL, collapsed INTEGER NOT NULL, " +
                    "created INTEGER NOT NULL, modified INTEGER NOT NULL, attach TEXT)"
            )
            old.execSQL("CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
            old.execSQL("INSERT INTO nodes VALUES (5, 0, 1, 'from Twig three', NULL, NULL, 0, 0, 0, 0, 0, NULL)")
            old.version = 1
        }
        Store.init(ctx)
        Store.awaitLoaded()
        assertTrue(Store.allNodes().none { it.plain == "from Twig three" })
        mk("new") // and saving works with the fresh tables
        Store.flushBlocking()
        Store.init(ctx)
        Store.awaitLoaded()
        assertEquals("new", names(Store.root))
    }

    @Test
    fun sortLinksFirst() {
        val (plum, apple, yt, gh, bare) = mk("plum", "apple", "a video", "a repo", "")
        yt.url = "https://www.youtube.com/watch?v=x"
        gh.url = "https://github.com/84436/twig"
        bare.url = "http://example.com"
        Store.sort(root, descending = false, linksFirst = true)
        assertEquals(listOf(bare, gh, yt, apple, plum), root.children.toList()) // by site, without https:// and www.
        assertEquals("Sorted links first, A–Z", Store.notice!!.message)
        Store.sort(root, descending = true, linksFirst = true)
        assertEquals(listOf(yt, gh, bare, plum, apple), root.children.toList())
        Store.notice!!.undo()
        assertEquals(listOf(bare, gh, yt, apple, plum), root.children.toList())
    }

    @Test
    fun reorderAndReload() {
        val (a, b, c) = mk("a", "b", "c")
        assertTrue(Store.reorder(a, 2))
        assertFalse(Store.reorder(a, 2))
        assertEquals("b,c,a", names(root))
        a.url = "https://example.com"
        Store.toggleDone(c)
        Store.dirty(a)
        mk("b1", parent = b)
        Store.flushBlocking()
        Store.init(ApplicationProvider.getApplicationContext())
        Store.awaitLoaded()
        assertEquals("b,c,a", names(Store.root))
        val r = Store.root.children
        assertEquals("b1", names(r[0]))
        assertTrue(r[1].done)
        assertEquals("https://example.com", r[2].url)
    }

    /** Where the cursor goes next: bullet and position. */
    private fun cursor() = Store.focusReq?.let { it.nodeId to it.cursor }

    @Test
    fun enterSplitsLikeATextArea() {
        val (a, z) = mk("hello world", "z")
        mk("kid", parent = a)
        a.url = "https://example.com"
        Store.onEnter(a, "hello", listOf("", ""), " world")
        assertEquals("hello, world,z", names(root))
        assertSame(a, root.children[0]) // "hello" keeps its URL and bullets
        assertEquals("https://example.com", a.url)
        assertEquals("kid", names(a))
        assertEquals(root.children[1].id to 0, cursor()) // the cursor goes down with " world"
        // Enter at the very start pushes the text down: a blank bullet above, the cursor stays
        Store.onEnter(z, "", listOf("", ""), "z")
        assertEquals("hello, world,,z", names(root))
        // a pasted list: one bullet a line, the cursor after the last
        Store.onEnter(z, "z", listOf("", "one", "two"), "")
        assertEquals("hello, world,,z,one,two", names(root))
        assertEquals(root.children.last().id to 3, cursor())
    }

    @Test
    fun leavingABulletTidiesIt() {
        val (a, empty) = mk("a", "")
        a.url = "  Example.com/x "
        Store.finishEditing(a)
        assertEquals("https://Example.com/x", a.url)
        a.url = " "
        Store.finishEditing(a)
        assertNull(a.url)
        Store.finishEditing(empty)
        assertFalse(Store.isAlive(empty))
        assertNull(Store.notice) // nothing to undo for an empty bullet
        // an empty list title stays: it's the page you're on
        val (list) = mk("")
        Store.zoom = list
        Store.finishEditing(list)
        assertTrue(Store.isAlive(list))
    }

    @Test
    fun sortAndUndo() {
        val (list) = mk("list")
        mk("banana", "**Apple**", "cherry", "apricot", parent = list)
        Store.sort(list, descending = false)
        assertEquals("**Apple**,apricot,banana,cherry", names(list)) // bold markers don't count
        assertEquals("Sorted A–Z", Store.notice!!.message)
        Store.sort(list, descending = true)
        assertEquals("cherry,banana,apricot,**Apple**", names(list))
        Store.notice!!.undo()
        assertEquals("**Apple**,apricot,banana,cherry", names(list))
        Store.flushBlocking()
        Store.init(ApplicationProvider.getApplicationContext())
        Store.awaitLoaded()
        assertEquals("**Apple**,apricot,banana,cherry", names(Store.root.children[0]))
    }

    @Test
    fun moveUpAndDown() {
        val (a, b, c) = mk("a", "b", "c")
        assertTrue(Store.moveBy(c, -1))
        assertEquals("a,c,b", names(root))
        assertFalse(Store.moveBy(a, -1))
        assertTrue(Store.moveBy(a, 1))
        assertEquals("c,a,b", names(root))
        assertFalse(Store.moveBy(b, 1))
    }

    @Test
    fun useTitleReplacesTextWhenItArrives() {
        val (a) = mk("my tab")
        a.url = "example.com/aurora"
        val seen = ArrayList<String>()
        Store.fetchTitle = { seen.add(it); "Aurora guide" }
        Store.useTitle(a)
        assertTrue(a.id in Store.fetching)
        // the fetch runs on the IO dispatcher, then comes back to the main thread
        repeat(200) {
            if (a.id in Store.fetching) {
                Thread.sleep(10)
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
        assertEquals("Aurora guide", a.plain)
        assertEquals(listOf("https://example.com/aurora"), seen)
        assertFalse(a.id in Store.fetching)
        // the URL changed while waiting: the title is for another page, leave the text alone
        Store.fetchTitle = {
            main.post { a.url = "https://other.example" }
            Thread.sleep(50)
            "Stale title"
        }
        Store.useTitle(a)
        repeat(200) {
            if (a.id in Store.fetching) {
                Thread.sleep(10)
                shadowOf(Looper.getMainLooper()).idle()
            }
        }
        assertEquals("Aurora guide", a.plain)
    }

    @Test
    fun boldMarkup() {
        assertEquals("Bold and more", Markup.plain("**Bold** and **more**"))
        val shown = Markup.styled("a **b** c")
        assertEquals("a b c", shown.text)
        assertEquals(2 to 3, shown.spanStyles.single().let { it.start to it.end })
        val t = TextFieldState("make this bold", TextRange(5, 10)) // "this "
        Markup.toggleBold(t)
        assertEquals("make **this** bold", t.text.toString())
        Markup.toggleBold(t) // same selection, inside the markers: back off
        assertEquals("make this bold", t.text.toString())
        t.edit { selection = TextRange(5, 12) }
        Markup.toggleBold(t)
        assertEquals("make **this bo**ld", t.text.toString())
        t.edit { selection = TextRange(5, 16) } // markers included in the selection
        Markup.toggleBold(t)
        assertEquals("make this bold", t.text.toString())
        val (n) = mk("**Groceries** list")
        assertEquals("Groceries list", Store.label(n))
        // a selection that touches bold un-bolds all of it, instead of nesting markers
        val u = TextFieldState("a **b** c", TextRange(0, 9))
        Markup.toggleBold(u)
        assertEquals("a b c", u.text.toString())
        val v = TextFieldState("**See the** lights", TextRange(2, 5))
        Markup.toggleBold(v)
        assertEquals("See the lights", v.text.toString())
        assertEquals("one\ntwo", Markup.styled("**one\ntwo**").text) // bold may span a line break
        assertEquals(listOf(n), Store.search("groceries")) // markers don't get in the way of search
    }

    @Test
    fun backspaceAtTheStartJoinsTheBulletAbove() {
        val (a, b) = mk("hello ", "world")
        b.url = "https://w.example"
        mk("kid", parent = b)
        Store.shareTarget = b
        assertTrue(Store.backspaceAtStart(b))
        assertFalse(Store.isAlive(b))
        assertEquals("hello world", a.plain)
        assertEquals(a.id to 6, cursor()) // where the two met
        assertEquals("https://w.example", a.url) // the URL and bullets come along
        assertEquals("kid", names(a))
        assertSame(a, Store.shareTarget)
        // both with a URL: nothing happens, so neither is lost
        val (c) = mk("c")
        c.url = "https://c.example"
        assertFalse(Store.backspaceAtStart(c))
        assertTrue(Store.isAlive(c))
        // an empty bullet just goes
        val (empty) = mk("")
        assertTrue(Store.backspaceAtStart(empty))
        assertFalse(Store.isAlive(empty))
        assertEquals("c", c.plain)
        assertEquals(c.id to 1, cursor())
        // first in its list, or on Home: nothing above
        val (first) = mk("x", parent = a)
        Store.reorder(first, 0)
        assertFalse(Store.backspaceAtStart(first))
        Store.reorder(c, 0)
        assertFalse(Store.backspaceAtStart(c))
    }

    @Test
    fun aDraggedGroupLandsTogether() {
        val (_, two, _, _, five) = mk("1", "2", "3", "4", "5")
        Store.placeTogether(listOf(five, two), 0) // apart, and handed over in any order
        assertEquals("2,5,1,3,4", names(root))
        Store.placeTogether(listOf(two, five), 3)
        assertEquals("1,3,4,2,5", names(root))
    }

    @Test
    fun textRoundTrip() {
        val (g, links) = mk("Groceries", "Links")
        val (eggs, _) = mk("Eggs", "Milk\nwhole", parent = g)
        Store.toggleDone(eggs)
        Store.create(links, 0, "Twig", "https://github.com/84436/twig")
        Store.create(links, 1, "", "https://example.com")
        val text = TextFormat.export(root)
        assertEquals(
            "- Groceries\n\t- ~~Eggs~~\n\t- Milk whole\n- Links\n\t- [Twig](https://github.com/84436/twig)\n\t- <https://example.com>\n",
            text,
        )
        Store.replaceAll(TextFormat.parse(text))
        assertEquals(text, TextFormat.export(Store.root))
    }

    @Test
    fun trickyRoundTrips() {
        Store.create(root, 0, "x", "https://x.com") // a link titled "x" is not a task
        Store.create(root, 1, "", "mailto:a@b.c") // URL only, not http
        Store.create(root, 2, "", "https://en.wikipedia.org/wiki/Foo_(bar).") // trailing punctuation
        Store.create(root, 3, "one\r\ntwo") // a line break stays one bullet
        val text = TextFormat.export(root)
        Store.replaceAll(TextFormat.parse(text))
        assertEquals(text, TextFormat.export(root))
        val r = root.children
        assertEquals(listOf("x", "", "", "one two"), r.map { it.plain })
        assertEquals("mailto:a@b.c", r[1].url)
        assertEquals("https://en.wikipedia.org/wiki/Foo_(bar).", r[2].url)
        assertFalse(r[0].done)
    }

    @Test
    fun lenientParsing() {
        val items = TextFormat.parse(
            listOf(
                "* a", "  + b", "", "    1. c", "      - too deep", "    - [x] task done", "- [ ] task open",
                "no marker", "\t- tabbed", "- [Title](https://x.com/a)", "- ~~https://y.com~~",
            ).joinToString("\n")
        )
        assertEquals(
            listOf(
                "1 a", "2 b", "2 c", "2 too deep", "2 task done ✓", "1 task open", "1 no marker", "2 tabbed",
                "1 Title https://x.com/a", "1  https://y.com ✓",
            ),
            items.map { listOfNotNull("${it.depth} ${it.text}", it.url).joinToString(" ") + if (it.done) " ✓" else "" },
        )
    }

    @Test
    fun replaceAllSwapsEverything() {
        val (old) = mk("old")
        Store.zoom = old
        Store.replaceAll(TextFormat.parse("- new\n  - kid"))
        assertSame(root, Store.zoom)
        assertFalse(Store.isAlive(old))
        assertEquals("new", names(root))
        Store.flushBlocking()
        Store.init(ApplicationProvider.getApplicationContext())
        Store.awaitLoaded()
        assertEquals("new", names(Store.root))
        assertEquals("kid", names(Store.root.children[0]))
    }

    @Test
    fun shareTarget() {
        val (inbox) = mk("Inbox")
        assertNull(Store.shareTarget)
        Store.shareTarget = inbox
        assertSame(inbox, Store.shareTarget)
        val n = Store.addShared(inbox, "A page", "https://example.com/a")
        assertSame(inbox, n.parent)
        Store.delete(listOf(inbox))
        assertNull(Store.shareTarget) // gone: back to asking
        Store.notice!!.undo()
        assertNull(Store.shareTarget) // and it stays that way: its id could come back as another bullet
        // a replace-all keeps sending shares to the list with the same name
        Store.shareTarget = inbox
        Store.replaceAll(TextFormat.parse("- Other\n- Inbox"))
        assertEquals("Inbox", Store.label(Store.shareTarget!!))
        Store.replaceAll(TextFormat.parse("- Other"))
        assertNull(Store.shareTarget)
        // a bullet on the second level can't take more
        val (a) = mk("a")
        val (b) = mk("b", parent = a)
        assertSame(root, Store.addShared(b, "x", null).parent)
        Store.shareTarget = root // Home counts too
        assertSame(root, Store.shareTarget)
        Store.replaceAll(TextFormat.parse("- Home\n- Other")) // and survives a replace-all, even with a bullet called Home
        assertSame(root, Store.shareTarget)
    }

    @Test
    fun searchRanksAndKeepsOrder() {
        val (a) = mk("Pasta night")
        mk("fresh pasta", "nothing", parent = a)
        Store.create(root, 1, "Recipe", "https://example.com/pasta")
        assertEquals(listOf("Pasta night", "fresh pasta", "Recipe"), Store.search("pasta").map { it.plain })
        assertEquals(listOf("fresh pasta"), Store.search("pasta fre").map { it.plain })
    }

    @Test
    fun seedsOnce() {
        Store.ensureSeeded()
        val welcome = root.children.first()
        assertEquals("Welcome to Twig", welcome.plain)
        assertTrue(welcome.children.size > 3)
        assertTrue(root.children[1].children[0].done)
        val n = Store.size
        Store.ensureSeeded()
        assertEquals(n, Store.size)
    }
}
