package lt.ekdev.learnunlock.blocker

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import kotlinx.coroutines.launch
import kotlinx.datetime.Clock
import lt.ekdev.learnunlock.AppGraph
import lt.ekdev.learnunlock.domain.blocker.BlockList
import lt.ekdev.learnunlock.domain.blocker.Decision
import lt.ekdev.learnunlock.domain.blocker.formatMinutes
import lt.ekdev.learnunlock.text.Strings

private const val TICK_MS = 1_000L
private const val BROWSER_SCAN_MS = 1_000L
private const val BLOCK_SCREEN_GAP_MS = 2_000L
private const val WARN_AT_MS = 60_000L

/**
 * Watches which app is in front (port of Laivavedys's `BlockerService`, ADR-0001, design §9).
 * Decisions come from [BlockList.decide] and the [GateController]; this class only measures
 * foreground time, reads the window and closes blocked apps.
 *
 * It reads only: the package and window class name of window events (the class name only to
 * tell an activity switch from a dialog), the default keyboard's package, the package of the
 * active window and of the other windows on screen (to follow a blocked app left in picture
 * in picture), and the text of the Chrome and Samsung Internet address bars, which is
 * passed to [BlockList.siteOf] and dropped. Nothing read is stored, logged or sent (FR-09).
 */
class BlockerService : AccessibilityService() {

    /** [key] is the package, or `web:<browser>:<label>`; never a URL. */
    private data class Target(val key: String, val label: String, val pkg: String)

    private val handler = Handler(Looper.getMainLooper())
    private var current: Target? = null
    private var lastTick = 0L
    private var warned = false
    private var lastBlockScreen = 0L
    private var lastBrowserScan = 0L
    private var keyboardPackage: String? = null

    /**
     * Last verdict per browser and its window id; the address bar is hidden in full-screen
     * video, so the verdict of the same window is kept until its address bar is read again.
     */
    private val browserVerdict = mutableMapOf<String, Pair<Int, Target?>>()

    private var cachedGate: GateController? = null
    private val gate: GateController
        get() = cachedGate ?: AppGraph.get(applicationContext).gate.also { cachedGate = it }

    private val tick = object : Runnable {
        override fun run() {
            val target = current ?: return
            // Fallback for a missed window event: another app is in front.
            val front = rootInActiveWindow?.packageName?.toString()
            if (front != null && front != target.pkg && !isOverlay(front) && target.pkg !in visiblePackages()) {
                leave()
                return
            }
            account()
            when (decision(target)) {
                is Decision.Block -> block(target)
                is Decision.Count -> {
                    val left = gate.status.value.remainingMs
                    if (!warned && left <= WARN_AT_MS) {
                        warned = true
                        toast(Strings.gateOneMinuteLeft)
                    }
                    handler.postDelayed(this, TICK_MS)
                }
                // An emergency: keep tracking, so the app is closed when it ends.
                is Decision.Free -> handler.postDelayed(this, TICK_MS)
                Decision.Allow -> leave()
            }
        }
    }

    override fun onServiceConnected() {
        keyboardPackage = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')
        val gate = AppGraph.get(applicationContext).gate.also { cachedGate = it }
        AppGraph.scope.launch { gate.refresh() }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val pkg = event.packageName?.toString() ?: return
        if (isOverlay(pkg)) return
        val windowChanged = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (pkg in BlockList.BROWSERS) {
            onBrowserEvent(pkg, windowChanged)
            return
        }
        val label = when (val d = BlockList.decide(pkg, null, gate.statusAt(Clock.System.now()))) {
            is Decision.Count -> d.label
            is Decision.Free -> d.label
            is Decision.Block -> d.label
            Decision.Allow -> null
        }
        when {
            label != null -> if (current?.key != pkg && (windowChanged || isInFront(pkg))) {
                enter(Target(pkg, label, pkg))
            }
            windowChanged && isActivity(pkg, event.className) -> {
                leave()
                followVisibleBlockedApp()
            }
        }
    }

    /** A blocked app left on screen in picture in picture stays tracked (and charged, or closed). */
    private fun followVisibleBlockedApp() {
        val pkg = BlockList.visibleBlockedApp(visiblePackages()) ?: return
        enter(Target(pkg, BlockList.BLOCKED_APPS.getValue(pkg), pkg))
    }

    /** Packages of the windows on screen (needs flagRetrieveInteractiveWindows); no content. */
    private fun visiblePackages(): List<String> = withWindowRoots { roots -> roots.mapNotNull { it.packageName?.toString() } }

