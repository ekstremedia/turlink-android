package no.turlink.app.contributions.editor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import no.turlink.app.R
import no.turlink.app.contributions.ContributionFailure
import no.turlink.app.recording.LatLon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** No request is retried as a result of a second press or rotation. */
class WalkEditorStateTest {
    @Test
    fun ambiguousReplyRequiresReadingTheAlbumBeforeAnotherAttempt() =
        runTest {
            val editor = WalkEditorState(this)
            val barrier = CompletableDeferred<Unit>()
            val page = Page.Place(null, LatLon(0.0, 0.0))
            editor.open(page)
            var reads = 0
            editor.write({ reads++ }) {
                barrier.await()
                throw ContributionFailure(0)
            }
            editor.write({ error("second read") }) { error("second write") }
            assertTrue(editor.busy)
            assertSame(page, editor.page)
            barrier.complete(Unit)
            yield()
            assertFalse(editor.busy)
            assertSame(Page.List, editor.page)
            assertEquals(1, reads)
            assertEquals(R.string.walk_editor_unknown, editor.error)
        }

    @Test
    fun aLocalRefusalKeepsTheDraftAndExitingDropsIt() =
        runTest {
            val editor = WalkEditorState(this)
            val page = Page.Place(null, LatLon(0.0, 0.0))
            editor.open(page)
            editor.write({ error("Nothing was written") }) { throw HiddenPicture() }
            yield()
            assertSame(page, editor.page)
            assertEquals(R.string.walk_editor_hidden, editor.error)
            editor.target = page.draft.value.id
            editor.cancel()
            assertSame(Page.List, editor.page)
            assertNull(editor.error)
            assertNull(editor.target)
        }

    @Test
    fun cancelDuringAWriteNeverRefreshesAnAbandonedVisit() =
        runTest {
            val editor = WalkEditorState(this)
            val barrier = CompletableDeferred<Unit>()
            var reads = 0
            editor.write({ reads++ }) { barrier.await() }
            yield()
            editor.cancel()
            barrier.complete(Unit)
            yield()
            assertEquals(0, reads)
            assertFalse(editor.busy)
        }
}
