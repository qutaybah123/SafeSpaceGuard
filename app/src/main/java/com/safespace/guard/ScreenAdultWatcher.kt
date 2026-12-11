package com.safespace.guard

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.widget.Toast
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Reads the SCREEN (not the page text). While a browser is in front, it takes a screenshot
 * about every 1.5 seconds and checks it with NudeNet. If exposed body parts are found it:
 *   1. adds the site's domain to the auto blocklist (when the address bar can be read),
 *   2. sends the user to the home screen,
 *   3. rebuilds the VPN tunnel so the site cannot be reopened from cache.
 *
 * Screenshots stay in memory and are discarded right after scoring. Needs Android 11+ (API 30)
 * and android:canTakeScreenshot="true" in the accessibility service config.
 */
class ScreenAdultWatcher(private val service: AccessibilityService) {

    companion object {
        private const val TAG = "Guard"

        /** Time between screenshots. Android allows about one per second at most. */
        private const val SCAN_INTERVAL_MS = 1500L

        /** An exposed body part with this score or higher blocks immediately. */
        private const val BLOCK_NOW = 0.60f

        /** A score in this range is "suspicious"; it must repeat on a second scan to block. */
        private const val SUSPECT = 0.35f
        private const val CONFIRM_SCANS = 2

        /** This many separate detections in one screenshot also block immediately. */
        private const val MANY_DETECTIONS = 3

        /** Pause after a block so we do not fire twice. */
        private const val COOLDOWN_MS = 5000L

        /** If a screenshot never comes back after this long, start scanning again. */
        private const val STUCK_MS = 8000L

        /**
         * Apps other than browsers that are scanned too: chat, social, gallery and video apps.
         * No domain can be read there, so the user is only sent home.
         * Remove a line to stop scanning that app; empty the set to scan browsers only.
         */
        private val ALSO_SCAN = setOf(
            "com.whatsapp", "com.whatsapp.w4b",                      // WhatsApp
            "org.telegram.messenger", "org.thunderdog.challegram",   // Telegram
            "com.sec.android.gallery3d",                             // Samsung Gallery
            "com.google.android.apps.photos",                        // Google Photos
            "com.sec.android.app.myfiles",                           // Samsung My Files (thumbnails)
            "com.samsung.android.video",                             // Samsung Video
            "com.mxtech.videoplayer.ad", "com.mxtech.videoplayer.pro", // MX Player
            "org.videolan.vlc",                                      // VLC
            "com.instagram.android", "com.facebook.katana", "com.facebook.orca",
            "com.snapchat.android", "com.twitter.android", "com.reddit.frontpage",
            "com.zhiliaoapp.musically", "com.ss.android.ugc.trill"   // TikTok
        )

        /**
         * true = scan EVERY app except the ones below (uses more battery, and also looks at
         * apps such as banking or games). false = scan only browsers and the list above.
         */
        private const val SCAN_ALL_APPS = false

        private val NEVER_SCAN = setOf(
            "com.android.systemui", "com.android.settings", "com.android.vending",
            "com.google.android.dialer", "com.samsung.android.dialer",
            "com.google.android.inputmethod.latin", "com.samsung.android.honeyboard"
        )
    }

    private fun isWatched(pkg: String): Boolean {
        if (BrowserInfo.isBrowser(pkg) || pkg in ALSO_SCAN) return true
        if (!SCAN_ALL_APPS) return false
        return pkg !in NEVER_SCAN && !pkg.contains("launcher") && !pkg.contains("systemui") &&
                !pkg.contains("inputmethod") && !pkg.contains("keyboard")
    }

    private val main = Handler(Looper.getMainLooper())
    private var worker: ExecutorService? = null
    private val power = service.getSystemService(Context.POWER_SERVICE) as PowerManager

    @Volatile
    private var detector: NudeNetDetector? = null

    /** Why the model could not be loaded, repeated in the skip message so it is easy to find. */
    @Volatile
    private var loadError = "still loading"

    @Volatile
    private var running = false

    @Volatile
    private var inFlight = false
    private var inFlightSince = 0L

