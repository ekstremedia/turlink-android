package no.turlink.app.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import no.turlink.app.account.LoopbackHttpServer
import no.turlink.app.account.ScriptedAnswer
import no.turlink.app.network.ApiHttp
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList

/** What the one way onto the wire does with an answer that goes wrong while it is read. */
class ApiCallerTest {
    /** What got out of a thread: on Android that ends the process, and a walk being recorded with it. */
    private val escaped = CopyOnWriteArrayList<Throwable>()
    private var before: Thread.UncaughtExceptionHandler? = null

    @Before
    fun watch() {
        before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, thrown -> escaped += thrown }
    }

    @After
    fun restore() = Thread.setDefaultUncaughtExceptionHandler(before)

    /** One call whose body throws [thrown] as it is read. */
    private fun callThatThrows(thrown: Throwable): Reply =
        LoopbackHttpServer().use { server ->
            server.answer = ScriptedAnswer(200, "{}")
            val client =
                ApiHttp
                    .client()
                    .newBuilder()
                    .addInterceptor { chain ->
                        val failing =
                            object : ForwardingSource(Buffer()) {
                                override fun read(
                                    sink: Buffer,
                                    byteCount: Long,
                                ): Long = throw thrown
                            }
                        chain
                            .proceed(chain.request())
                            .newBuilder()
                            .body(failing.buffer().asResponseBody("application/json".toMediaType(), -1L))
                            .build()
                    }.build()
            val caller = ApiCaller(server.url, "1.0", Dispatchers.IO, client)
            runBlocking { withTimeout(5_000) { caller.call("GET", "/warnings", token = null) } }
        }

    @Test
    fun `an answer that runs out of memory or of stack as it is read is a failed read, not the end of the process`() {
        for (thrown in listOf(OutOfMemoryError("made up"), StackOverflowError("made up"))) {
            assertEquals(Reply(0), callThatThrows(thrown))
        }
        Thread.sleep(100)
        assertTrue("$escaped", escaped.isEmpty())
    }

    @Test
    fun `a cancellation while an answer is read stays a cancellation`() {
        class Stopped : CancellationException()
        val got = runCatching { callThatThrows(Stopped()) }.exceptionOrNull()

        assertTrue("$got", got is Stopped)
    }
}