    /**
     * Runs [block] on the root node of each window on screen, each read once, and recycles
     * the nodes and windows afterwards (needed before API 33, a no-op since).
     */
    private fun <T> withWindowRoots(block: (List<AccessibilityNodeInfo>) -> List<T>): List<T> {
        val windowList = runCatching { windows }.getOrNull() ?: return emptyList()
        val roots = windowList.mapNotNull { runCatching { it.root }.getOrNull() }
        return try {
            block(roots)
        } finally {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                roots.forEach { it.recycle() }
                @Suppress("DEPRECATION")
                windowList.forEach { it.recycle() }
            }
        }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        leave()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        leave()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun onBrowserEvent(pkg: String, windowChanged: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!windowChanged && now - lastBrowserScan < BROWSER_SCAN_MS) return
        lastBrowserScan = now
        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != pkg) return

        val windowId = root.windowId
        // Read into a local, matched to a label, then dropped: never kept or logged.
        val addressBar = BlockList.BROWSERS.getValue(pkg).firstNotNullOfOrNull { id ->
            root.findAccessibilityNodeInfosByViewId(id).firstOrNull()?.text?.toString()
        }
        if (addressBar != null) {
            browserVerdict[pkg] = windowId to BlockList.siteOf(addressBar)?.let { Target("web:$pkg:$it", it, pkg) }
        } else if (windowChanged && browserVerdict[pkg]?.first != windowId) {
            browserVerdict.remove(pkg) // another browser window: the old verdict does not apply
        }
        val verdict = browserVerdict[pkg]?.takeIf { it.first == windowId }?.second
        when {
            verdict != null -> enter(verdict)
            windowChanged || addressBar != null -> leave()
        }
    }

    private fun enter(target: Target) {
        if (current?.key == target.key) return
        if (current != null) account()
        current = target
        lastTick = SystemClock.elapsedRealtime()
        warned = false
        handler.removeCallbacks(tick)

        when (decision(target)) {
            is Decision.Block -> block(target)
            is Decision.Count -> {
                val left = gate.status.value.remainingMs
                toast(target.label + ": " + formatMinutes(left) + " " + Strings.gateLeft)
                handler.postDelayed(tick, TICK_MS)
            }
            is Decision.Free -> handler.postDelayed(tick, TICK_MS)
            Decision.Allow -> current = null
        }
    }

    private fun leave() {
        if (current == null) return
        account()
        current = null
        handler.removeCallbacks(tick)
        val gate = gate
        AppGraph.scope.launch { gate.flush() }
    }

    private fun decision(target: Target): Decision =
        BlockList.decideTarget(target.label, gate.statusAt(Clock.System.now()))

    /** Reports the time since the last tick; nothing while the screen is off. The gate charges it only while open. */
    private fun account() {
        val now = SystemClock.elapsedRealtime()
        val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        val spent = if (interactive) now - lastTick else 0L
        lastTick = now
        gate.reportForegroundUse(spent)
    }

    private fun block(target: Target) {
        current = null
        handler.removeCallbacks(tick)
        // Home only when the blocked app itself is in front (never over another app); a
        // blocked app left in picture in picture is asked to close its window instead.
        if (rootInActiveWindow?.packageName?.toString() == target.pkg) {
            performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
        } else {
            dismissWindowOf(target.pkg)
        }
        val gate = gate
        AppGraph.scope.launch { gate.flush() }
        val now = SystemClock.elapsedRealtime()
        if (now - lastBlockScreen < BLOCK_SCREEN_GAP_MS) return
        lastBlockScreen = now
        runCatching {
            startActivity(
                Intent(this, BlockActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(BlockActivity.EXTRA_LABEL, target.label)
                    .putExtra(BlockActivity.EXTRA_PACKAGE, target.pkg),
            )
        }
    }

    private fun dismissWindowOf(pkg: String) {
        withWindowRoots { roots ->
            roots.filter { it.packageName?.toString() == pkg }
                .map { runCatching { it.performAction(AccessibilityNodeInfo.ACTION_DISMISS) } }
        }
    }

    private fun isOverlay(pkg: String) = pkg in BlockList.OVERLAY_PACKAGES || pkg == keyboardPackage

    private fun isInFront(pkg: String) = rootInActiveWindow?.packageName?.toString() == pkg

    /** Dialogs, menus and toasts also raise window events; only an activity means a switch. */
    private fun isActivity(pkg: String, className: CharSequence?): Boolean {
        if (className == null) return false
        return try {
            packageManager.getActivityInfo(ComponentName(pkg, className.toString()), 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }
}
