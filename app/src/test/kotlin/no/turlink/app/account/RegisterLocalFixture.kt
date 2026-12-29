package no.turlink.app.account

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.PosixFilePermissions
import kotlin.system.exitProcess

/** One throwaway local Maestro account. Never put a password or token in Gradle arguments, output or logs. */
internal object RegisterLocalFixture {
    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val site = readln()
            val username = readln()
            val password = readln()
            val name = readln()
            val auth = Path.of(readln())
            require(Files.isRegularFile(auth, NOFOLLOW_LINKS) && Files.size(auth) == 0L)
            require(Files.getPosixFilePermissions(auth) == PosixFilePermissions.fromString("rw-------"))
            val session = runBlocking { register(site, username, password, name) }
            Files.writeString(auth, "Authorization: Bearer ${session.token}\n", WRITE, NOFOLLOW_LINKS)
        } catch (_: Exception) {
            System.err.println("Local test account could not be created. Check the development server and its registration settings.")
            exitProcess(1)
        }
        // Do not wait for the HTTP client's idle workers to time out.
        exitProcess(0)
    }

    internal suspend fun register(
        site: String,
        username: String,
        password: String,
        name: String,
    ): Session {
        require(Regex("""http://(localhost|127\.0\.0\.1):[0-9]{1,5}""").matches(site))
        require(Regex("""(mtrim|mfollow|maestro_rec|mstats|mshare_[ab])_[0-9]{10}""").matches(username))
        val api = HttpAccountApi("$site/api", appVersion = "e2e")
        val terms = (api.registrationTerms() as? ApiResult.Ok)?.value ?: error("Local signup unavailable")
        val approval = requireNotNull(terms.approve("nb", accepted = true))
        val result = api.register(name, username, "$username@example.test", password, "e2e", approval)
        return (result as? ApiResult.Ok)?.value ?: error("Local signup refused")
    }
}
