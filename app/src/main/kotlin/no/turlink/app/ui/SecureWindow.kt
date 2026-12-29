package no.turlink.app.ui

import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import java.util.WeakHashMap

/**
 * Keeps the screen out of the recent-apps overview, and out of screenshots on the oldest devices,
 * for as long as it is composed. Put it on every screen that shows a password form or an account.
 *
 * Android 13 and later can leave out just the recents thumbnail, which is what is wanted: the
 * person's own screenshots keep working. Older versions have only `FLAG_SECURE`, which blocks both.
 * Whatever was set is put back when the last screen that asked for it is left, so the map does not
 * inherit it. Two can ask at once: while screens slide, the one going out is still composed (R43).
 */
@Composable
fun SecureWindow() {
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        if (activity == null) return@DisposableEffect onDispose { }
        if (SecureHolds.take(activity)) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.setRecentsScreenshotEnabled(false)
            } else {
                activity.window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        onDispose {
            if (!SecureHolds.drop(activity)) return@onDispose
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                activity.setRecentsScreenshotEnabled(true)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
}

/** How many composables ask a window to be secure. Main thread only. */
internal object SecureHolds {
    private val held = WeakHashMap<Any, Int>()

    /** True for the first that asks for [window]: it is to be made secure. */
    fun take(window: Any): Boolean {
        val now = (held[window] ?: 0) + 1
        held[window] = now
        return now == 1
    }

    /** True when the last one lets go of [window]: what was set is to be put back. */
    fun drop(window: Any): Boolean {
        val now = (held[window] ?: return false) - 1
        if (now > 0) {
            held[window] = now
            return false
        }
        held.remove(window)
        return true
    }
}
