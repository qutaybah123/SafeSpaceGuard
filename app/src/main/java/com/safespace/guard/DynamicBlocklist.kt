package com.safespace.guard

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Sites learned at runtime (adult pages found by AdultSiteWatcher).
 *
 * The bundled blocklist.txt lives in the app's assets, which are read-only,
 * so new domains are saved in the app's private storage (auto_blocklist.txt)
 * and checked in addition to blocklist.txt.
 *
 * File format: one domain per line, optional comment after '#':
 *     dogstyle.online  # 2026-12-04 21:10 score=24
 */
object DynamicBlocklist {

    private const val FILE_NAME = "auto_blocklist.txt"
    private val domains: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var loaded = false

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        val f = File(context.filesDir, FILE_NAME)
        if (f.exists()) {
            f.readLines().forEach { line ->
                val d = line.substringBefore('#').trim().lowercase()
                if (d.isNotEmpty()) domains.add(d)
            }
        }
        loaded = true
    }

    /** True for the domain itself and for any of its subdomains. */
    fun isBlocked(name: String): Boolean {
        if (domains.isEmpty()) return false
        var n = name.lowercase().trimEnd('.')
        while (true) {
            if (n in domains) return true
            val dot = n.indexOf('.')
            if (dot < 0) return false
            n = n.substring(dot + 1)
        }
    }

    /** Returns true if the domain was new. Takes effect immediately for DNS lookups. */
    @Synchronized
    fun add(context: Context, domain: String, note: String = ""): Boolean {
        init(context)
        val d = domain.trim().lowercase()
        if (d.isEmpty() || !domains.add(d)) return false
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
        File(context.filesDir, FILE_NAME).appendText("$d  # $stamp $note\n")
        return true
    }

    /** For a parent "undo" screen: remove a wrongly blocked domain. */
    @Synchronized
    fun remove(context: Context, domain: String): Boolean {
        init(context)
        val d = domain.trim().lowercase()
        val removed = domains.remove(d)
        val f = File(context.filesDir, FILE_NAME)
        if (f.exists()) {
            val kept = f.readLines().filterNot { it.substringBefore('#').trim().lowercase() == d }
            f.writeText(if (kept.isEmpty()) "" else kept.joinToString("\n") + "\n")
        }
        return removed
    }

    fun all(): List<String> = domains.sorted()
}
