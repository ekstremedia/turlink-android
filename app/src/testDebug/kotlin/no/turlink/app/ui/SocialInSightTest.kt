package no.turlink.app.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import no.turlink.app.recording.LatLon
import no.turlink.app.recording.Owner
import no.turlink.app.recording.Owners
import no.turlink.app.social.ActivityDeps
import no.turlink.app.social.FakeLiveApi
import no.turlink.app.social.FakeSocialApi
import no.turlink.app.social.LiveDeps
import no.turlink.app.social.LiveFriends
import no.turlink.app.social.RecentActivity
import no.turlink.app.social.Wire
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.ui.social.TurningActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.coroutines.EmptyCoroutineContext

/** The app root's wiring of which screens show what is read of others (D70, D73), with made-up people. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SocialInSightTest {
    @get:Rule
    val compose = createComposeRule()

    private val account = Owners.account(1)
    private val liveApi = FakeLiveApi()
    private val socialApi =
        FakeSocialApi().apply { activityReply = { Reply(200, Wire.activityBody(Wire.activityItem(1))) } }
    private val scope = CoroutineScope(Dispatchers.Unconfined)

    private val live =
        LiveFriends(
            scope,
            object : LiveDeps {
                override val api = liveApi

                override suspend fun login() = Login("tok", account)

                override suspend fun recording() = false

                override fun refused(
                    owner: Owner,
                    accountDeleted: Boolean,
                ) = Unit

                override fun releaseFollow() = Unit

                override fun frame(points: List<LatLon>) = Unit
            },
            { 0 },
            EmptyCoroutineContext,
        ).apply { setOwner(account) }

    private val activity =
        RecentActivity(
            scope,
            object : ActivityDeps {
                override val api = socialApi

                override suspend fun login() = Login("tok", account)

                override fun refused(
                    owner: Owner,
                    accountDeleted: Boolean,
                ) = Unit
            },
        ).apply { setOwner(account) }

    /** An owner whose state the test moves, as the activity's is by the background and the screen going off. */
    private class Moved : LifecycleOwner {
        val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Test
    fun `friends' walks are read on the map and the friends screen, recent activity on the friends screen alone`() {
        var screen by mutableStateOf(Screen.Map)
        val owner = Moved()
        val window = Robolectric.buildActivity(TurningActivity::class.java).create().get()
        compose.runOnUiThread { owner.registry.currentState = Lifecycle.State.STARTED }
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalActivity provides window) {
                SocialInSight(live, activity, screen)
            }
        }

        fun walks() = live.state.value.walks.size

        fun entries() = activity.state.value.items.size

        fun go(to: Screen) {
            screen = to
            compose.waitForIdle()
        }

        fun state(to: Lifecycle.State) {
            compose.runOnUiThread { owner.registry.currentState = to }
            compose.waitForIdle()
        }

        compose.waitForIdle()
        assertEquals(1, walks())
        assertEquals("the map asks no activity", emptyList<String>(), socialApi.calls)
        go(Screen.Friends)
        assertEquals(1, walks())
        assertEquals(1, entries())

        window.turning = true
        state(Lifecycle.State.CREATED)
        assertEquals("a rotation is no leaving", 1, entries())
        state(Lifecycle.State.STARTED)
        window.turning = false
        assertEquals(1, socialApi.calls.size)

        state(Lifecycle.State.CREATED)
        assertEquals("away, nothing of anyone stays", 0, entries())
        assertEquals(0, walks())
        state(Lifecycle.State.STARTED)
        assertEquals(1, entries())

        go(Screen.Map)
        assertEquals(0, entries())
        assertEquals(1, walks())
        go(Screen.Account)
        assertEquals(0, walks())
        scope.cancel()
    }
}
