package no.turlink.app.routes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import no.turlink.app.recording.Owners
import no.turlink.app.recording.Zone
import no.turlink.app.sync.Login
import no.turlink.app.sync.Reply
import no.turlink.app.trips.LonLatPoint
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** A walker's report of a route (`docs/map-screen.md`, "The preview"; `docs/app-api.md`, "Report a route and read observations"). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RouteReportingTest {
    private val app = FakeReports()
    private val mari = app.mari
    private val other = Owners.account(2)
    private val today = app.today()
    private val route = RouteVersion("a", "4")
    private val another = RouteVersion("b", "4")

    private fun TestScope.reporting() =
        RouteReporting(app, this).apply {
            setOwner(mari)
            look(route)
        }

    /** One with [text] written, ready to go. */
    private fun TestScope.written(text: String = "Et tre ligger over stien.") =
        reporting().apply {
            write(route)
            type(text)
        }

    private val RouteReporting.draft get() = state.value.draft

    @Test
    fun `what is written is sent once, in the version that was on the screen, and thanked for`() =
        runTest {
            val reports = written("  Et tre ligger over stien.\n")
            reports.choose(ReportKind.OBSTRUCTION)
            reports.seen(LocalDate.of(2026, 7, 12))
            app.gate = CompletableDeferred()
            reports.send()
            reports.send()
            runCurrent()
            assertTrue(reports.draft!!.sending)
            app.gate!!.complete(Unit)
            runCurrent()
            val (token, said) = app.sent.single()
            assertEquals("tok", token)
            assertEquals(
                mapOf(
                    "route_id" to "a",
                    "revision" to "4",
                    "category" to "obstruction",
                    "audience" to "walkers",
                    "message" to "Et tre ligger over stien.",
                    "observed_on" to "2026-07-12",
                    "locale" to "nn",
                ),
                said.keys().asSequence().associateWith(said::get),
            )
            assertEquals(ReportingState(thanked = route), reports.state.value)
        }

    @Test
    fun `the next press on the map marks the place, and only that one`() =
        runTest {
            val reports = written()
            assertFalse("not asked for", reports.place(LonLatPoint(10.0, 60.0)))
            reports.pick(true)
            assertFalse("it waits for the place", reports.draft!!.ready)
            assertTrue(reports.place(LonLatPoint(10.0, 60.0)))
            assertFalse(reports.place(LonLatPoint(11.0, 61.0)))
            assertEquals(LonLatPoint(10.0, 60.0), reports.draft!!.pin)
            reports.send()
            runCurrent()
            assertEquals(
                10.0,
                app.sent
                    .single()
                    .second
                    .getDouble("lon"),
                0.0,
            )
            assertEquals(
                60.0,
                app.sent
                    .single()
                    .second
                    .getDouble("lat"),
                0.0,
            )
        }

    @Test
    fun `a place in a hidden zone never leaves the phone, nor any place while the zones cannot be read`() =
        runTest {
            val reports = written()
            reports.pick(true)
            reports.place(LonLatPoint(10.0, 60.0))
            listOf(listOf(Zone(1, 60.0, 10.0, 200.0, shiftBearing = 0.0, shiftFraction = 0.2)), null).forEach {
                app.zones = it
                reports.send()
                runCurrent()
                assertEquals(ReportTrouble.HIDDEN, reports.draft!!.trouble)
            }
            assertEquals(emptyList<Any>(), app.sent)
            // Without the place it may go, and what was wrong is no longer said.
            reports.unpin()
            assertNull(reports.draft!!.trouble)
            reports.send()
            runCurrent()
            assertFalse(
                app.sent
                    .single()
                    .second
                    .has("lat"),
            )
        }

    @Test
    fun `nothing marks a place for a panel that is not there`() =
        runTest {
            val reports = written()
            reports.pick(true)
            reports.look(null)
            assertFalse(reports.place(LonLatPoint(10.0, 60.0)))
            reports.look(route)
            assertFalse("and it has to be asked for again", reports.place(LonLatPoint(10.0, 60.0)))
        }

    @Test
    fun `a step back does not lose what is written, and another route begins anew`() =
        runTest {
            val reports = written()
            reports.look(null)
            reports.look(route)
            reports.write(route)
            assertEquals("Et tre ligger over stien.", reports.draft!!.text)
            reports.look(another)
            reports.write(another)
            assertEquals(ReportDraft(another, today), reports.draft)
        }

    @Test
    fun `a route that has changed keeps what is written about it, to be sent of the version that is opened then`() =
        runTest {
            val reports = written()
            val newer = route.copy(revision = "5")
            reports.choose(ReportKind.DANGER)
            reports.seen(LocalDate.of(2026, 7, 12))
            reports.pick(true)
            reports.place(LonLatPoint(10.0, 60.0))
            app.reply = Reply(409)
            reports.send()
            runCurrent()
            assertEquals(ReportTrouble.CHANGED, reports.draft!!.trouble)
            val held = reports.draft!!
            // As it says: open it again.
            reports.look(null)
            reports.look(newer)
            assertEquals(held.copy(of = newer, trouble = null), reports.draft)
            reports.write(newer)
            assertEquals("the same one goes on", held.copy(of = newer, trouble = null), reports.draft)
            app.reply = Reply(201)
            reports.send()
            runCurrent()
            assertEquals(
                "5",
                app.sent
                    .last()
                    .second
                    .getString("revision"),
            )
        }

    @Test
    fun `what was on its way when the newer version was opened is there too, once it has failed`() =
        runTest {
            val reports = written()
            val newer = route.copy(revision = "5")
            app.gate = CompletableDeferred()
            app.reply = Reply(409)
            reports.send()
            runCurrent()
            reports.look(newer)
            assertEquals("the answer is of what was sent", route, reports.draft!!.of)
            app.gate!!.complete(Unit)
            runCurrent()
            reports.write(newer)
            assertEquals(newer to "Et tre ligger over stien.", reports.draft!!.let { it.of to it.text })
            assertNull(reports.draft!!.trouble)
        }

    @Test
    fun `it says why it did not go, and what is written is still there`() =
        runTest {
            val reports = written()
            mapOf(
                404 to ReportTrouble.CHANGED,
                409 to ReportTrouble.CHANGED,
                412 to ReportTrouble.CHANGED,
                422 to ReportTrouble.FAILED,
                429 to ReportTrouble.FAILED,
                500 to ReportTrouble.FAILED,
                0 to ReportTrouble.FAILED,
            ).forEach { (status, why) ->
                app.reply = Reply(status)
                reports.send()
                runCurrent()
                assertEquals("$status", why, reports.draft!!.trouble)
                assertTrue("$status", reports.draft!!.ready)
            }
        }

    @Test
    fun `a login that is refused is passed on`() =
        runTest {
            val reports = written()
            app.reply = Reply(401, JSONObject().put("message", "api.error.account_deleted"))
            reports.send()
            runCurrent()
            assertEquals(listOf(mari to true), app.refusals)
        }

    @Test
    fun `an old login that is refused late does not end the new one of the same person`() =
        runTest {
            val reports = written()
            app.gate = CompletableDeferred()
            app.reply = Reply(401)
            reports.send()
            runCurrent()
            reports.setOwner(Owners.GUEST)
            app.login = Login("a newer one", mari)
            reports.setOwner(mari)
            app.gate!!.complete(Unit)
            runCurrent()
            assertEquals(emptyList<Any>(), app.refusals)
        }

    @Test
    fun `nothing is sent under another login, while a walk is recorded, or where that cannot be told`() =
        runTest {
            val reports = written()

            fun refused(why: String) {
                reports.send()
                runCurrent()
                assertEquals(why, ReportTrouble.FAILED, reports.draft!!.trouble)
                assertEquals(why, emptyList<Any>(), app.sent)
            }
            app.login = Login("theirs", other)
            refused("another's")
            app.login = null
            refused("nobody's")
            app.login = Login("tok", mari)
            app.walking = true
            refused("a walk")
            app.walking = null
            refused("not known")
        }

    @Test
    fun `what one account wrote is gone with it, also when it was on its way`() =
        runTest {
            val reports = written()
            reports.pick(true)
            reports.place(LonLatPoint(10.0, 60.0))
            app.duringZones = { reports.setOwner(other) }
            reports.send()
            runCurrent()
            assertEquals(emptyList<Any>(), app.sent)
            assertEquals(ReportingState(), reports.state.value)
        }

    @Test
    fun `a report on its way goes on when another route is written about, and changes nothing there`() =
        runTest {
            val reports = written()
            app.gate = CompletableDeferred()
            reports.send()
            runCurrent()
            reports.look(another)
            reports.write(another)
            app.gate!!.complete(Unit)
            runCurrent()
            assertEquals(1, app.sent.size)
            assertEquals(ReportingState(ReportDraft(another, today)), reports.state.value)
        }

    @Test
    fun `while it is on its way nothing of it can be changed or given up`() =
        runTest {
            val reports = written()
            app.gate = CompletableDeferred()
            reports.send()
            runCurrent()
            val going = reports.draft
            reports.type("noe annet")
            reports.pick(true)
            reports.cancel()
            assertEquals(going, reports.draft)
            app.gate!!.complete(Unit)
        }

    @Test
    fun `the thanks stands while its panel goes, and is not there when it is opened again`() =
        runTest {
            val reports = written()
            app.gate = CompletableDeferred()
            reports.send()
            runCurrent()
            reports.look(another)
            app.gate!!.complete(Unit)
            runCurrent()
            assertEquals("answered after the panel was left", ReportingState(), reports.state.value)

            reports.look(route)
            reports.write(route)
            reports.type("Nytt")
            reports.send()
            runCurrent()
            assertEquals(route, reports.state.value.thanked)
            reports.look(null)
            assertEquals("the panel is still on its way out", route, reports.state.value.thanked)
            reports.look(route)
            assertNull(reports.state.value.thanked)
        }

    @Test
    fun `whoever has more to tell begins another report, and the thanks goes`() =
        runTest {
            val reports = written()
            reports.send()
            runCurrent()
            reports.write(route)
            assertEquals(ReportingState(ReportDraft(route, today)), reports.state.value)
        }

    @Test
    fun `it holds 2000 characters as the server counts them, and no day the server refuses`() =
        runTest {
            val reports = written("🌲".repeat(2_001))
            assertEquals(2_000, reports.draft!!.text.let { it.codePointCount(0, it.length) })
            reports.seen(today.plusDays(1))
            assertEquals(today, reports.draft!!.seenOn)
            reports.seen(LocalDate.of(1899, 12, 31))
            assertEquals(LocalDate.of(1900, 1, 1), reports.draft!!.seenOn)
            reports.type(" \n ")
            assertFalse("nothing is written", reports.draft!!.ready)
        }

    @Test
    fun `giving it up drops the words and the place`() =
        runTest {
            val reports = written()
            reports.cancel()
            assertEquals(ReportingState(), reports.state.value)
        }

    private val hidden = listOf(Zone(1, 60.0, 10.0, 200.0, shiftBearing = 0.0, shiftFraction = 0.2))
    private val point = LonLatPoint(10.0, 60.0)

    @Test
    fun `private photos travel as ordered reservations only and a deliberate retry reuses them`() =
        runTest {
            val reports = written()
            reports.privateOnly(true)
            reports.attach(reports.draft!!, 3) { ReportPhoto(byteArrayOf(it.toByte()), point) }
            runCurrent()
            reports.remove(reports.draft!!.photos[1])
            reports.close()
            reports.write(route)
            app.reply = Reply(503)
            reports.send()
            runCurrent()
            assertEquals(listOf(0, 2), app.uploads.map { it.single().toInt() })
            val body = app.sent.single().second
            assertEquals("turlink", body.getString("audience"))
            assertFalse(body.has("lon") || body.has("lat") || body.has("image"))
            val ids = body.getJSONArray("photo_ids")
            assertEquals(2, ids.length())
            assertEquals("12000000-0000-4000-8000-000000000001", ids.getString(0))
            assertEquals("12000000-0000-4000-8000-000000000002", ids.getString(1))
            app.reply = Reply(201)
            reports.send()
            runCurrent()
            assertEquals(2, app.uploads.size)
            assertEquals(
                ids.toString(),
                app.sent
                    .last()
                    .second
                    .getJSONArray("photo_ids")
                    .toString(),
            )
            assertNull(reports.draft)
        }

    @Test
    fun `the picker cannot overfill a draft or deliver its pictures to a different account`() =
        runTest {
            val reports = written()
            val gate = CompletableDeferred<Unit>()
            reports.attach(reports.draft!!, 4) { error("no file should be read") }
            assertEquals(ReportTrouble.LIMIT, reports.draft!!.trouble)
            reports.attach(reports.draft!!, 1) {
                gate.await()
                ReportPhoto(byteArrayOf(1), null)
            }
            runCurrent()
            assertFalse(reports.draft!!.ready)
            reports.setOwner(other)
            reports.write(route)
            gate.complete(Unit)
            runCurrent()
            assertTrue(reports.draft!!.photos.isEmpty())
            assertTrue(app.uploads.isEmpty())
        }

    @Test
    fun `hidden or unreadable zones prevent attaching a geotagged picture`() =
        runTest {
            for (zones in listOf(hidden, null)) {
                app.zones = zones
                val reports = written()
                reports.attach(reports.draft!!, 1) { ReportPhoto(byteArrayOf(1), point) }
                runCurrent()
                assertEquals(ReportTrouble.HIDDEN, reports.draft!!.trouble)
                assertTrue(reports.draft!!.photos.isEmpty())
            }
        }

    @Test
    fun `pin and camera zones are rechecked between uploads and before the final report`() =
        runTest {
            for (count in 1..2) {
                for (camera in listOf(true, false)) {
                    app.zones = emptyList()
                    val reports = written()
                    if (!camera) {
                        reports.pick(true)
                        assertTrue(reports.place(point))
                    }
                    reports.attach(reports.draft!!, count) { ReportPhoto(byteArrayOf(1), point.takeIf { camera }) }
                    runCurrent()
                    app.uploads.clear()
                    app.afterUpload = { app.zones = hidden }
                    reports.send()
                    runCurrent()
                    assertEquals(1, app.uploads.size)
                    assertEquals(ReportTrouble.HIDDEN, reports.draft!!.trouble)
                    assertTrue(app.sent.isEmpty())
                }
            }
        }

    @Test
    fun `a replaced login or a recording stops a multi-photo submission`() =
        runTest {
            for (changeLogin in listOf(true, false)) {
                app.login = Login("tok", mari)
                val reports = written()
                reports.attach(reports.draft!!, 2) { ReportPhoto(byteArrayOf(1), null) }
                runCurrent()
                app.uploads.clear()
                app.afterUpload = { if (changeLogin) app.login = Login("new", mari) else app.walking = true }
                reports.send()
                runCurrent()
                assertEquals(1, app.uploads.size)
                assertEquals(ReportTrouble.FAILED, reports.draft!!.trouble)
                assertTrue(app.sent.isEmpty())
            }
        }

    @Test
    fun `bad upload replies never submit and an expired reservation is refreshed on manual retry`() =
        runTest {
            val reports = written()
            reports.choose(ReportKind.PRIVACY)
            reports.privateOnly(false)
            reports.attach(reports.draft!!, 1) { ReportPhoto(byteArrayOf(1), null) }
            runCurrent()
            app.uploadReply = Reply(201, JSONObject().put("id", "../wrong"))
            reports.send()
            runCurrent()
            assertTrue(app.sent.isEmpty())
            app.uploadReply = null
            app.reply = Reply(422)
            reports.send()
            runCurrent()
            assertEquals(
                "turlink",
                app.sent
                    .single()
                    .second
                    .getString("audience"),
            )
            assertEquals(2, app.uploads.size)
            app.reply = Reply(201)
            reports.send()
            runCurrent()
            assertEquals(3, app.uploads.size)
            assertEquals(2, app.sent.size)
            assertNull(reports.draft)
        }
}
