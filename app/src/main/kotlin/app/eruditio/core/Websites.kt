package app.eruditio.core

/**
 * Website targets: the pure half of website interception. Which hostnames a
 * user-chosen domain covers, and how a DNS query is read. No Android types, so
 * it is testable on the JVM. Interception of a website, like an app, is a
 * pause with an always-available Continue — never a block.
 */
object Websites {

    /**
     * Reduce what a user typed ("https://www.Reddit.com/r/all", "reddit.com:443")
     * to a bare registrable-style host ("reddit.com"). Null when nothing usable
     * remains. A leading "www." is dropped because a domain covers its subdomains.
     */
    fun normalize(input: String): String? {
        var s = input.trim().lowercase()
        s = s.substringAfter("://")
        s = s.substringBefore('/').substringBefore('?').substringBefore('#')
        s = s.substringAfter('@').substringBefore(':')
        s = s.trim('.').removePrefix("www.")
        if (s.isEmpty() || '.' !in s || s.length > 253) return null
        val labels = s.split('.')
        val ok = labels.all { l ->
            l.isNotEmpty() && l.length <= 63 && !l.startsWith('-') && !l.endsWith('-') &&
                l.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
        }
        return if (ok) s else null
    }

    /** True when [host] is [domain] or one of its subdomains. */
    fun covers(domain: String, host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        return h == domain || h.endsWith(".$domain")
    }

    /** The chosen domain that covers [host], if any. */
    fun match(domains: Collection<String>, host: String): String? =
        domains.firstOrNull { covers(it, host) }

    /**
     * The first question's name in a raw DNS message (RFC 1035), or null when
     * the message is not a plain standard query. Compression pointers do not
     * occur in a question section; any appearance means malformed, so null.
     */
    fun queryName(dns: ByteArray, length: Int = dns.size): String? {
        if (length < 13) return null
        val flags = ((dns[2].toInt() and 0xff) shl 8) or (dns[3].toInt() and 0xff)
        val isQuery = flags and 0x8000 == 0
        val opcode = (flags shr 11) and 0xf
        val qdCount = ((dns[4].toInt() and 0xff) shl 8) or (dns[5].toInt() and 0xff)
        if (!isQuery || opcode != 0 || qdCount < 1) return null
        val sb = StringBuilder()
        var i = 12
        while (true) {
            if (i >= length) return null
            val len = dns[i].toInt() and 0xff
            if (len == 0) break
            if (len and 0xc0 != 0 || i + 1 + len > length) return null
            if (sb.isNotEmpty()) sb.append('.')
            for (j in 1..len) sb.append((dns[i + j].toInt() and 0xff).toChar())
            i += 1 + len
        }
        return if (sb.isEmpty()) null else sb.toString().lowercase()
    }
}
