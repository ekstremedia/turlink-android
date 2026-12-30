package no.turlink.app.links

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri

/**
 * The intent that opens [address] in a **browser**. The app claims some of the site's own addresses (`/map`, `/t/{code}`), so a plain
 * `VIEW` of one could come straight back into the app. The selector, not the intent itself, is what Android resolves: an `https`
 * address with no host, which this app's filters (all of them for one host) never match.
 */
internal fun browserIntent(address: String): Intent =
    Intent(Intent.ACTION_VIEW, address.toUri())
        .apply {
            selector = Intent(Intent.ACTION_VIEW, Uri.fromParts("https", "", null)).addCategory(Intent.CATEGORY_BROWSABLE)
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** Opens [address] in the phone's browser. Nothing happens on a phone that has none. */
internal fun openInBrowser(
    context: Context,
    address: String,
) {
    context.openIfAvailable(browserIntent(address))
}

/** System settings and external links can be unavailable or restricted on managed devices. */
internal fun Context.openIfAvailable(intent: Intent) {
    opened(intent)
}

/** [openIfAvailable] for a screen that says so when nothing was opened. */
internal fun Context.opened(intent: Intent): Boolean =
    try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        // No application handles the intent on this device.
        false
    } catch (_: SecurityException) {
        // Device policy can block an otherwise resolvable activity.
        false
    }
