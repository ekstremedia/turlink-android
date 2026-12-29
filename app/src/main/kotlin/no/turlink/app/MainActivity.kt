package no.turlink.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import no.turlink.app.links.AppLinks
import no.turlink.app.links.LinkIntake
import no.turlink.app.links.LinkRequests
import no.turlink.app.links.SiteLink
import no.turlink.app.recording.service.LaunchGate
import no.turlink.app.recording.service.RecordingNotifications
import no.turlink.app.ui.TurLinkApp
import no.turlink.app.ui.map.LaunchRequests

/**
 * Single launcher activity hosting TurLink's Jetpack Compose UI.
 *
 * Extends [AppCompatActivity] so Android's per-app locale switcher (`AppCompatDelegate`) can
 * change between Bokmål, Nynorsk, English, and Spanish seamlessly on every supported OS version.
 */
class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) takeLaunchRequest(intent)
        offer(LinkIntake.takeOnLaunch(intent, links(), restored = savedInstanceState != null))
        setContent {
            TurLinkApp()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLaunchRequest(intent)
        offer(LinkIntake.take(intent, links()))
    }

    /**
     * A link of the site (`https://turlink.no/t/{code}` or `/map#…`) opened the app (R28). This activity is exported, so the intent
     * is **untrusted**: [LinkIntake] reads only the data address of a VIEW and believes it only if it is exactly one of the site's own
     * links. What it says goes to the screen and nowhere else; it is not logged.
     */
    private fun links() = AppLinks.forBuild(BuildConfig.API_BASE_URL, BuildConfig.DEBUG)

    private fun offer(link: SiteLink?) {
        link?.let(LinkRequests::offer)
    }

    /**
     * The recording's notifications open the app with a request: the finish dialog, or the walk taken up again (R15). This activity
     * is exported, so a request is believed only with the app's secret and a launch id not used before ([LaunchGate]); the extras are
     * taken off the intent either way.
     */
    private fun takeLaunchRequest(intent: Intent) {
        val finish = intent.getBooleanExtra(RecordingNotifications.EXTRA_OPEN_FINISH, false)
        val resume = intent.getBooleanExtra(RecordingNotifications.EXTRA_RESUME, false)
        val secret = intent.getStringExtra(LaunchGate.EXTRA_SECRET)
        LaunchGate.of(this).parse(finish, resume, secret, intent.getStringExtra(LaunchGate.EXTRA_ID))?.let { (open, take) ->
            LaunchRequests.offer(finish = open, resume = take)
        }
        listOf(
            RecordingNotifications.EXTRA_OPEN_FINISH,
            RecordingNotifications.EXTRA_RESUME,
            LaunchGate.EXTRA_SECRET,
            LaunchGate.EXTRA_ID,
        ).forEach(intent::removeExtra)
    }
}
