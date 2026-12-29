package no.turlink.app.warnings

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The one file the copy of the warnings is: replaced whole, dropped when broken, and gone at "Remove everything". */
class FileWarningStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val file get() = File(folder.root, KEPT_WARNINGS_FILE)

    private fun store(beforeReplace: () -> Unit = {}) = FileWarningStore({ file }, beforeReplace = beforeReplace)

    private fun copy(
        area: String = "Deler av Østlandet",
        language: WarningLanguage = WarningLanguage.NB,
    ) = KeptWarnings(
        list = answerList(flood = listOf(areaJson(1, area = area))),
        shapes = mapOf(Source.AVALANCHE to KeptShapes("aaa", shapesJson().toString())),
        texts =
            mapOf(
                Source.AVALANCHE to KeptTexts(language, NOW, textsJson(savedAvalanche())),
                Source.FLOOD to KeptTexts(WarningLanguage.NB, null, textsJson()),
            ),
        dated = NOW,
    )

    private fun names() = folder.root.list()!!.toList()

    @Test
    fun `what is written is read back, in one file that the answers date`() =
        runBlocking {
            store().write(copy(language = WarningLanguage.EN))
            val read = store().read()!!

            // Each source's texts say their own language.
            assertEquals(WarningLanguage.EN, read.texts.getValue(Source.AVALANCHE).language)
            assertEquals(WarningLanguage.NB, read.texts.getValue(Source.FLOOD).language)
            assertEquals(copy().list.toString(), read.list.toString())
            assertEquals("aaa", read.shapes.getValue(Source.AVALANCHE).hash)
            assertEquals(shapesJson().toString(), read.shapes.getValue(Source.AVALANCHE).json)
            assertEquals(NOW, read.texts.getValue(Source.AVALANCHE).listed)
            assertNull(read.texts.getValue(Source.FLOOD).listed)
            assertEquals(listOf(KEPT_WARNINGS_FILE), names())
            assertEquals(NOW, file.lastModified())
        }

    @Test
    fun `one copy replaced, never a second, and the same again is not written`() =
        runBlocking {
            var writes = 0
            val store = store { writes++ }
            store.write(copy())
            val size = file.length()
            repeat(20) { store.write(copy()) }
            assertEquals(1, writes)
            store.write(copy(area = "Deler av Sørlandet"))
            store.write(copy())

            assertEquals(3, writes)
            assertEquals(size, file.length())
            assertEquals(listOf(KEPT_WARNINGS_FILE), names())
        }

    @Test
    fun `a broken or half-written copy is dropped, never thrown`() =
        runBlocking {
            store().write(copy())
            val whole = file.readText()
            val broken =
                listOf(
                    "",
                    "not json",
                    whole.take(whole.length / 2),
                    whole.dropLast(1),
                    whole.replace("\"v\":1", "\"v\":2"),
                    whole.replace("\"language\":\"nb\"", "\"language\":\"de\""),
                    whole.replace("\"list\":{", "\"last\":{"),
                    "{\"v\":1,\"list\":{},\"shapes\":{\"flood\":1},\"texts\":{}}",
                    "{\"v\":1,\"list\":{},\"shapes\":{},\"texts\":{\"flood\":{\"body\":{}}}}",
                )
            broken.forEach { text ->
                file.writeText(text)
                assertNull(text.take(40), store().read())
                assertFalse(file.exists())
            }
        }

    @Test
    fun `what a killed write left beside the copy is removed, and the copy stands`() =
        runBlocking {
            store().write(copy())
            File(folder.root, "$KEPT_WARNINGS_FILE.tmp").writeText("{\"v\":")

            assertNotNull(store().read())
            assertEquals(listOf(KEPT_WARNINGS_FILE), names())
        }

    @Test
    fun `where a newer cannot be written, no older copy is left standing`() =
        runBlocking {
            store().write(copy())
            // As a full disk does it: between the writing and the replacing.
            store { throw java.io.IOException("No space left on device") }.write(copy(area = "Deler av Sørlandet"))

            assertEquals(emptyList<String>(), names())
        }

    @Test
    fun `a folder that cannot be written is no error`() =
        runBlocking {
            val notAFolder = folder.newFile("blocked")
            val store = FileWarningStore({ File(notAFolder, KEPT_WARNINGS_FILE) })

            store.write(copy())
            assertNull(store.read())
            store.forget()
            store.shut()
        }

    @Test
    fun `R23 a write on its way when everything is removed leaves nothing, and none is made after`() {
        val inWrite = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val store =
            store {
                inWrite.countDown()
                goOn.await(10, TimeUnit.SECONDS)
            }
        val writing = thread { runBlocking { store.write(copy()) } }
        assertTrue(inWrite.await(10, TimeUnit.SECONDS))
        val shutting = thread { store.shut() }
        // The removal waits for the write instead of passing it.
        shutting.join(200)
        assertTrue(shutting.isAlive)
        goOn.countDown()
        writing.join(10_000)
        shutting.join(10_000)

        assertEquals(emptyList<String>(), names())
        runBlocking {
            store.write(copy(area = "Deler av Sørlandet"))
            assertNull(store.read())
        }
        assertEquals(emptyList<String>(), names())
    }

    @Test
    fun `reading and writing are done off the caller's thread`() {
        val threads = mutableListOf<Thread>()
        val store =
            FileWarningStore({
                threads += Thread.currentThread()
                file
            })
        runBlocking {
            store.write(copy())
            store.read()
            store.forget()
        }

        assertEquals(3, threads.size)
        assertFalse(Thread.currentThread() in threads)
    }
}
