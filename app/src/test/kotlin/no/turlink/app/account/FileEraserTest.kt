package no.turlink.app.account

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The file half of "Remove everything from this device": what it deletes, what it leaves, and that
 * it never reaches outside the folder it was given.
 */
class FileEraserTest {
    private val root: File = Files.createTempDirectory("eraser-test").toFile()

    @After
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun file(path: String): File = File(root, path).also { it.parentFile.mkdirs() }.also { it.writeText("synthetic") }

    @Test
    fun `empties a folder and what is nested in it, and leaves the folder itself`() {
        file("a.txt")
        file("deep/er/b.txt")
        file("deep/c.txt")

        FileEraser.clear(root)

        assertTrue(root.isDirectory)
        assertEquals(emptyList<String>(), root.list()!!.toList())
    }

    @Test
    fun `leaves what the caller keeps, and the folders that hold it`() {
        file("a.txt")
        val kept = file("deep/keep.txt")
        file("deep/other.txt")

        FileEraser.clear(root) { it.name == "keep.txt" }

        assertTrue(kept.isFile)
        assertFalse(File(root, "a.txt").exists())
        assertFalse(File(root, "deep/other.txt").exists())
    }

    @Test
    fun `a folder that is not there, or is not a folder, is nothing to do`() {
        FileEraser.clear(null)
        FileEraser.clear(File(root, "missing"))
        val plain = file("plain.txt")

        FileEraser.clear(plain)

        assertTrue(plain.isFile)
    }

    @Test
    fun `a preferences file and its backup copy are one preferences name`() {
        assertEquals("turlink_account", FileEraser.preferenceName("turlink_account.xml"))
        assertEquals("turlink_account", FileEraser.preferenceName("turlink_account.xml.bak"))
        assertEquals("plain", FileEraser.preferenceName("plain"))
    }

    @Test
    fun `clears the journals and strangers beside a database, and the files of a volume`() {
        file("databases/turlink.db")
        file("databases/turlink.db-wal")
        file("databases/turlink.db-shm")
        file("databases/turlink.db-journal")
        file("databases/older-version.db")
        file("shared_prefs/turlink_account.xml.bak")
        file("external/files/export.gpx")

        listOf("databases", "shared_prefs", "external").forEach { FileEraser.clear(File(root, it)) }

        assertEquals(emptyList<String>(), File(root, "databases").list()!!.toList())
        assertEquals(emptyList<String>(), File(root, "shared_prefs").list()!!.toList())
        assertEquals(emptyList<String>(), File(root, "external").list()!!.toList())
    }

    @Test
    fun `a link is removed and never followed out of the folder`() {
        val outside = Files.createTempDirectory("eraser-outside").toFile()
        try {
            val precious = File(outside, "precious.txt").also { it.writeText("not ours") }
            Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())

            FileEraser.clear(root)

            assertTrue(precious.isFile)
            assertEquals(emptyList<String>(), root.list()!!.toList())
        } finally {
            outside.deleteRecursively()
        }
    }
}