    private var hits = 0
    private var cooldownUntil = 0L
    private var lastSkip = ""
    private var lastSkipAt = 0L

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                scanOnce()
            } catch (e: Throwable) {
                inFlight = false
                Log.d(TAG, "scan error: ${e.javaClass.simpleName}: ${e.message}")
            }
            main.postDelayed(this, SCAN_INTERVAL_MS)
        }
    }

    fun start() {
        if (running) return
        running = true
        val w = Executors.newSingleThreadExecutor()
        worker = w
        w.execute { // load the model once, in the background
            try {
                detector = NudeNetDetector(service)
                Log.d(TAG, "NudeNet model loaded")
            } catch (e: Throwable) {
                loadError = "${e.javaClass.simpleName}: ${e.message}"
                Log.d(TAG, "NudeNet model NOT loaded: $loadError")
            }
        }
        main.postDelayed(tick, SCAN_INTERVAL_MS)
    }

    fun stop() {
        running = false
        main.removeCallbacks(tick)
        worker?.shutdown()
        worker = null
    }

    /** Logs why a scan did not run (only when the reason changes, or every 15 s). */
    private fun skip(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (reason != lastSkip || now - lastSkipAt > 15_000) {
            Log.d(TAG, "scan skipped: $reason")
            lastSkip = reason
            lastSkipAt = now
        }
    }

    private fun errorName(code: Int) = when (code) {
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERNAL_ERROR -> "INTERNAL_ERROR"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
            "NO_ACCESSIBILITY_ACCESS (turn the accessibility service OFF and ON again)"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "INTERVAL_TIME_SHORT"
        AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY -> "INVALID_DISPLAY"
        else -> "other (secure window such as Incognito, or newer Android error)"
    }

    // ---------- scanning ----------

    private fun scanOnce() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) { // screenshots need Android 11+
            skip("Android is older than 11 (API ${Build.VERSION.SDK_INT})")
            return
        }
        if (!power.isInteractive) {
            hits = 0
            return
        }
        if (!FilterVpnService.isRunning) {
            skip("protection is OFF (VPN is not running)")
            return
        }
        if (inFlight && SystemClock.elapsedRealtime() - inFlightSince > STUCK_MS) {
            Log.d(TAG, "screenshot never came back, scanning again")
            inFlight = false
        }
        if (inFlight || SystemClock.elapsedRealtime() < cooldownUntil) return
        if (detector == null) {
            skip("NudeNet model is not loaded -> $loadError")
            return
        }

        val root = service.rootInActiveWindow
        if (root == null) {
            skip("no active window readable")
            return
        }
        val pkg = root.packageName?.toString() ?: return
        if (pkg == service.packageName) return

        val isBrowser = BrowserInfo.isBrowser(pkg)
        if (!isWatched(pkg)) {
            hits = 0
            skip("app $pkg is not watched")
            return
        }
        if (isBrowser) {
            val host = BrowserInfo.readHost(root, pkg)
            if (host != null && BrowserInfo.isNeverBlock(host)) { // search engines, social, news ...
                hits = 0
                skip("never-block site $host")
                return
            }
            skip("scanning $pkg host=$host")
        }

        val w = worker ?: return
        inFlight = true
        inFlightSince = SystemClock.elapsedRealtime()
        try {
            service.takeScreenshot(Display.DEFAULT_DISPLAY, w,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                        try {
                            checkScreenshot(result, pkg)
                        } catch (e: Throwable) {
                            Log.d(TAG, "check error: ${e.javaClass.simpleName}: ${e.message}")
                        } finally {
                            inFlight = false
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        // Secure windows (for example Incognito tabs) cannot be captured.
                        Log.d(TAG, "screenshot failed, code=$errorCode ${errorName(errorCode)} pkg=$pkg")
                        inFlight = false
                    }
                })
        } catch (e: Throwable) {
            inFlight = false
            Log.d(TAG, "takeScreenshot error: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Runs on the worker thread. */
    private fun checkScreenshot(result: AccessibilityService.ScreenshotResult, pkg: String) {
        val buffer = result.hardwareBuffer
        val hw = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
        val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
        hw?.recycle()
        buffer.close()
        if (soft == null) return

        val verdict = detector?.analyze(soft)
        soft.recycle()
        if (verdict == null) return

        // names and numbers only, never image data
        Log.d(
            TAG,
            "screen pkg=$pkg best=${"%.2f".format(verdict.best)} count=${verdict.count} [${verdict.detail}]"
        )
        main.post { onVerdict(verdict, pkg) }
    }

    /** Runs on the main thread. */
    private fun onVerdict(v: NudeNetDetector.Verdict, pkg: String) {
        when {
            v.best >= BLOCK_NOW || v.count >= MANY_DETECTIONS -> {
                hits = 0
                blockNow(pkg, v)
            }
            v.best >= SUSPECT -> {
                hits++
                if (hits >= CONFIRM_SCANS) {
                    hits = 0
                    blockNow(pkg, v)
                }
            }
            else -> hits = 0
        }
    }

    private fun blockNow(pkg: String, v: NudeNetDetector.Verdict) {
        cooldownUntil = SystemClock.elapsedRealtime() + COOLDOWN_MS

        var learned: String? = null
        if (BrowserInfo.isBrowser(pkg)) {
            val root = service.rootInActiveWindow
            val host = if (root != null) BrowserInfo.readHost(root, pkg) else null
            if (host != null && !BrowserInfo.isNeverBlock(host)) {
                DynamicBlocklist.add(service, host, "nudenet-score=${"%.2f".format(v.best)}")
                try {
                    Store.recordBlocked(service, host)
                } catch (e: Exception) {
                    // counter is optional
                }
                learned = host
            }
        }
        Log.d(TAG, "Adult content blocked pkg=$pkg best=${"%.2f".format(v.best)} domain=$learned")

        service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        val message = if (learned != null) {
            "This site can't be reached: $learned is blocked by SafeSpace Guard"
        } else {
            "Adult content detected. Blocked by SafeSpace Guard"
        }
        Toast.makeText(service, message, Toast.LENGTH_LONG).show()

        // Rebuild the tunnel: Android drops DNS caches and open connections for the site.
        if (learned != null) FilterVpnService.reload()
    }
}
