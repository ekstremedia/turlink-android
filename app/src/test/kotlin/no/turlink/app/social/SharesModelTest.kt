package no.turlink.app.social

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val UUID = "5b8f6c1e-0a54-4c1e-9f5e-2a6b3d7c9e10"

/**
 * The share sheet's rules (`docs/app-api.md`, "Sharing"; the web's `trips/shares.ts`): the kinds, the notices and the words of the friend
 * part, the focus that never drops to nothing, one request at a time, and an answer for a sheet that was closed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharesModelTest {
    private val api = FakeSocialApi()
    private val model = SharesModel(api, { "tok-a1" }, UUID)
    private val state get() = model.state.value

    private val link = Wire.share("L1", "link", code = "ExampleCode0000000000x")
    private val friendShare = Wire.share("F1", "friend", hide = 500, gpx = true, friend = Triple(12, "Ola", "ola"))
    private val everyShare = Wire.share("E1", "all_friends")

    /** How many times the trip's shares were asked for. */
    private val reads get() = api.calls.count { it == "shares $UUID" }

    /** The answers after which nobody knows whether the server did it: none, a server or a proxy that broke, and one that cannot be read. */
    private val unclear = listOf(Reply(0), Reply(502), Reply(200), Reply(201))

    private suspend fun loaded() {
        api.sharesReply = { Reply(200, Wire.sharesBody(link, friendShare, everyShare)) }
        api.friendsReply = {
            Reply(
                200,
                Wire.friendsBody(
                    Wire.friendship(12, "ola"),
                    Wire.friendship(13, "kari", state = "pending"),
                    Wire.friendship(14, "per"),
                ),
            )
        }
        model.load()
    }

    private fun refusedFriends() =
        Reply(
            422,
            JSONObject()
                .put("message", "api.error.not_friends")
                .put("errors", JSONObject().put("friends.0", JSONArray(listOf("api.error.not_friends")))),
        )

    // ----------------------------------------------------------------------------------------------------------------
    // Reading

    @Test
    fun `the private summary stays in the owner sheet only until reset and ignores a late or shared reply`() =
        runTest {
            val trip =
                JSONObject()
                    .put("uuid", UUID)
                    .put("access", "owner")
                    .put("ended_at_ms", 1000)
                    .put("in_stats", true)
            val walk = JSONObject().put("distance_m", 321).put("moving_s", 45)
            val reply = Reply(200, JSONObject().put("trip", trip).put("walk", walk))
            var login = "first"
            var changes = false
            val sheet =
                SharesModel(api, { login }, UUID, summary = { _, _ ->
                    if (changes) login = "second"
                    reply
                })
            sheet.loadWalk()
            assertEquals(
                321L,
                sheet.state.value.walk
                    ?.distance,
            )
            sheet.reset()
            assertNull(sheet.state.value.walk)
            trip.put("access", "friend")
            sheet.loadWalk()
            assertNull(sheet.state.value.walk)
            trip.put("access", "owner")
            changes = true
            sheet.loadWalk()
            assertNull(sheet.state.value.walk)
        }

    @Test
    fun `the sheet reads the shares, the account's defaults and the accepted friends, and sorts the shares by kind`() =
        runTest {
            loaded()
            assertEquals(SharesStatus.READY, state.status)
            assertEquals(listOf("L1"), state.links.map { it.id })
            assertEquals(listOf("F1", "E1"), state.friends.map { it.id })
            assertEquals(ShareKind.ALL_FRIENDS, state.friends.last().kind)
            assertEquals(ShareFriend(12, "Ola", "ola"), state.friends.first().friend)
            assertEquals("https://turlink.no/t/ExampleCode0000000000x", state.links.single().url)
            assertEquals(ShareDefaults(500, true, 7), state.defaults)
            assertEquals("a request that is still pending is not a friend to share with", listOf(12, 14), state.candidates?.map { it.id })
        }

    @Test
    fun `a link that never expires has no expiry, and an account with no days setting means never`() =
        runTest {
            api.meReply = { Reply(200, Wire.me(days = null)) }
            model.load()
            assertNull(state.defaults.days)
            assertNull(SharesModel.parse(Reply(200, Wire.sharesBody(link))).single().expiresAt)
            val expiring = Wire.share("L2", "link", code = "x".repeat(22), expires = "2027-01-17T09:00:00.000Z")
            val parsed = SharesModel.parse(Reply(200, Wire.sharesBody(expiring)))
            assertEquals("2027-01-17T09:00:00.000Z", parsed.single().expiresAt)
        }

    @Test
    fun `settings and friends that cannot be read leave the sheet working with the contract's defaults and no friend part`() =
        runTest {
            api.meReply = { Reply(500) }
            api.friendsReply = { Reply(0) }
            model.load()
            assertEquals(SharesStatus.READY, state.status)
            assertEquals(ShareDefaults(200, false, 30), state.defaults)
            assertNull("the friend form is not offered, and the sheet says why", state.candidates)
        }

    @Test
    fun `shares that cannot be read are a failure with a retry`() =
        runTest {
            api.sharesReply = { Reply(500) }
            model.load()
            assertEquals(SharesStatus.FAILED, state.status)
        }

    @Test
    fun `a share that cannot be used is left out`() {
        fun item(
            id: String?,
            kind: String,
            hide: Any = 200,
        ) = JSONObject().apply {
            if (id != null) put("id", id)
            put("kind", kind)
            put("hide_ends_m", hide)
            put("gpx", false)
        }
        val bad =
            listOf(
                // No id, a link with no code or address, a kind that is not one, a number that is text.
                item(null, "link"),
                item("L9", "link"),
                item("X", "spoon"),
                item("Y", "friend", hide = "200"),
            )
        assertEquals(emptyList<Share>(), SharesModel.parse(Reply(200, Wire.sharesBody(*bad.toTypedArray()))))
    }

    // ----------------------------------------------------------------------------------------------------------------
    // A link

    @Test
    fun `a link is made with what the form says and is the one the system's share dialog is given`() =
        runTest {
            loaded()
            api.makeReply = { Reply(201, Wire.sharesBody(Wire.share("L2", "link", hide = 0, gpx = true, code = "AbcdefghijklmnopqrstuV"))) }
            val made = model.make(ShareDefaults(0, true, null))
            assertEquals(ShareRequest.Link(hideEndsM = 0, gpx = true, expiresInDays = null), api.made.single())
            assertNotNull(made)
            assertEquals("https://turlink.no/t/AbcdefghijklmnopqrstuV", made?.url)
            assertEquals(listOf("L2", "L1"), state.links.map { it.id })
            assertEquals(made, state.made)
            assertEquals(ShareNotice.MADE, state.notice)
            assertEquals("Make link is another button now, and keeps the focus", ShareFocus.LinkMake, state.focus)
            assertFalse(state.working)
        }

    @Test
    fun `a link that was not made says why in the sheet's words`() =
        runTest {
            loaded()
            val form = ShareDefaults(200, false, 30)
            api.makeReply = {
                Reply(
                    422,
                    JSONObject()
                        .put("message", "api.error.trip_running")
                        .put("errors", JSONObject().put("trip", JSONArray(listOf("api.error.trip_running")))),
                )
            }
            assertNull(model.make(form))
            assertEquals(ShareNotice.RUNNING, state.notice)
            api.makeReply = { Reply(429, JSONObject().put("message", "account.error.throttled")) }
            model.make(form)
            assertEquals(ShareNotice.TOO_MANY, state.notice)
            // The trip was deleted meanwhile.
            api.makeReply = { Reply(404) }
            model.make(form)
            assertEquals(ShareNotice.FAILED, state.notice)
            assertEquals("nothing was added", listOf("L1"), state.links.map { it.id })
            assertNull(state.made)
            assertEquals("a clear no needs no other look", 1, reads)
        }

    @Test
    fun `the link just made is not offered to be sent once it is withdrawn, and stays when another one is`() =
        runTest {
            loaded()
            api.makeReply = { Reply(201, Wire.sharesBody(Wire.share("L2", "link", code = "AbcdefghijklmnopqrstuV"))) }
            model.make(ShareDefaults(0, true, null))
            model.withdraw("L1")
            assertEquals("L2", state.made?.id)
            model.withdraw("L2")
            assertNull(state.made)
        }

    @Test
    fun `withdrawing a link takes it off the list at once and the focus goes to the list's heading`() =
        runTest {
            loaded()
            model.withdraw("L1")
            assertTrue(api.calls.contains("withdraw L1"))
            assertEquals(emptyList<Share>(), state.links)
            assertEquals(ShareNotice.WITHDRAWN, state.notice)
            assertEquals(ShareFocus.LinksTitle, state.focus)
            model.focusHandled()
            assertNull(state.focus)
        }

    @Test
    fun `a link already gone is withdrawn, a link that could not be withdrawn stays, and a share that is not the sheet's asks nothing`() =
        runTest {
            loaded()
            api.withdrawReply = { Reply(404) }
            model.withdraw("L1")
            assertEquals(ShareNotice.WITHDRAWN, state.notice)
            api.withdrawReply = { Reply(401) }
            model.withdraw("F1")
            assertEquals(ShareNotice.FRIEND_NOT_WITHDRAWN, state.notice)
            assertEquals(listOf("F1", "E1"), state.friends.map { it.id })
            api.calls.clear()
            model.withdraw("not-mine")
            assertEquals(emptyList<String>(), api.calls)
        }

    @Test
    fun `a failed withdrawal says so in its own words, keeps the share and puts the focus back on its button`() =
        runTest {
            loaded()
            api.withdrawReply = { Reply(401) }
            model.withdraw("L1")
            assertEquals("not 'the link could not be made'", ShareNotice.NOT_WITHDRAWN, state.notice)
            assertEquals(ShareFocus.Withdraw("L1"), state.focus)
            assertEquals(listOf("L1"), state.links.map { it.id })
            model.focusHandled()
            model.withdraw("F1")
            assertEquals(ShareNotice.FRIEND_NOT_WITHDRAWN, state.notice)
            assertEquals(ShareFocus.Withdraw("F1"), state.focus)
        }

    @Test
    fun `a share is labelled by its kind, so one whose friend cannot be read is not read as all friends`() {
        val unreadable = Wire.share("F9", "friend")
        val parsed = SharesModel.parse(Reply(200, Wire.sharesBody(unreadable, everyShare, friendShare)))
        assertEquals(ShareWhom.Unnamed, parsed[0].whom())
        assertEquals(ShareWhom.Everyone, parsed[1].whom())
        assertEquals(ShareWhom.Named(ShareFriend(12, "Ola", "ola")), parsed[2].whom())
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Friends

    @Test
    fun `chosen friends get one share each and sharing again replaces a share where it stands`() =
        runTest {
            loaded()
            api.makeReply = {
                Reply(
                    201,
                    Wire.sharesBody(
                        Wire.share("F1", "friend", hide = 0, gpx = false, friend = Triple(12, "Ola", "ola")),
                        Wire.share("F2", "friend", hide = 0, gpx = false, friend = Triple(14, "Per", "per")),
                    ),
                )
            }
            assertTrue(model.makeForFriends(FriendsForm(every = false, friends = listOf(12, 14), hideEndsM = 0, gpx = false)))
            assertEquals(ShareRequest.Friends(listOf(12, 14), 0, false), api.made.single())
            assertEquals("a new share first, the replaced one in its place", listOf("F2", "F1", "E1"), state.friends.map { it.id })
            assertEquals(0, state.friends.first { it.id == "F1" }.hideEndsM)
            assertEquals(ShareNotice.FRIENDS_MADE, state.notice)
            assertEquals("the button is disabled with the choice: the focus goes to the heading", ShareFocus.FriendsTitle, state.focus)
        }

    @Test
    fun `every friend is one all_friends share`() =
        runTest {
            loaded()
            api.makeReply = { Reply(201, Wire.sharesBody(Wire.share("E1", "all_friends", hide = 500, gpx = true))) }
            assertTrue(model.makeForFriends(FriendsForm(every = true, friends = listOf(12), hideEndsM = 500, gpx = true)))
            assertEquals(ShareRequest.AllFriends(500, true), api.made.single())
            assertEquals(1, state.friends.count { it.kind == ShareKind.ALL_FRIENDS })
        }

    @Test
    fun `a friend who is none any more, the count and a failure each have their own words and the focus goes back on the button`() =
        runTest {
            loaded()
            val form = FriendsForm(false, listOf(12), 200, false)
            api.makeReply = { refusedFriends() }
            assertFalse(model.makeForFriends(form))
            assertEquals(ShareNotice.NOT_FRIENDS, state.notice)
            assertEquals(ShareFocus.FriendsMake, state.focus)
            api.makeReply = { Reply(429, JSONObject().put("message", "account.error.throttled")) }
            model.makeForFriends(form)
            assertEquals(ShareNotice.TOO_MANY, state.notice)
            api.makeReply = { Reply(404) }
            model.makeForFriends(form)
            assertEquals("a link's words are never said of a friend share", ShareNotice.FRIEND_NOT_MADE, state.notice)
            assertEquals(listOf("F1", "E1"), state.friends.map { it.id })
        }

    @Test
    fun `changing a share keeps its id, and the focus returns to its Change button, or to Save when it was refused`() =
        runTest {
            loaded()
            val changed = Wire.share("F1", "friend", hide = 0, gpx = false, friend = Triple(12, "Ola", "ola"))
            api.changeReply = { Reply(200, JSONObject().put("share", changed)) }
            assertTrue(model.change("F1", 0, false))
            assertTrue(api.calls.contains("change F1 0 false"))
            assertEquals(0, state.friends.first { it.id == "F1" }.hideEndsM)
            assertEquals(ShareNotice.CHANGED, state.notice)
            assertEquals(ShareFocus.Change("F1"), state.focus)

            api.changeReply = { Reply(404) }
            assertFalse(model.change("F1", 1000, true))
            assertEquals(ShareNotice.FRIEND_NOT_CHANGED, state.notice)
            assertEquals(ShareFocus.EditSave("F1"), state.focus)
            assertEquals("the share is as it was", 0, state.friends.first { it.id == "F1" }.hideEndsM)
        }

    @Test
    fun `withdrawing a friend share says so in the friend part's words and the focus goes to its heading`() =
        runTest {
            loaded()
            model.withdraw("F1")
            assertEquals(ShareNotice.FRIEND_WITHDRAWN, state.notice)
            assertEquals(ShareFocus.FriendsTitle, state.focus)
            assertEquals(listOf("E1"), state.friends.map { it.id })
            assertEquals("the link is untouched", listOf("L1"), state.links.map { it.id })
        }

    // ----------------------------------------------------------------------------------------------------------------
    // An answer that was lost

    @Test
    fun `a link that was made though its answer was lost is in the list, and nobody is told that it was not made`() =
        runTest {
            for (answer in unclear) {
                loaded()
                val before = reads
                api.made.clear()
                api.makeReply = {
                    api.sharesReply = { Reply(200, Wire.sharesBody(Wire.share("L2", "link", code = "AbcdefghijklmnopqrstuV"), link)) }
                    answer
                }
                assertNull(model.make(ShareDefaults(200, false, 30)))
                assertEquals(listOf("L2", "L1"), state.links.map { it.id })
                assertEquals(ShareNotice.UNCERTAIN, state.notice)
                assertEquals(SharesStatus.READY, state.status)
                assertEquals(ShareFocus.LinkMake, state.focus)
                assertFalse(state.working)
                assertEquals("asked for once more, and one link made", listOf(before + 1, 1), listOf(reads, api.made.size))
            }
        }

    @Test
    fun `a link that was not made after all is not in the list, and the outcome is still said to be uncertain`() =
        runTest {
            loaded()
            api.makeReply = { Reply(0) }
            assertNull(model.make(ShareDefaults(200, false, 30)))
            assertEquals(listOf("L1"), state.links.map { it.id })
            assertEquals(ShareNotice.UNCERTAIN, state.notice)
        }

    @Test
    fun `the buttons wait and the sheet stays as it is until the shares are read again`() =
        runTest {
            loaded()
            api.makeReply = { Reply(0) }
            val hold = CompletableDeferred<Unit>()
            api.holdShares = hold
            val first = launch { model.make(ShareDefaults(200, false, 30)) }
            advanceUntilIdle()
            assertTrue(state.working)
            assertEquals("no 'loading' over the sheet", SharesStatus.READY, state.status)
            assertNull(model.make(ShareDefaults(200, false, 30)))
            assertEquals("a second press makes no second link", 1, api.made.size)
            hold.complete(Unit)
            first.join()
            assertFalse(state.working)
        }

    @Test
    fun `shares that cannot be read again leave no button to press but Try again, and the uncertain outcome is said`() =
        runTest {
            loaded()
            api.makeReply = {
                api.sharesReply = { Reply(0) }
                Reply(0)
            }
            model.make(ShareDefaults(200, false, 30))
            assertEquals(SharesStatus.FAILED, state.status)
            assertEquals(ShareNotice.UNCERTAIN, state.notice)
            assertEquals(ShareFocus.Retry, state.focus)
            assertFalse(state.working)

            api.sharesReply = { Reply(200, Wire.sharesBody(Wire.share("L2", "link", code = "AbcdefghijklmnopqrstuV"), link)) }
            model.load()
            assertEquals(SharesStatus.READY, state.status)
            assertEquals(listOf("L2", "L1"), state.links.map { it.id })
        }

    @Test
    fun `a share with friends whose answer was lost is read again`() =
        runTest {
            loaded()
            val per = Wire.share("F2", "friend", friend = Triple(14, "Per", "per"))
            api.makeReply = {
                api.sharesReply = { Reply(200, Wire.sharesBody(per, link, friendShare, everyShare)) }
                Reply(0)
            }
            assertFalse(model.makeForFriends(FriendsForm(every = false, friends = listOf(14), hideEndsM = 200, gpx = false)))
            assertEquals(listOf("F2", "F1", "E1"), state.friends.map { it.id })
            assertEquals(listOf("L1"), state.links.map { it.id })
            assertEquals(ShareNotice.UNCERTAIN, state.notice)
            assertEquals(ShareFocus.FriendsMake, state.focus)
        }

    @Test
    fun `a change whose answer was lost shows what the share is now, and the focus is where it can be`() =
        runTest {
            loaded()
            val changed = Wire.share("F1", "friend", hide = 0, gpx = false, friend = Triple(12, "Ola", "ola"))
            api.changeReply = {
                api.sharesReply = { Reply(200, Wire.sharesBody(link, changed, everyShare)) }
                Reply(0)
            }
            assertFalse(model.change("F1", 0, false))
            assertEquals(0, state.friends.first { it.id == "F1" }.hideEndsM)
            assertEquals(ShareNotice.UNCERTAIN, state.notice)
            assertEquals(ShareFocus.EditSave("F1"), state.focus)

            // Withdrawn on another device meanwhile: there is no Save to go back to.
            api.changeReply = {
                api.sharesReply = { Reply(200, Wire.sharesBody(link, everyShare)) }
                Reply(0)
            }
            model.change("F1", 500, false)
            assertEquals(listOf("E1"), state.friends.map { it.id })
            assertEquals(ShareFocus.FriendsTitle, state.focus)
        }

    @Test
    fun `a withdrawal whose answer was lost shows whether the share is there, and a link that is gone is not offered`() =
        runTest {
            loaded()
            api.makeReply = { Reply(201, Wire.sharesBody(Wire.share("L2", "link", code = "AbcdefghijklmnopqrstuV"))) }
            model.make(ShareDefaults(200, false, 30))
            assertEquals("L2", state.made?.id)
            api.withdrawReply = {
                api.sharesReply = { Reply(200, Wire.sharesBody(link, friendShare)) }
                Reply(0)
            }
            model.withdraw("L2")
            assertEquals(listOf("L1"), state.links.map { it.id })
            assertNull(state.made)
            assertEquals(ShareNotice.UNCERTAIN, state.notice)
            assertEquals(ShareFocus.LinksTitle, state.focus)

            api.withdrawReply = { Reply(503) }
            model.withdraw("F1")
            assertEquals("not withdrawn", listOf("F1"), state.friends.map { it.id })
            assertEquals(ShareNotice.UNCERTAIN, state.notice)
            assertEquals(ShareFocus.Withdraw("F1"), state.focus)
        }

    @Test
    fun `a sheet that is closed while the shares are read again stays closed`() =
        runTest {
            loaded()
            api.makeReply = { Reply(0) }
            val hold = CompletableDeferred<Unit>()
            api.holdShares = hold
            val first = launch { model.make(ShareDefaults(200, false, 30)) }
            advanceUntilIdle()
            model.reset()
            hold.complete(Unit)
            first.join()
            assertEquals(SharesState(), state)
        }

    @Test
    fun `an account that went while the answer was out is not asked about again, and a 401 to the second look is passed on`() =
        runTest {
            var login: String? = "tok-a1"
            val refusals = mutableListOf<String>()
            val sheet = SharesModel(api, { login }, UUID, { token, _ -> refusals += token })
            api.sharesReply = { Reply(200, Wire.sharesBody(link)) }
            sheet.load()
            api.makeReply = {
                login = null
                Reply(0)
            }
            sheet.make(ShareDefaults(200, false, 30))
            assertEquals(1, reads)

            login = "tok-a1"
            sheet.load()
            api.makeReply = {
                api.sharesReply = { Reply(401) }
                Reply(0)
            }
            sheet.make(ShareDefaults(200, false, 30))
            assertEquals(listOf("tok-a1"), refusals)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // One at a time, and a sheet that was closed

    @Test
    fun `a second press while one request is out is not sent`() =
        runTest {
            loaded()
            val hold = CompletableDeferred<Unit>()
            api.holdMake = hold
            api.makeReply = { Reply(201, Wire.sharesBody(Wire.share("L2", "link", code = "AbcdefghijklmnopqrstuV"))) }
            val first = launch { model.make(ShareDefaults(200, false, 30)) }
            advanceUntilIdle()
            assertTrue(state.working)
            assertNull(model.make(ShareDefaults(200, false, 30)))
            hold.complete(Unit)
            advanceUntilIdle()
            first.join()
            assertEquals(1, api.made.size)
        }

    @Test
    fun `an answer that arrives after the sheet was closed writes nothing`() =
        runTest {
            loaded()
            val hold = CompletableDeferred<Unit>()
            api.holdMake = hold
            api.makeReply = { Reply(201, Wire.sharesBody(Wire.share("L2", "link", code = "AbcdefghijklmnopqrstuV"))) }
            val first = launch { model.make(ShareDefaults(200, false, 30)) }
            advanceUntilIdle()
            model.reset()
            hold.complete(Unit)
            advanceUntilIdle()
            first.join()
            assertEquals(SharesState(), state.copy(defaults = SharesModel.CONTRACT_DEFAULTS))
            assertEquals(emptyList<Share>(), state.links)
        }

    @Test
    fun `a signed out person asks nothing`() =
        runTest {
            val out = SharesModel(api, { null }, UUID)
            out.load()
            assertEquals(SharesStatus.FAILED, out.state.value.status)
            assertEquals(emptyList<String>(), api.calls)
        }
}
