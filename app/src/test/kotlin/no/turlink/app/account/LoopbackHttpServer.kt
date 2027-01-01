package no.turlink.app.account

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** One request as the app sent it. Header names are lower-case. */
data class RecordedRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String,
    /** The query string without the `?`, still percent-encoded as it was sent. */
    val query: String = "",
)

/** What the server answers next. */
data class ScriptedAnswer(
    val status: Int,
    val body: String = "",
    val headers: Map<String, String> = emptyMap(),
    /** Read the request, then reset the connection without answering: a mobile network that drops. */
    val reset: Boolean = false,
    /** Close the connection after the answer without having said so, as a server does with one that nobody has used for a while. */
    val leaves: Boolean = false,
    /** The body of an answer that is not text, in place of [body]. */
    val file: ByteArray? = null,
)

/**
 * A minimal HTTP/1.1 server on the loopback address for unit tests: it records each request and
 * answers whatever [answer] holds, one request per connection.
 *
 * Hand-written on `ServerSocket` because unit tests compile against android.jar, which has neither
 * the JDK's `com.sun.net.httpserver` nor any other server, and a dozen wire tests do not pay for a
 * mock-server library.
 */
class LoopbackHttpServer : AutoCloseable {
    private val socket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())

    /** Every request received, in order. */
    val requests: MutableList<RecordedRequest> = CopyOnWriteArrayList()

    /** The answer to the next request. */
    @Volatile
    var answer = ScriptedAnswer(500)

    /** For multi-step exchanges whose responses depend on the path. */
    @Volatile
    var respond: ((RecordedRequest) -> ScriptedAnswer)? = null

    /** The address to give the client, without a trailing slash. */
    val url: String = "http://127.0.0.1:${socket.localPort}"

    private val server =
        thread(isDaemon = true, name = "loopback-http") {
            while (!socket.isClosed) {
                runCatching { socket.accept().use(::serve) }
            }
        }

    /** Also waits for the thread: on Linux one that is still in `accept` takes one more connection after the socket is closed. */
    override fun close() {
        socket.close()
        server.join(1_000)
    }

    private fun serve(connection: Socket) {
        val input = connection.getInputStream()
        val (method, target) = input.readLine().split(' ')
        val headers =
            generateSequence { input.readLine().takeIf(String::isNotEmpty) }
                .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val body = input.readNBytes(headers["content-length"]?.toInt() ?: 0).toString(Charsets.UTF_8)
        requests += RecordedRequest(method, target.substringBefore('?'), headers, body, target.substringAfter('?', ""))

        val scripted = respond?.invoke(requests.last()) ?: answer
        if (scripted.reset) {
            // A linger of zero sends a reset instead of a polite close.
            connection.setSoLinger(true, 0)
            return
        }
        val payload = scripted.file ?: scripted.body.toByteArray(Charsets.UTF_8)
        val head =
            buildString {
                append("HTTP/1.1 ${scripted.status} Scripted\r\n")
                scripted.headers.forEach { (name, value) -> append("$name: $value\r\n") }
                // A 204 has no body and no length.
                if (scripted.status != 204) append("Content-Length: ${payload.size}\r\n")
                if (!scripted.leaves) append("Connection: close\r\n")
                append("\r\n")
            }
        connection.getOutputStream().apply {
            write(head.toByteArray(Charsets.ISO_8859_1))
            write(payload)
            flush()
        }
    }

    /** One CRLF-terminated line of the request head, without the line end. */
    private fun InputStream.readLine(): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val byte = read()
            if (byte == -1 || byte == '\n'.code) break
            if (byte != '\r'.code) line.write(byte)
        }
        return line.toString(Charsets.ISO_8859_1)
    }
}
