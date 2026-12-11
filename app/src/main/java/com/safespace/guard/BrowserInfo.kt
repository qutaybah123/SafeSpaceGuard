package com.safespace.guard

import android.view.accessibility.AccessibilityNodeInfo

/** Helpers for browsers: which apps are browsers, reading the domain from the address bar. */
object BrowserInfo {

    /** Browser package -> id of its address bar. Others are tried as "<package>:id/url_bar". */
    private val BROWSER_URL_IDS = mapOf(
        "com.android.chrome" to "com.android.chrome:id/url_bar",
        "com.sec.android.app.sbrowser" to "com.sec.android.app.sbrowser:id/location_bar_edit_text",
        "org.mozilla.firefox" to "org.mozilla.firefox:id/mozac_browser_toolbar_url_view",
        "org.mozilla.fenix" to "org.mozilla.fenix:id/mozac_browser_toolbar_url_view",
        "com.microsoft.emmx" to "com.microsoft.emmx:id/url_bar",
        "com.brave.browser" to "com.brave.browser:id/url_bar",
        "com.opera.browser" to "com.opera.browser:id/url_field",
        "com.kiwibrowser.browser" to "com.kiwibrowser.browser:id/url_bar"
    )

    private val EXTRA_BROWSERS = setOf(
        "com.transsion.phoenix", "com.vivaldi.browser", "com.duckduckgo.mobile.android",
        "com.opera.mini.native", "com.UCMobile.intl", "mark.via.gp", "com.mi.globalbrowser",
        "com.android.browser", "org.mozilla.firefox_beta", "com.google.android.apps.chrome"
    )

    fun isBrowser(pkg: String) = pkg in BROWSER_URL_IDS || pkg in EXTRA_BROWSERS

    /** Never auto-blocked: search engines, social apps, reference and news sites. */
    private val NEVER_BLOCK = listOf(
        "google.com", "bing.com", "duckduckgo.com", "yahoo.com", "yandex.com", "ecosia.org",
        "youtube.com", "youtu.be", "wikipedia.org", "wikimedia.org",
        "tiktok.com", "facebook.com", "instagram.com", "x.com", "twitter.com", "reddit.com",
        "whatsapp.com", "telegram.org", "t.me", "snapchat.com", "pinterest.com", "linkedin.com",
        "github.com", "github.io", "githubusercontent.com", "blogspot.com", "wordpress.com",
        "medium.com", "stackoverflow.com", "quora.com",
        "who.int", "nih.gov", "bbc.com", "bbc.co.uk", "cnn.com", "nytimes.com",
        "theguardian.com", "healthline.com", "webmd.com", "mayoclinic.org"
    )
    private val NEVER_BLOCK_SUFFIXES = listOf(".gov", ".edu", ".mil", ".go.tz", ".ac.tz", ".sch.tz")

    fun isNeverBlock(host: String): Boolean =
        NEVER_BLOCK.any { host == it || host.endsWith(".$it") } ||
                NEVER_BLOCK_SUFFIXES.any { host.endsWith(it) } ||
                host.startsWith("google.") || host.contains(".google.")

    private val HOST_REGEX = Regex(
        "^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$"
    )

    /** "https://www.example.com/path?x=1" or "example.com" -> "example.com", else null. */
    fun hostFrom(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        var s = raw.trim().lowercase()
        s = s.removePrefix("https://").removePrefix("http://")
        s = s.substringBefore('/').substringBefore('?').substringBefore('#').substringBefore(':')
        s = s.removePrefix("www.").removePrefix("m.")
        if (!HOST_REGEX.matches(s)) return null
        val tld = s.substringAfterLast('.')
        if (tld.length < 2 || !tld[0].isLetter()) return null // also rejects IP addresses
        return s
    }

    /** Domain shown in the browser's address bar, or null if it cannot be read. */
    fun readHost(root: AccessibilityNodeInfo, pkg: String): String? {
        val ids = listOfNotNull(BROWSER_URL_IDS[pkg], "$pkg:id/url_bar").distinct()
        for (id in ids) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id) ?: continue
            for (n in nodes) {
                hostFrom(n.text?.toString())?.let { return it }
            }
        }
        return findUrlEditText(root, 0) // fallback for browsers with unknown ids
    }

    private fun findUrlEditText(node: AccessibilityNodeInfo, depth: Int): String? {
        if (depth > 12) return null
        if (node.className?.toString() == "android.widget.EditText") {
            hostFrom(node.text?.toString())?.let { return it }
        }
        for (i in 0 until node.childCount) {
            val c = node.getChild(i) ?: continue
            findUrlEditText(c, depth + 1)?.let { return it }
        }
        return null
    }
}
