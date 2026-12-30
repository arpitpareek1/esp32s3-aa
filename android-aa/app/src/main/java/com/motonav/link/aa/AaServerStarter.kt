// Written for MotoNav.
package com.motonav.link.aa

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.motonav.link.ui.MainActivity

/**
 * Opt-in helper: when MotoNav needs Android Auto's head unit server and it is off, [AaSession] opens Android Auto's
 * settings and this service presses "Overflow menu" and "Start head unit server" there, then returns to MotoNav.
 * It only looks at Android Auto's own windows (see res/xml/aa_accessibility.xml) and only while [wanted] is set.
 */
class AaServerStarter : AccessibilityService() {

    private var lastAttempt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        running = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        running = false
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!wanted) return
        val now = System.currentTimeMillis()
        if (now - lastAttempt < 400) return
        lastAttempt = now
        val roots = windows.mapNotNull { it.root } + listOfNotNull(rootInActiveWindow)
        for (root in roots) {
            if (root.packageName != GEARHEAD) continue
            val start = find(root) { it.text?.toString().equals("Start head unit server", true) }
            if (start != null) {
                click(start)
                wanted = false
                onStarted?.invoke()
                // Back to MotoNav once the server is up.
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                return
            }
            if (find(root) { it.text?.toString().equals("Stop head unit server", true) } != null) {
                wanted = false // already on
                onStarted?.invoke()
                return
            }
        }
        // The menu is not open yet: open the overflow ("More options") menu.
        for (root in roots) {
            if (root.packageName != GEARHEAD) continue
            val more = find(root) { it.contentDescription?.toString()?.contains("more options", true) == true }
            if (more != null) { click(more); return }
        }
    }

    private fun find(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (match(node)) return node
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            find(child, match)?.let { return it }
        }
        return null
    }

    private fun click(node: AccessibilityNodeInfo) {
        var n: AccessibilityNodeInfo? = node
        while (n != null && !n.isClickable) n = n.parent
        (n ?: node).performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    companion object {
        private const val GEARHEAD = "com.google.android.projection.gearhead"

        @Volatile var running = false
            private set
        @Volatile var wanted = false
        @Volatile var onStarted: (() -> Unit)? = null

        fun isEnabled(context: Context): Boolean {
            val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(context, AaServerStarter::class.java).flattenToString()
            return enabled.split(':').any { it.equals(me, true) }
        }

        fun openSettingsScreen(context: Context) {
            context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** Android Auto's own settings screen, where the server switch lives. */
        fun openAndroidAutoSettings(context: Context): Boolean = try {
            context.startActivity(
                Intent().setComponent(ComponentName(GEARHEAD, "$GEARHEAD.companion.settings.DefaultSettingsActivity"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        } catch (e: Exception) {
            false
        }
    }
}
