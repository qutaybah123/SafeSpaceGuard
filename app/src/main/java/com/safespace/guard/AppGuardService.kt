package com.safespace.guard

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast

class AppGuardService : AccessibilityService() {

    private var lastBlockTime = 0L
    private var lastScanTime = 0L

    // Takes screenshots while a browser is open and blocks adult content (reads the SCREEN, not text)
    private val screenWatcher by lazy { ScreenAdultWatcher(this) }

    companion object {
        private const val TAG = "Guard"
        private const val COOLDOWN_MS = 1000L
        private const val CONTENT_THROTTLE_MS = 80L
        private const val APP_NAME = "safespace guard"
        private const val APP_PKG = "com.safespace.guard"

        private val APP_INFO_ACTIONS = listOf(
            "force stop", "uninstall", "clear data", "clear cache",
            "clear storage", "manage storage"
        )
        private val ACCESSIBILITY_MARKERS = listOf(
            "accessibility",
            "installed apps",
            "installed services",
            "downloaded apps",
            "downloaded services",
            "use safespace guard",
            "full control of this device",
            "stop safespace guard",
            "safespace guard shortcut"
        )
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val packageName = event.packageName?.toString() ?: return
        if (packageName == applicationContext.packageName) return
        if (System.currentTimeMillis() - lastBlockTime < COOLDOWN_MS) return

        // The ONLY thing that pauses the guard: parent entered the PIN (30 seconds).
        if (GuardUnlock.isOpen()) return

        // 1. Other VPN apps (only matters while protection is switched on)
        val isVpnApp = packageName.contains("vpn", true) ||
                packageName.contains("proxy", true) ||
                packageName.contains("tunnel", true)
        if (isVpnApp) {
            if (Store.isProtectionEnabled(this)) blockAction()
            return
        }

        val type = event.eventType
        val isWindowEvent = type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        val isClickEvent = type == AccessibilityEvent.TYPE_VIEW_CLICKED ||
                type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED

        // Browsers are handled by ScreenAdultWatcher's scan loop, not by the rules below
        if (BrowserInfo.isBrowser(packageName)) return

        val isSettings = packageName.contains("settings", true)
        val isInstaller = packageName.contains("installer", true) ||
                packageName.contains("vending", true) ||
                packageName.contains("permissioncontroller", true)
        val isSystemish = packageName.contains("launcher", true) ||
                packageName.contains("home", true) ||
                packageName.contains("quickstep", true) ||
                packageName.contains("systemui", true) ||
                packageName.contains("lool", true) ||
                packageName.contains("devicecare", true) ||
                packageName.contains("samsung", true) ||
                packageName.contains(".sec.", true)

        // 2. Launcher / Recents / system UI / device care
        if (isSystemish) {
            if (isClickEvent) {
                val text = eventText(event)
                if (text.contains("active in background") ||
                    text.contains("background activity")
                ) {
                    blockAction()
                    return
                }
                // Long-press: block ONLY when the pressed icon itself is our app
                if (type == AccessibilityEvent.TYPE_VIEW_LONG_CLICKED) {
                    val label = pressedLabel(event)
                    val ours = label.length < 80 && label.contains(APP_NAME)
                    Log.d(TAG, "LONG-CLICK pkg=$packageName ours=$ours label=[$label]")
                    if (ours) {
                        blockAction()
                        return
                    }
                }
            }

            if (isWindowEvent && shouldScan(type)) {
                for (root in windowRoots()) {
                    if (backgroundDialog(root)) {
                        blockAction()
                        return
                    }
                }
            }
            return
        }

        // 3. Uninstall dialogs from package installer / Play Store
        if (isInstaller) {
            if (isWindowEvent && shouldScan(type)) {
                val root = rootInActiveWindow ?: return
                if (hasText(root, APP_NAME) && hasText(root, "uninstall")) {
                    blockAction()
                }
            }
            return
        }

        // 4. Settings
        if (isSettings) {
            if (!isWindowEvent || !shouldScan(type)) return
            val root = rootInActiveWindow ?: return

            if (isAppInfoPage(root) ||
                isAccessibilityPageForOurApp(root) ||
                isRestrictedSettingsScreen(root)
            ) {
                blockAction()
            }
        }
    }

    /**
     * New screen opened (STATE_CHANGED) -> always scan immediately.
     * Constant content updates -> tiny throttle so we don't scan 100x a second.
     */
    private fun shouldScan(type: Int): Boolean {
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return true
        val now = System.currentTimeMillis()
        if (now - lastScanTime < CONTENT_THROTTLE_MS) return false
        lastScanTime = now
        return true
    }

    // ---------- fast text helpers ----------

