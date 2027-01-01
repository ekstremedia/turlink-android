package no.turlink.app.routes

import kotlinx.coroutines.test.runTest
import no.turlink.app.sync.Reply
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The first page decides the options for every cursor of an explicit list search. */
class FinderCompatibilityTest {
    private val api = FakeRoutesApi()
    private var recording = false
    private val client = RouteClient({ api }, "https://turlink.no") { recording }

    private suspend fun request(cursor: String? = null) = client.search(HERE, null, listOf(RouteActivity.WALKING), 50, cursor)

    @Test
    fun `a server that refuses the new field still serves the list and all later pages`() =
        runTest {
            api.searchReply = { if (api.searches.size == 1) Reply(422) else Reply(200, searchBody(emptyList())) }
            assertTrue(request() is RouteOutcome.Ok)
            assertTrue(request("next") is RouteOutcome.Ok)
            assertTrue(request() is RouteOutcome.Ok)
            assertEquals(listOf(true, false, false, false), api.searches.map { it.paths })
        }

    @Test
    fun `no retry once the recorder has taken over`() =
        runTest {
            api.searchReply = {
                recording = true
                Reply(422)
            }
            assertEquals(RouteOutcome.Failed(RouteProblem.RECORDING), request())
            assertEquals(1, api.searches.size)
        }
}
