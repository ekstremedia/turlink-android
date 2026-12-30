package no.turlink.app.data.db

import android.database.sqlite.SQLiteFullException
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

/** What may end a job without ending the app: a refused write, and nothing that is a fault of the app's own. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorageNetTest {
    private fun caught(error: Exception) = runCatching { storageNet().handleException(EmptyCoroutineContext, error) }.isSuccess

    @Test
    fun `a full storage is caught, and a fault of the app's own is not`() {
        assertTrue(caught(SQLiteFullException("database or disk is full")))
        assertTrue(caught(IOException("No space left on device")))
        assertTrue(!caught(IllegalStateException("a bug")))
    }
}
