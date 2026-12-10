package dev.arrhub

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager

/**
 * Compose builds and diffs the whole accessibility tree on every frame as soon as any accessibility
 * service is on, even one that cannot read the screen. On the Chromecast, the "Plundarr remote button"
 * helper (ADB Keeper, which only watches for the Netflix key's store screen) made that about a tenth of all
 * UI work while browsing, and several of the frames that stuttered.
 *
 * This hands Compose only the services that can actually read window content (screen readers and the like),
 * so with just the key helper on, Compose skips that work; with TalkBack or any other reader on, nothing
 * changes. Compose 1.7–1.9 keep that list in AndroidComposeViewAccessibilityDelegateCompat.enabledServices
 * (kept by name in proguard-app.pro). If a later Compose renames it, this quietly does nothing.
 */
object SemanticsTrim {
    private const val DELEGATE = "androidx.compose.ui.platform.AndroidComposeViewAccessibilityDelegateCompat"

    fun install(activity: Activity): () -> Unit {
        val am = activity.getSystemService(AccessibilityManager::class.java) ?: return {}
        val root = activity.window.decorView
        val apply = Runnable { runCatching { trim(root, am) } }
        // Compose refreshes its list when services change; ours runs after it (posted), so it wins.
        val listener = AccessibilityManager.AccessibilityStateChangeListener { root.post(apply) }
        am.addAccessibilityStateChangeListener(listener)
        root.post(apply)
        return { am.removeAccessibilityStateChangeListener(listener) }
    }

    fun reapply(activity: Activity) {
        val am = activity.getSystemService(AccessibilityManager::class.java) ?: return
        val root = activity.window.decorView
        root.post { runCatching { trim(root, am) } }
    }

    private fun trim(root: View, am: AccessibilityManager) {
        val all = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val readers = all.filter(::isReader)
        if (readers.size == all.size) return
        forEachComposeView(root) { view ->
            var c: Class<*>? = view.javaClass
            while (c != null && c != View::class.java) {
                for (f in c.declaredFields) {
                    if (f.type.name != DELEGATE) continue
                    f.isAccessible = true
                    val delegate = f.get(view) ?: continue
                    val list = delegate.javaClass.getDeclaredField("enabledServices")
                    list.isAccessible = true
                    list.set(delegate, readers)
                }
                c = c.superclass
            }
        }
    }

    /**
     * A service that may read this app's screen for the user. Android 12+ lets real assistive tools say so
     * (isAccessibilityTool: TalkBack, Switch Access, Voice Access, Select to Speak), and screen readers give
     * spoken, braille or audible feedback or explore by touch. Helpers that only watch other apps, such as
     * Shizuku's wireless-debugging pairing helper on phones or ADB Keeper on the Chromecast, can read window
     * content but are none of these, so they no longer make Compose rebuild the tree on every frame.
     */
    private fun isReader(s: AccessibilityServiceInfo): Boolean {
        if (s.capabilities and AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT == 0) return false
        if (android.os.Build.VERSION.SDK_INT < 31) return true
        if (s.isAccessibilityTool) return true
        val feedback = AccessibilityServiceInfo.FEEDBACK_SPOKEN or AccessibilityServiceInfo.FEEDBACK_BRAILLE or
            AccessibilityServiceInfo.FEEDBACK_AUDIBLE or AccessibilityServiceInfo.FEEDBACK_HAPTIC
        if (s.feedbackType and feedback != 0) return true
        return s.flags and AccessibilityServiceInfo.FLAG_REQUEST_TOUCH_EXPLORATION_MODE != 0
    }

    private fun forEachComposeView(v: View, block: (View) -> Unit) {
        if (v.javaClass.name == "androidx.compose.ui.platform.AndroidComposeView") block(v)
        if (v is ViewGroup) for (i in 0 until v.childCount) forEachComposeView(v.getChildAt(i), block)
    }
}
