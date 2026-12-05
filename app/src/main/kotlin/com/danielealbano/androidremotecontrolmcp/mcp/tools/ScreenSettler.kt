package com.danielealbano.androidremotecontrolmcp.mcp.tools

import android.os.SystemClock
import com.danielealbano.androidremotecontrolmcp.mcp.McpToolException
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityServiceProvider
import com.danielealbano.androidremotecontrolmcp.services.accessibility.AccessibilityTreeLock
import kotlinx.coroutines.delay

/**
 * Generates a [TreeFingerprint] of the current UI by walking the raw
 * [android.view.accessibility.AccessibilityNodeInfo] trees of all windows directly — no parsed
 * data objects, no node cache population. Shared by [WaitForIdleTool] and [ScreenSettler].
 *
 * The clear+read critical section is serialized on [AccessibilityTreeLock] against concurrent
 * MCP requests: a parallel request's cache clear must not wipe the framework tree mid-traversal
 * of this fingerprint read.
 *
 * @throws McpToolException.PermissionDenied if the accessibility service is not ready.
 * @throws McpToolException.ActionFailed if no window has a root node.
 */
internal fun generateCurrentTreeFingerprint(
    accessibilityServiceProvider: AccessibilityServiceProvider,
    treeFingerprint: TreeFingerprint,
): IntArray =
    synchronized(AccessibilityTreeLock.monitor) {
        generateCurrentTreeFingerprintLocked(accessibilityServiceProvider, treeFingerprint)
    }

@Suppress("ThrowsCount")
private fun generateCurrentTreeFingerprintLocked(
    accessibilityServiceProvider: AccessibilityServiceProvider,
    treeFingerprint: TreeFingerprint,
): IntArray {
    if (!accessibilityServiceProvider.isReady()) {
        throw McpToolException.PermissionDenied(
            "Accessibility service not enabled or not ready. " +
                "Please enable it in Android Settings > Accessibility.",
        )
    }

    // Drop the framework's accessibility node cache before fingerprinting. Chromium WebView
    // suppresses/throttles the content-changed events that invalidate that cache, so without
    // this the fingerprint would be computed from a stale tree that never reflects ongoing
    // JavaScript DOM changes — reporting the UI as idle while it is still mutating. See
    // AccessibilityServiceProvider.clearFrameworkNodeCache.
    accessibilityServiceProvider.clearFrameworkNodeCache()

    val accessibilityWindows = accessibilityServiceProvider.getAccessibilityWindows()

    if (accessibilityWindows.isNotEmpty()) {
        try {
            val rootNodes =
                accessibilityWindows.mapNotNull { window ->
                    window.root
                }
            if (rootNodes.isEmpty()) {
                throw McpToolException.ActionFailed("All windows returned null root nodes.")
            }
            return treeFingerprint.generateFromRawNodes(rootNodes)
        } finally {
            for (w in accessibilityWindows) {
                @Suppress("DEPRECATION")
                w.recycle()
            }
        }
    }

    // Fallback to single root node
    val rootNode =
        accessibilityServiceProvider.getRootNode()
            ?: throw McpToolException.ActionFailed(
                "No windows available and no active window root node. " +
                    "The screen may be transitioning.",
            )
    return treeFingerprint.generateFromRawNodes(listOf(rootNode))
}

/** Bounded UI settling: observe native events, fingerprint browsers with unreliable event clocks. */
class ScreenSettler(
    private val accessibilityServiceProvider: AccessibilityServiceProvider,
    private val rootInputActive: () -> Boolean = { false },
) {
    private val treeFingerprint = TreeFingerprint()

    @Volatile
    private var observedWebContent: Pair<String?, Boolean>? = null

    fun recordTreeWebContent(
        packageName: String?,
        hasWebView: Boolean,
    ) {
        observedWebContent = packageName to hasWebView
    }

    suspend fun awaitIdle(timeoutMs: Long): Boolean {
        if (timeoutMs <= 0) return false
        requireAccessibility()
        val root = rootInputActive()
        return if (needsFingerprint()) {
            awaitStableFingerprint(timeoutMs, if (root) ROOT_FINGERPRINT_MS else DEFAULT_FINGERPRINT_MS)
        } else {
            awaitQuietEvents(timeoutMs, if (root) ROOT_QUIET_MS else DEFAULT_QUIET_MS)
        }
    }

    private fun requireAccessibility() {
        if (!accessibilityServiceProvider.isReady()) {
            throw McpToolException.PermissionDenied("Accessibility service not enabled or not ready.")
        }
    }

    private fun needsFingerprint(): Boolean {
        val pkg = accessibilityServiceProvider.getCurrentPackageName()
        return accessibilityServiceProvider.lastUiChangeMs() == 0L || pkg in BROWSER_PACKAGES ||
            (pkg != null && observedWebContent == (pkg to true)) ||
            accessibilityServiceProvider.getCurrentActivityName()?.contains("WebView", ignoreCase = true) == true
    }

    private suspend fun awaitQuietEvents(
        timeoutMs: Long,
        quietMs: Long,
    ): Boolean {
        val start = SystemClock.elapsedRealtime()
        var remaining = timeoutMs
        while (remaining > 0) {
            delay(minOf(POLL_SLICE_MS, remaining))
            val now = SystemClock.elapsedRealtime()
            remaining = timeoutMs - (now - start)
            requireAccessibility()
            val lastChange = maxOf(start, accessibilityServiceProvider.lastUiChangeMs())
            if (remaining > 0 && now - lastChange >= quietMs) return true
        }
        return false
    }

    private suspend fun awaitStableFingerprint(
        timeoutMs: Long,
        intervalMs: Long,
    ): Boolean {
        val start = SystemClock.elapsedRealtime()
        var previous: IntArray? = null
        var matches = 0
        while (SystemClock.elapsedRealtime() - start < timeoutMs) {
            val current = readFingerprint()
            matches = if (current != null && previous != null && current.contentEquals(previous)) matches + 1 else 0
            val remaining = timeoutMs - (SystemClock.elapsedRealtime() - start)
            if (remaining > 0 && matches >= REQUIRED_IDLE_CHECKS) return true
            previous = current
            if (remaining > 0) delay(minOf(intervalMs, remaining))
        }
        return false
    }

    private fun readFingerprint(): IntArray? =
        try {
            generateCurrentTreeFingerprint(accessibilityServiceProvider, treeFingerprint)
        } catch (e: McpToolException) {
            if (e is McpToolException.PermissionDenied) throw e
            null
        }

    private companion object {
        const val ROOT_QUIET_MS = 80L
        const val DEFAULT_QUIET_MS = 150L
        const val POLL_SLICE_MS = 40L
        const val ROOT_FINGERPRINT_MS = 120L
        const val DEFAULT_FINGERPRINT_MS = 180L
        const val REQUIRED_IDLE_CHECKS = 2
        val BROWSER_PACKAGES =
            setOf(
                "com.android.chrome",
                "org.mozilla.firefox",
                "com.sec.android.app.sbrowser",
                "com.microsoft.emmx",
                "com.brave.browser",
                "com.opera.browser",
                "com.kiwibrowser.browser",
                "com.duckduckgo.mobile.android",
                "com.vivaldi.browser",
                "org.chromium.webview_shell",
            )
    }
}
