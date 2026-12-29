package no.turlink.app.stats

import kotlinx.coroutines.runBlocking
import no.turlink.app.recording.Owners
import no.turlink.app.sync.Login
import no.turlink.app.sync.LoginSource
import no.turlink.app.sync.Reply
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** GET stats and stats/months/{month}. Offline copies belong only to the requesting account (R23, R24). */
class StatsReaderTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val first = Login("synthetic-first", Owners.account(1))
    private val second = Login("synthetic-second", Owners.account(2))
    private var active: Login? = first
    private val files = StatsFiles { folder.root }
    private val requests = mutableListOf<String>()
    private var reply = Reply(0)
    private var beforeReply: () -> Unit = {}

    private fun reader(storage: StatsFiles = files) =
        StatsReader(LoginSource { active }, storage) { token, path ->
            assertTrue(token == active?.token)
            requests += path
            beforeReply()
            reply
        }

    private fun overview(kcal: Int = 12): JSONObject =
        JSONObject(
            """
            {"days":[["2025-12-31",[400,300,600,2,14],1,[1,1,1]],["2026-01-01",[300,260,null,0,$kcal],1,[1,0,1]]],
              "months":{},"coverage":{"all":[2,1,2]},"unfinished":null,
              "records":{"distance":null,"height":null,"steps":null,"climb":null,"streak":null}}
            """.trimIndent(),
        )

    private fun detail(month: String): JSONObject = JSONObject("""{"month":"$month","days":{}}""")

    @Test
    fun `overview and detail survive a restart offline and never store the login credential`() =
        runBlocking {
            val online = reader()
            reply = Reply(200, overview())
            val fresh = online.overview(first.owner)
            assertFalse(fresh.offline)
            assertEquals(parseOverview(overview()), fresh.value)
            reply = Reply(200, detail("2026-01"))
            val month = online.month(first.owner, "2026-01")
            assertEquals(Detail("2026-01", emptyMap()), month.value)
            assertEquals(listOf("/stats", "/stats/months/2026-01"), requests)
            assertTrue(
                folder.root
                    .walk()
                    .filter { it.isFile }
                    .none { first.token in it.readText() },
            )
            val restarted = reader(StatsFiles { folder.root })
            reply = Reply(0)
            assertEquals(fresh.copy(offline = true), restarted.overview(first.owner))
            assertEquals(month.copy(offline = true), restarted.month(first.owner, "2026-01"))
            assertNull(restarted.month(first.owner, "2025-12").value)
        }

    @Test
    fun `a server refusal never grants the fallback and a missing endpoint is distinct`() =
        runBlocking {
            val reader = reader()
            reply = Reply(200, overview())
            reader.overview(first.owner)
            for (status in listOf(401, 403, 404, 412, 422, 429)) {
                reply = Reply(status, overview())
                val result = reader.overview(first.owner)
                assertNull(result.value)
                assertFalse(result.offline)
                assertEquals(status == 404, result.unavailable)
            }
        }

    @Test
    fun `a lost or malformed response cannot replace the last good answer`() =
        runBlocking {
            val reader = reader()
            reply = Reply(200, overview())
            val expected = reader.overview(first.owner).copy(offline = true)
            for (failure in listOf(Reply(200, JSONObject()), Reply(200), Reply(503), Reply(0))) {
                reply = failure
                assertEquals(expected, reader.overview(first.owner))
            }
            reply = Reply(200, detail("2025-12"))
            assertNull(reader.month(first.owner, "2026-01").value)
            reply = Reply(0)
            assertNull(reader.month(first.owner, "2026-01").value)
        }

    @Test
    fun `an invalid month is never used in either a request path or a file name`() {
        for (key in listOf("../2026", "2026-13", "2026-1", "2026-01-01", "2026/01")) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { reader().month(first.owner, key) } }
        }
        assertTrue(requests.isEmpty())
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test
    fun `a change to a daily value invalidates that month's offline readings only`() =
        runBlocking {
            val reader = reader()
            reply = Reply(200, overview())
            reader.overview(first.owner)
            for (month in listOf("2025-12", "2026-01")) {
                reply = Reply(200, detail(month))
                reader.month(first.owner, month)
            }
            reply = Reply(200, overview(kcal = 25))
            reader.overview(first.owner)
            reply = Reply(0)
            assertEquals(
                25L,
                reader
                    .overview(first.owner)
                    .value
                    ?.days
                    ?.last()
                    ?.values
                    ?.calories,
            )
            assertNull(reader.month(first.owner, "2026-01").value)
            assertEquals("2025-12", reader.month(first.owner, "2025-12").value?.month)
        }

    @Test
    fun `an absent or different login can neither request nor read the first account's numbers`() =
        runBlocking {
            val reader = reader()
            reply = Reply(200, overview())
            reader.overview(first.owner)
            active = null
            assertNull(reader.overview(first.owner).value)
            active = second
            assertNull(reader.overview(first.owner).value)
            assertEquals(listOf("/stats"), requests)
            reply = Reply(0)
            assertNull(reader.overview(second.owner).value)
            reply = Reply(200, overview(kcal = 25))
            reader.overview(second.owner)
            files.forget(first.owner)
            reply = Reply(0)
            assertEquals(
                25L,
                reader
                    .overview(second.owner)
                    .value
                    ?.days
                    ?.last()
                    ?.values
                    ?.calories,
            )
            active = first
            assertNull(reader.overview(first.owner).value)
        }

    @Test
    fun `a late reply after login replacement, account deletion or device wipe leaves no copy`() =
        runBlocking {
            val reader = reader()
            reply = Reply(200, overview())
            beforeReply = { active = Login("synthetic-replacement", first.owner) }
            assertNull(reader.overview(first.owner).value)
            beforeReply = { files.forget(first.owner) }
            assertNull(reader.overview(first.owner).value)
            beforeReply = files::shut
            assertNull(reader.overview(first.owner).value)
            assertTrue(folder.root.listFiles()!!.isEmpty())
        }

    @Test
    fun `a broken file is a miss and a disk that cannot be written still shows live data`() =
        runBlocking {
            val client = reader()
            reply = Reply(200, overview())
            val fresh = client.overview(first.owner)
            val saved = folder.root.walk().single { it.isFile }
            reply = Reply(0)
            for (bad in listOf("", "{", "{}")) {
                saved.writeText(bad)
                assertNull(client.overview(first.owner).value)
            }
            val blocked = File(folder.root, "blocked").also { it.writeText("") }
            reply = Reply(200, overview())
            assertEquals(fresh, reader(StatsFiles { blocked }).overview(first.owner))
            assertEquals(fresh, reader(StatsFiles { null }).overview(first.owner))
        }
}
