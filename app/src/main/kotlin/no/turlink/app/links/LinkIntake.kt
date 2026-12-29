package no.turlink.app.links

import android.content.Intent
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

/** What a link of the site that opened the app asks for. */
sealed interface SiteLink {
    /** `/t/{code}`: the shared trip the code reads. */
    data class Trip(
        val code: String,
    ) : SiteLink {
        /** The code is a secret that opens a trip: it is never printed. */
        override fun toString() = "SiteLink.Trip"
    }

    /** `/map#…`: the map, as the fragment says. Its own [toString] tells nothing of it either. */
    data class View(
        val link: ViewLink,
    ) : SiteLink
}

/**
 * What the exported activity takes from an intent (R28). The intent is **untrusted**: anyone can send one. Only a `VIEW` is read,
 * only its data address, and that only through [AppLinks]; no extra is looked at, whatever it says. A link that is taken is taken off
 * the intent (the data is cleared), so a recreated activity does not follow it again and a code does not stay on an intent the system
 * keeps. A code is a secret that opens a trip: nothing here logs it.
 */
object LinkIntake {
    /** What [intent] asks for, or null when it is not a `VIEW` of one of the site's own links. */
    fun take(
        intent: Intent,
        links: AppLinks,
    ): SiteLink? {
        if (intent.action != Intent.ACTION_VIEW) return null
        // Android 9 to 11 start the task's old intent again from Recents with this flag: the person did not follow the link again.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val data = intent.dataString
        val link =
            links.codeOf(data)?.let(SiteLink::Trip)
                ?: links.viewOf(data)?.let(SiteLink::View)
                ?: return null
        intent.data = null
        return link
    }

    /**
     * What the activity's `onCreate` takes: nothing when the activity is **restored** from saved state (the process was killed or the
     * screen turned, and the intent is the one the first start already took), else what [take] gives.
     */
    fun takeOnLaunch(
        intent: Intent,
        links: AppLinks,
        restored: Boolean,
    ): SiteLink? = if (restored) null else take(intent, links)
}

/** The links the activity took, handed to the screen. Conflated: a link followed before the screen is composed waits for it. */
object LinkRequests {
    private val channel = Channel<SiteLink>(Channel.CONFLATED)

    /** The links opened, in the order they came. */
    val links = channel.receiveAsFlow()

    fun offer(link: SiteLink) {
        channel.trySend(link)
    }
}