    private fun hasText(root: AccessibilityNodeInfo, text: String): Boolean =
        !root.findAccessibilityNodeInfosByText(text).isNullOrEmpty()

    private fun hasExactText(root: AccessibilityNodeInfo, text: String): Boolean {
        val nodes = root.findAccessibilityNodeInfosByText(text) ?: return false
        return nodes.any {
            it.text?.toString()?.trim().equals(text, ignoreCase = true) ||
                    it.contentDescription?.toString()?.trim().equals(text, ignoreCase = true)
        }
    }

    // ---------- detectors ----------

    private fun backgroundDialog(root: AccessibilityNodeInfo): Boolean {
        val isDialog = hasText(root, "check background activity") ||
                hasText(root, "active while running in the background")
        return isDialog && (hasText(root, APP_NAME) || hasText(root, APP_PKG))
    }

    /**
     * Text of the pressed item ONLY: its own text/description and its direct
     * children. Never the parent, because a grid parent can hold every app label.
     */
    private fun pressedLabel(event: AccessibilityEvent): String {
        val sb = StringBuilder()
        val src = event.source
        if (src != null) {
            src.text?.let { sb.append(it).append(' ') }
            src.contentDescription?.let { sb.append(it).append(' ') }
            for (i in 0 until src.childCount) {
                val c = src.getChild(i) ?: continue
                c.text?.let { sb.append(it).append(' ') }
                c.contentDescription?.let { sb.append(it).append(' ') }
            }
        } else {
            val t = event.text
            if (t != null && t.size <= 2) t.forEach { sb.append(it).append(' ') }
            event.contentDescription?.let { sb.append(it).append(' ') }
        }
        return sb.toString().trim().lowercase()
    }

    private fun isAppInfoPage(root: AccessibilityNodeInfo): Boolean {
        if (!hasText(root, APP_NAME)) return false
        return APP_INFO_ACTIONS.any { hasExactText(root, it) }
    }

    private fun isAccessibilityPageForOurApp(root: AccessibilityNodeInfo): Boolean {
        if (!hasText(root, APP_NAME) && !hasText(root, APP_PKG)) return false

        // The service's own page (opened from the "seeing your screen" notification)
        // shows our accessibility_description text, so match on that.
        val description = getString(R.string.accessibility_description)
        if (description.isNotBlank() && hasText(root, description)) return true

        return ACCESSIBILITY_MARKERS.any { hasText(root, it) }
    }

    private fun isRestrictedSettingsScreen(root: AccessibilityNodeInfo): Boolean {
        if (!hasText(root, APP_NAME) && !hasText(root, APP_PKG)) return false

        val general = hasText(root, "network & internet") ||
                hasText(root, "connected devices") ||
                hasText(root, "about phone")
        if (general &&
            !hasText(root, "installed services") &&
            !hasText(root, "downloaded apps")
        ) {
            return false
        }

        return hasText(root, "vpn") ||
                hasText(root, "virtual private network") ||
                hasText(root, "active in background") ||
                hasText(root, "background activity")
    }

    // ---------- helpers ----------

    private fun eventText(event: AccessibilityEvent): String {
        val sb = StringBuilder()
        event.text?.forEach { sb.append(it).append(' ') }
        event.contentDescription?.let { sb.append(it).append(' ') }
        val src = event.source
        if (src != null) {
            src.text?.let { sb.append(it).append(' ') }
            src.contentDescription?.let { sb.append(it).append(' ') }
            for (i in 0 until src.childCount) {
                val c = src.getChild(i) ?: continue
                c.text?.let { sb.append(it).append(' ') }
                c.contentDescription?.let { sb.append(it).append(' ') }
            }
            val p = src.parent
            if (p != null) {
                p.text?.let { sb.append(it).append(' ') }
                p.contentDescription?.let { sb.append(it).append(' ') }
            }
        }
        return sb.toString().lowercase()
    }

    private fun windowRoots(): List<AccessibilityNodeInfo> {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        try {
            windows?.forEach { w ->
                val r = w.root ?: return@forEach
                if (r.packageName?.toString() != applicationContext.packageName) {
                    roots.add(r)
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "windows scan failed: ${e.message}")
        }
        if (roots.isEmpty()) {
            rootInActiveWindow?.let { roots.add(it) }
        }
        return roots
    }

    private fun blockAction() {
        lastBlockTime = System.currentTimeMillis()

        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        performGlobalAction(GLOBAL_ACTION_HOME)
        startActivity(intent)

        Toast.makeText(
            applicationContext,
            "Action blocked: SafeSpace Guard is protected by Parent PIN",
            Toast.LENGTH_SHORT
        ).show()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        screenWatcher.start()
    }

    override fun onDestroy() {
        screenWatcher.stop()
        super.onDestroy()
    }

    override fun onInterrupt() {}
}
