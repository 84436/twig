package app.twig

import app.twig.data.Favicons
import org.junit.rules.ExternalResource
import java.io.IOException

/** Keeps link icons off the network in UI tests. A rule that runs before the activity starts. */
class Offline : ExternalResource() {
    override fun before() {
        Favicons.get = { _, _ -> throw IOException("offline") }
    }
}
