package no.turlink.app

import android.database.SQLException
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import androidx.work.impl.WorkManagerImpl
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File

/** The app's start on a phone whose storage is full: WorkManager looks after a database of its own then, and ends the app by default. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = TurLinkApplication::class)
class TurLinkApplicationTest {
    @get:Rule
    val errors = UncaughtErrors()

    private val app: TurLinkApplication = ApplicationProvider.getApplicationContext()

    /** The library keeps the one it made for as long as the process lives, which here is longer than a test. */
    @Before
    @After
    fun newProcess() =
        listOf("sDelegatedInstance", "sDefaultInstance").forEach {
            ReflectionHelpers.setStaticField(WorkManagerImpl::class.java, it, null)
        }

    @Test
    fun `a WorkManager that cannot open its database does not end the app as it starts`() {
        // The database cannot be opened, nor made anew: here its file is a folder with something in it.
        val database = File(app.noBackupFilesDir, "androidx.work.workdb")
        database.delete()
        assertTrue(File(database, "in the way").mkdirs())

        app.onCreate()

        assertTrue("it starts with the process, and looks after what a force stop dropped", WorkManager.isInitialized())
        // Three tries, 300 ms and then 600 ms apart, before it gives up.
        repeat(40) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(100)
        }
        assertTrue("it was never opened", database.isDirectory)
        errors.none()
    }

    @Test
    fun `any other failure of its start is still seen`() {
        val handler = app.workManagerConfiguration.initializationExceptionHandler!!
        val fault = IllegalStateException("a fault of the app's own")
        assertSame(fault, runCatching { handler.accept(fault) }.exceptionOrNull())
        assertNull(runCatching { handler.accept(IllegalStateException(SQLException("full"))) }.exceptionOrNull())
    }
}
