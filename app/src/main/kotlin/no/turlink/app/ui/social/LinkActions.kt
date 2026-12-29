package no.turlink.app.ui.social

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

/**
 * What the share sheet does with a link's address. **Share** hands it to the system's share dialog as plain text (`ACTION_SEND`), which
 * is the person's choice of where it goes and touches nothing of ours; **Copy** is the only use of the clipboard, only on a tap on Copy,
 * and the clip is marked sensitive so that the system keeps it out of previews, and it is taken off the clipboard [CLEAR_AFTER_MS] later
 * if it is still ours. The address is a secret that opens a trip: it is never logged, never put in an intent's extras for anything but
 * the share dialog, and never kept after the screen.
 */
internal object LinkActions {
    /** How long a copied address stays on the clipboard if nothing else was copied meanwhile. */
    const val CLEAR_AFTER_MS = 60_000L

    /**
     * The extra a clip carries to say it holds something private. `ClipDescription.EXTRA_IS_SENSITIVE` is the same text from API 33; the
     * keyboards and previews of older systems read it by its name too, and a system that does not know it ignores it.
     */
    private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

    /** The one timer that is waiting: a second copy starts the minute again and the first one's end must not clear it early. */
    private var pending: Pair<Handler, Runnable>? = null

    /** Opens the system's share dialog with [url] as text. False when the phone has nothing to open it with. */
    fun send(
        context: Context,
        url: String,
        chooserTitle: String,
    ): Boolean {
        val send =
            Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, url)
        return runCatching {
            context.startActivity(Intent.createChooser(send, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    /**
     * Puts [url] on the clipboard, marked sensitive, and takes it off again [CLEAR_AFTER_MS] later if the clipboard still holds it.
     * False when the clipboard refused it. (A process that ends within the minute cannot clear it: said in D36.)
     */
    fun copy(
        context: Context,
        url: String,
        label: String,
    ): Boolean {
        val manager = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val clip = ClipData.newPlainText(label, url)
        clip.description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
        if (runCatching { manager.setPrimaryClip(clip) }.isFailure) return false
        pending?.let { (handler, waiting) -> handler.removeCallbacks(waiting) }
        val handler = Handler(Looper.getMainLooper())
        val clear = Runnable { clearIfOurs(manager, url) }
        pending = handler to clear
        handler.postDelayed(clear, CLEAR_AFTER_MS)
        return true
    }

    /** Empties the clipboard only if it holds exactly [url]: what the person copied since is theirs and is left alone. */
    private fun clearIfOurs(
        manager: ClipboardManager,
        url: String,
    ) {
        pending = null
        val held =
            runCatching {
                val clip = manager.primaryClip
                if (clip != null && clip.itemCount == 1) clip.getItemAt(0).text?.toString() else null
            }.getOrNull()
        if (held == url && manager.primaryClipDescription?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) == true) {
            runCatching { manager.clearPrimaryClip() }
        }
    }
}
