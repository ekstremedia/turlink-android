package no.turlink.app.social

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import no.turlink.app.sync.Reply
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The friends screen's rules (`docs/app-api.md`, "Friends and blocks"; `docs/map-screen.md` R29 and the web's 7c), driven with a fake
 * server: one lookup and one refusal with no reason kept apart, the rows' own buttons, the status line, and what a press that is still
 * on its way may do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FriendsModelTest {
    private val api = FakeSocialApi()
    private var login: String? = "tok-a1"
    private var gone = 0
    private val model = FriendsModel(api, { login }, { gone++ })

    /** The friendships as the state has them now. */
    private val rows get() = model.state.value.friendships

    private val ola = Friendship(12, FriendshipState.ACCEPTED, Direction.INCOMING, "Ola", "ola")
    private val pending = Friendship(13, FriendshipState.PENDING, Direction.INCOMING, "Kari", "kari")
    private val kari = pending.copy(state = FriendshipState.ACCEPTED)
    private val sent = Friendship(14, FriendshipState.PENDING, Direction.OUTGOING, "Per", "per")

    private fun listed(vararg items: Friendship) {
        api.friendsReply = {
            Reply(
                200,
                Wire.friendsBody(
                    *items
                        .map {
                            Wire.friendship(it.id, it.username, it.name, it.state.name.lowercase(), it.direction.name.lowercase())
                        }.toTypedArray(),
                ),
            )
        }
    }

    // ----------------------------------------------------------------------------------------------------------------
    // Reading

    @Test
    fun `load reads the friendships and the blocks and counts the requests that came`() =
        runTest {
            listed(ola, pending, sent)
            api.blocksReply = { Reply(200, Wire.blocksBody(3 to "troll")) }
            model.load()
            val state = model.state.value
            assertEquals(FriendsStatus.READY, state.status)
            assertEquals(listOf(12, 13, 14), state.friendships.map { it.id })
            assertEquals(listOf(Blocked(3, "troll", "troll")), state.blocks)
            assertEquals("only an incoming request waits for an answer", 1, state.requestsWaiting)
            assertEquals(listOf("tok-a1"), api.tokens.distinct())
        }

    @Test
    fun `a list that cannot be read is a failure the screen can retry, and a signed out person asks nothing`() =
        runTest {
            api.friendsReply = { Reply(0) }
            model.load()
            assertEquals(FriendsStatus.FAILED, model.state.value.status)
            login = null
            api.calls.clear()
            model.load()
            assertEquals("no login, no request", emptyList<String>(), api.calls)
            assertEquals(FriendsStatus.FAILED, model.state.value.status)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // One lookup, one refusal

    @Test
    fun `the five reasons a name cannot be asked leave one and the same state`() =
        runTest {
            listed(ola)
            model.load()
            val before = model.state.value
            val names = listOf("nobody_here", "a1", "blockedyou", "youblocked", "notaccepting")
            val states =
                names.map { name ->
                    api.askReply = { Wire.unavailable() }
                    assertEquals(Outcome.REFUSED, model.ask(name))
                    model.state.value
                }
            states.forEach { assertEquals(states.first(), it) }
            assertEquals("api.error.friend_unavailable", states.first().error)
            assertNull("the field's refusal is not a status line", states.first().notice)
            assertEquals("nothing was added", before.friendships, states.first().friendships)
            assertEquals(before.blocks, states.first().blocks)
        }

    @Test
    fun `a reason that a server put in the body is never kept or shown`() =
        runTest {
            api.askReply = { Wire.unavailable() }
            model.ask("plain")
            val plain = model.state.value
            api.askReply = {
                Reply(
                    422,
                    JSONObject()
                        .put("message", "api.error.friend_unavailable")
                        .put("errors", JSONObject().put("username", JSONArray(listOf("api.error.friend_unavailable"))))
                        .put("reason", "blocked")
                        .put("blocked_by", "you")
                        .put("accepts_requests", false),
                )
            }
            model.ask("chatty")
            assertEquals(plain, model.state.value)
        }

    @Test
    fun `a name of the wrong shape and the hourly limit are said in the field as the server's keys`() =
        runTest {
            api.askReply = {
                Reply(
                    422,
                    JSONObject()
                        .put("message", "account.error.username_format")
                        .put("errors", JSONObject().put("username", JSONArray(listOf("account.error.username_format")))),
                )
            }
            assertEquals(Outcome.REFUSED, model.ask("Ø"))
            assertEquals("account.error.username_format", model.state.value.error)
            api.askReply = { Reply(429, JSONObject().put("message", "account.error.throttled")) }
            assertEquals(Outcome.REFUSED, model.ask("again"))
            assertEquals("account.error.throttled", model.state.value.error)
        }

    @Test
    fun `an empty name is not asked at all and the lookup is not spent`() =
        runTest {
            assertEquals(Outcome.REFUSED, model.ask("   "))
            assertEquals(emptyList<String>(), api.calls)
            assertEquals("account.error.username_required", model.state.value.error)
        }

    @Test
    fun `asking says what happened, sent or now friends or already friends`() =
        runTest {
            api.askReply = { Reply(201, JSONObject().put("friendship", Wire.friendship(20, "kari", "Kari", "pending", "outgoing"))) }
            assertEquals(Outcome.DONE, model.ask(" kari "))
            assertTrue(api.calls.contains("ask kari"))
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.REQUEST_SENT, "Kari"), model.state.value.notice)
            assertEquals(20, rows.first().id)

            api.askReply = { Reply(201, JSONObject().put("friendship", Wire.friendship(21, "per", "Per", "accepted", "incoming"))) }
            model.ask("per")
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.NOW_FRIENDS, "Per"), model.state.value.notice)

            api.askReply = { Reply(200, JSONObject().put("friendship", Wire.friendship(21, "per", "Per", "accepted", "incoming"))) }
            model.ask("per")
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.ALREADY, "Per"), model.state.value.notice)
            assertEquals("the same friendship is not listed twice", 1, rows.count { it.id == 21 })
        }

    // ----------------------------------------------------------------------------------------------------------------
    // The rows

    @Test
    fun `a row has Block on a request that came and on a friend and never on a request that went`() {
        assertEquals(listOf(FriendAction.ACCEPT, FriendAction.DECLINE, FriendAction.BLOCK), FriendActions.of(pending))
        assertEquals(listOf(FriendAction.CANCEL), FriendActions.of(sent))
        assertEquals(listOf(FriendAction.REMOVE, FriendAction.BLOCK), FriendActions.of(ola))
    }

    @Test
    fun `accepting makes the row a friend, and a request that is gone leaves the list`() =
        runTest {
            listed(pending)
            model.load()
            api.acceptReply = { Reply(200, JSONObject().put("friendship", Wire.friendship(13, "kari", "Kari", "accepted", "incoming"))) }
            assertEquals(Outcome.DONE, model.accept(pending))
            assertEquals(FriendshipState.ACCEPTED, rows.single().state)
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.NOW_FRIENDS, "Kari"), model.state.value.notice)
            assertEquals(0, model.state.value.requestsWaiting)

            listed(pending, ola)
            model.load()
            // Withdrawn meanwhile.
            api.acceptReply = {
                listed(ola)
                Reply(404)
            }
            assertEquals(Outcome.FAILED, model.accept(pending))
            assertEquals(listOf(ola), model.state.value.friendships)
            assertEquals(FriendsNotice.Uncertain, model.state.value.notice)
        }

    @Test
    fun `a request that was accepted though no clear answer came is a friend in the list, and the notice says to look there`() =
        runTest {
            // None, a proxy that broke, an answer that cannot be read, and the 404 of a server that takes no request twice.
            for (answer in listOf(Reply(0), Reply(502), Reply(200), Reply(404))) {
                listed(pending)
                model.load()
                api.acceptReply = {
                    listed(kari)
                    answer
                }
                val statuses = mutableListOf<FriendsStatus>()
                val watching = launch(UnconfinedTestDispatcher(testScheduler)) { model.state.collect { statuses += it.status } }
                assertEquals(Outcome.FAILED, model.accept(pending))
                assertEquals("${answer.status}", listOf(kari), model.state.value.friendships)
                assertEquals("${answer.status}", FriendsNotice.Uncertain, model.state.value.notice)
                assertEquals("the page never says that it loads", setOf(FriendsStatus.READY), statuses.toSet())
                watching.cancel()
            }
        }

    @Test
    fun `with the list lost too the row stays, and a second Accept is answered with the friendship`() =
        runTest {
            listed(pending)
            model.load()
            api.acceptReply = { Reply(0) }
            api.friendsReply = { Reply(0) }
            assertEquals(Outcome.FAILED, model.accept(pending))
            assertEquals(listOf(pending), model.state.value.friendships)
            assertEquals("no list was read, so none is pointed at", FriendsNotice.Failed, model.state.value.notice)
            assertEquals(FriendsStatus.READY, model.state.value.status)

            api.acceptReply = { Reply(200, JSONObject().put("friendship", Wire.friendship(13, "kari", "Kari", "accepted", "incoming"))) }
            assertEquals(Outcome.DONE, model.accept(pending))
            assertEquals(listOf(kari), model.state.value.friendships)
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.NOW_FRIENDS, "Kari"), model.state.value.notice)
        }

    @Test
    fun `a request that is gone leaves the list also when that cannot be read again`() =
        runTest {
            listed(pending, ola)
            model.load()
            api.acceptReply = { Reply(404) }
            api.friendsReply = { Reply(0) }
            model.accept(pending)
            assertEquals(listOf(ola), model.state.value.friendships)
            assertEquals(FriendsNotice.Failed, model.state.value.notice)
        }

    @Test
    fun `no other press is sent until the list has been read again`() =
        runTest {
            listed(pending)
            model.load()
            api.acceptReply = { Reply(0) }
            val hold = CompletableDeferred<Unit>()
            api.holdFriends = hold
            val first = launch { model.accept(pending) }
            advanceUntilIdle()
            assertTrue(model.state.value.working)
            assertEquals(Outcome.BUSY, model.accept(pending))
            hold.complete(Unit)
            first.join()
            assertTrue(!model.state.value.working)
            assertEquals(1, api.calls.count { it == "accept 13" })
        }

    @Test
    fun `a clear refusal of Accept reads nothing again`() =
        runTest {
            listed(pending)
            model.load()
            api.acceptReply = { Reply(429, JSONObject().put("message", "account.error.throttled")) }
            assertEquals(Outcome.FAILED, model.accept(pending))
            assertEquals(FriendsNotice.Refused("account.error.throttled"), model.state.value.notice)
            assertEquals(1, api.calls.count { it == "friends" })
        }

    @Test
    fun `a list read again for an account that has gone is not shown, and a 401 to it signs out`() =
        runTest {
            listed(pending)
            model.load()
            api.acceptReply = {
                listed(ola)
                login = "tok-b2"
                Reply(0)
            }
            model.accept(pending)
            assertEquals(listOf(pending), model.state.value.friendships)

            login = "tok-a1"
            api.acceptReply = {
                api.friendsReply = { Reply(401) }
                Reply(0)
            }
            assertEquals(Outcome.SIGNED_OUT, model.accept(pending))
        }

    @Test
    fun `ending is one verb that declines, cancels or removes by what the row is, and a row already gone is done`() =
        runTest {
            listed(ola, pending, sent)
            model.load()
            assertEquals(Outcome.DONE, model.end(pending))
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.DECLINED, "Kari"), model.state.value.notice)
            model.end(sent)
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.CANCELLED, "Per"), model.state.value.notice)
            api.endReply = { Reply(404) }
            assertEquals(Outcome.DONE, model.end(ola))
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.REMOVED, "Ola"), model.state.value.notice)
            assertEquals(emptyList<Friendship>(), model.state.value.friendships)
        }

    @Test
    fun `removing a friend or blocking one tells the device to forget friends' data, and no other press does`() =
        runTest {
            val another = Friendship(15, FriendshipState.ACCEPTED, Direction.OUTGOING, "Lise", "lise")
            listed(ola, another, pending, sent)
            model.load()

            model.end(pending)
            model.end(sent)
            assertEquals("a declined or cancelled request held no friend's trip", 0, gone)

            api.endReply = { Reply(500) }
            assertEquals(Outcome.FAILED, model.end(ola))
            assertEquals("a removal the server did not do changes nothing", 0, gone)

            api.endReply = { Reply(204) }
            assertEquals(Outcome.DONE, model.end(ola))
            assertEquals(1, gone)

            api.blockReply = { Reply(201, Wire.blockBody(5, "lise", "Lise")) }
            assertEquals(Outcome.DONE, model.block(another))
            assertEquals(2, gone)
        }

    @Test
    fun `a friendship the server no longer has is gone too, and a block of a request forgets nothing`() =
        runTest {
            listed(ola, pending)
            model.load()
            api.endReply = { Reply(404) }
            model.end(ola)
            assertEquals(1, gone)

            api.blockReply = { Reply(201, Wire.blockBody(6, "kari", "Kari")) }
            model.block(pending)
            assertEquals("Kari was only a request: no friend's trip was hers to keep", 1, gone)
            val blocks = model.state.value.blocks
            model.unblock(blocks.single())
            assertEquals(1, gone)
        }

    @Test
    fun `a row that could not be ended stays, and says so on the status line`() =
        runTest {
            listed(ola)
            model.load()
            api.endReply = { Reply(500) }
            assertEquals(Outcome.FAILED, model.end(ola))
            assertEquals(listOf(ola), model.state.value.friendships)
            assertEquals(FriendsNotice.Failed, model.state.value.notice)
            assertNull(model.state.value.error)
        }

    @Test
    fun `blocking a row ends the friendship and the requests with that account, and a refusal is the status line's not the field's`() =
        runTest {
            val again = Friendship(30, FriendshipState.PENDING, Direction.OUTGOING, "Ola", "ola")
            listed(ola, again, pending)
            model.load()
            api.blockReply = { Reply(201, Wire.blockBody(5, "ola", "Ola")) }
            assertEquals(Outcome.DONE, model.block(ola))
            assertTrue(api.calls.contains("block ola"))
            assertEquals(listOf(13), rows.map { it.id })
            assertEquals(listOf(Blocked(5, "Ola", "ola")), model.state.value.blocks)
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.BLOCKED, "Ola"), model.state.value.notice)

            api.blockReply = { Reply(429, JSONObject().put("message", "account.error.throttled")) }
            assertEquals(Outcome.FAILED, model.block(pending))
            assertNull("a row's refusal never marks the add field", model.state.value.error)
            assertEquals(FriendsNotice.Refused("account.error.throttled"), model.state.value.notice)
            assertEquals(listOf(13), rows.map { it.id })
        }

    @Test
    fun `unblocking removes the block and brings nothing back`() =
        runTest {
            api.blocksReply = { Reply(200, Wire.blocksBody(3 to "troll")) }
            model.load()
            val blocks = model.state.value.blocks
            val block = blocks.single()
            assertEquals(Outcome.DONE, model.unblock(block))
            assertEquals(emptyList<Blocked>(), model.state.value.blocks)
            assertEquals(FriendsNotice.Done(FriendsNoticeKind.UNBLOCKED, "troll"), model.state.value.notice)
            assertEquals(emptyList<Friendship>(), model.state.value.friendships)
        }

    // ----------------------------------------------------------------------------------------------------------------
    // A press on its way, the login

    @Test
    fun `a second press while one is out is not sent, and the buttons wait`() =
        runTest {
            listed(ola, pending)
            model.load()
            val hold = CompletableDeferred<Unit>()
            api.holdEnd = hold
            val first = launch { model.end(ola) }
            advanceUntilIdle()
            assertTrue(model.state.value.working)
            assertEquals(Outcome.BUSY, model.end(pending))
            hold.complete(Unit)
            advanceUntilIdle()
            first.join()
            assertEquals(1, api.calls.count { it.startsWith("end") })
            assertTrue(!model.state.value.working)
        }

    @Test
    fun `a signed out or refused login is the outcome signed out and changes nothing`() =
        runTest {
            listed(ola)
            model.load()
            api.endReply = { Reply(401, JSONObject().put("message", "api.error.unauthenticated")) }
            assertEquals(Outcome.SIGNED_OUT, model.end(ola))
            assertEquals(listOf(ola), model.state.value.friendships)
            login = null
            api.calls.clear()
            assertEquals(Outcome.SIGNED_OUT, model.ask("kari"))
            assertEquals(emptyList<String>(), api.calls)
        }

    @Test
    fun `a 401 to any press or to a read of the lists is passed on with the token it was made with`() =
        runTest {
            val refusals = mutableListOf<Pair<String, Boolean>>()
            val model = FriendsModel(api, { login }, {}, { token, deleted -> refusals += token to deleted })
            val refused = { message: String -> Reply(401, JSONObject().put("message", message)) }
            val unauthenticated = refused("api.error.unauthenticated")
            api.askReply = { unauthenticated }
            api.acceptReply = { unauthenticated }
            api.endReply = { unauthenticated }
            api.blockReply = { unauthenticated }
            api.unblockReply = { unauthenticated }
            assertEquals(Outcome.SIGNED_OUT, model.ask("kari"))
            assertEquals(Outcome.SIGNED_OUT, model.accept(pending))
            assertEquals(Outcome.SIGNED_OUT, model.end(ola))
            assertEquals(Outcome.SIGNED_OUT, model.block(ola))
            assertEquals(Outcome.SIGNED_OUT, model.unblock(Blocked(3, "Troll", "troll")))
            assertEquals(List(5) { "tok-a1" to false }, refusals)

            refusals.clear()
            api.friendsReply = { unauthenticated }
            model.load()
            api.friendsReply = { Reply(200, Wire.friendsBody()) }
            api.blocksReply = { refused("api.error.account_deleted") }
            model.load()
            assertEquals(listOf("tok-a1" to false, "tok-a1" to true), refusals)

            refusals.clear()
            api.blocksReply = { Reply(500) }
            api.askReply = { Reply(500) }
            model.load()
            model.ask("kari")
            assertEquals("no other answer is a refused login", emptyList<Pair<String, Boolean>>(), refusals)
        }

    @Test
    fun `the notice and the error of the last press are gone when the next begins`() =
        runTest {
            api.askReply = { Wire.unavailable() }
            model.ask("x")
            assertEquals("api.error.friend_unavailable", model.state.value.error)
            api.askReply = { Reply(201, JSONObject().put("friendship", Wire.friendship(20, "kari", "Kari", "pending", "outgoing"))) }
            model.ask("kari")
            assertNull(model.state.value.error)
        }

    @Test
    fun `the focus goes to the field after the add form's refusal, to the status line after a done or failed press, and nowhere else`() =
        runTest {
            api.askReply = { Wire.unavailable() }
            assertEquals(FriendsFocus.ADD_FIELD, FriendsFocusRules.after(model.ask("x")))
            assertEquals("an empty field is the form's refusal too", FriendsFocus.ADD_FIELD, FriendsFocusRules.after(model.ask("  ")))
            assertEquals(FriendsFocus.NOTICE, FriendsFocusRules.after(Outcome.DONE))
            assertEquals(FriendsFocus.NOTICE, FriendsFocusRules.after(Outcome.FAILED))
            assertEquals("a press that was not sent changes nothing", FriendsFocus.NONE, FriendsFocusRules.after(Outcome.BUSY))
            assertEquals("the person is sent to sign in", FriendsFocus.NONE, FriendsFocusRules.after(Outcome.SIGNED_OUT))
        }
}
