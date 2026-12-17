package app.eruditio

import app.eruditio.core.Websites
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebsitesTest {

    @Test
    fun `normalize strips scheme, www, path, port and case`() {
        assertEquals("reddit.com", Websites.normalize("https://www.Reddit.com/r/all?x=1"))
        assertEquals("news.ycombinator.com", Websites.normalize("  news.ycombinator.com:443/ "))
        assertEquals("x.com", Websites.normalize("x.com"))
    }

    @Test
    fun `normalize rejects things that are not hostnames`() {
        assertNull(Websites.normalize(""))
        assertNull(Websites.normalize("localhost"))
        assertNull(Websites.normalize("bad domain.com"))
        assertNull(Websites.normalize("-bad.com"))
        assertNull(Websites.normalize("a..com"))
    }

    @Test
    fun `a domain covers itself and subdomains but not lookalikes`() {
        assertTrue(Websites.covers("reddit.com", "reddit.com"))
        assertTrue(Websites.covers("reddit.com", "old.reddit.com."))
        assertTrue(Websites.covers("reddit.com", "WWW.Reddit.com"))
        assertFalse(Websites.covers("reddit.com", "notreddit.com"))
        assertFalse(Websites.covers("reddit.com", "reddit.com.evil.org"))
    }

    @Test
    fun `match returns the covering domain`() {
        assertEquals("x.com", Websites.match(listOf("reddit.com", "x.com"), "api.x.com"))
        assertNull(Websites.match(listOf("reddit.com"), "example.org"))
    }

    private fun query(name: String, flags: Int = 0x0100): ByteArray {
        val out = mutableListOf<Byte>()
        out += listOf(0x12, 0x34, flags shr 8, flags and 0xff, 0, 1, 0, 0, 0, 0, 0, 0).map { it.toByte() }
        name.split('.').forEach { l -> out += l.length.toByte(); out += l.toByteArray().toList() }
        out += listOf(0, 0, 1, 0, 1).map { it.toByte() }
        return out.toByteArray()
    }

    @Test
    fun `queryName reads the question name`() {
        assertEquals("www.reddit.com", Websites.queryName(query("WWW.reddit.com")))
    }

    @Test
    fun `queryName ignores responses and malformed messages`() {
        assertNull(Websites.queryName(query("a.com", flags = 0x8180)))
        assertNull(Websites.queryName(ByteArray(5)))
        val truncated = query("reddit.com").copyOf(16)
        assertNull(Websites.queryName(truncated))
    }
}
