package no.turlink.app.network

import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Which requests the app's one client sends again by itself (D10, D15): a read on a connection the server has left, and no other. */
class ApiHttpTest {
    private val calls = ApiHttp.calls()

    private fun get(server: LoopbackHttpServer) = calls.newCall(Request.Builder().url("${server.url}/routes").build())

    private fun post(server: LoopbackHttpServer) =
        calls.newCall(
            Request
                .Builder()
                .url("${server.url}/login")
                .post("{}".toRequestBody())
                .build(),
        )

    /** So many reads at once, each on a connection of its own, which the app then keeps and the server has left. */
    private fun leave(
        server: LoopbackHttpServer,
        connections: Int,
    ) {
        server.answer = ScriptedAnswer(200, "{}", leaves = true)
        val done = CountDownLatch(connections)
        repeat(connections) {
            get(server).enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) = Unit

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        response.use { it.body?.string() }
                        done.countDown()
                    }
                },
            )
        }
        assertTrue("the first reads were not answered", done.await(5, TimeUnit.SECONDS))
        // The server's goodbye is on its way.
        Thread.sleep(100)
    }

    @Test
    fun `a read finds its way past every connection the server has left`() {
        for (connections in 1..3) {
            LoopbackHttpServer().use { server ->
                leave(server, connections)
                server.answer = ScriptedAnswer(200, "{}")

                get(server).execute().use { assertEquals(200, it.code) }
                assertEquals(connections + 1, server.requests.size)
            }
        }
    }

    @Test
    fun `nothing but a read is sent again`() {
        LoopbackHttpServer().use { server ->
            server.answer = ScriptedAnswer(200, reset = true)
            val got = runCatching { post(server).execute().close() }

            assertTrue("$got", got.exceptionOrNull() is IOException)
            assertEquals(1, server.requests.size)
        }
    }

    @Test
    fun `a read that a new connection fails is told, and not asked for ever`() {
        LoopbackHttpServer().use { server ->
            server.answer = ScriptedAnswer(200, reset = true)
            val got = runCatching { get(server).execute().close() }

            assertTrue("$got", got.exceptionOrNull() is IOException)
            assertEquals(1, server.requests.size)
        }
    }

    @Test
    fun `no redirect is followed, by a read or by anything else`() {
        LoopbackHttpServer().use { server ->
            server.answer = ScriptedAnswer(302, headers = mapOf("Location" to "${server.url}/elsewhere"))
            for (call in listOf(get(server), post(server))) call.execute().use { assertEquals(302, it.code) }
            assertEquals(listOf("/routes", "/login"), server.requests.map { it.path })
        }
    }
}
