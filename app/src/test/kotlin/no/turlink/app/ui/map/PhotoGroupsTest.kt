package no.turlink.app.ui.map

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import no.turlink.app.routes.RoutePhoto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same groups are interactive on a small portrait preview and on a wide map. */
class PhotoGroupsTest {
    private fun photo(
        i: Int,
        x: Float,
        y: Float,
    ) = RoutePhoto(i.toString(), null, null, null, null) to Offset(x, y)

    @Test
    fun `nearby photos keep their order and the first anchors the group without hidden members`() {
        val photos = listOf(photo(1, -1f, 0f), photo(2, 0f, 20f), photo(3, 80f, 20f), photo(4, 100f, 20f), photo(5, 111f, 101f))
        val grouped = groupPhotos(photos, 320f, 100f)
        assertEquals(photos[1].second, grouped.first().anchor)
        assertEquals(listOf(listOf("2", "3"), listOf("4")), grouped.map { group -> group.photos.map { it.id } })
    }

    @Test
    fun `larger groups bound the number of covers without losing any pictures`() {
        val photos = (0..15).map { photo(it, it % 4 * 110f, it / 4 * 110f) }
        for ((width, limit) in listOf(360f to 4, 744f to 7)) {
            val groups = groupPhotos(photos, width, 400f)
            assertTrue(groups.size <= limit)
            assertEquals(photos.map { it.first }.toSet(), groups.flatMap { it.photos }.toSet())
        }
    }

    @Test
    fun `a cover near the header moves beside its point and stays inside the available map`() {
        val badge = Rect(12f, 68f, 246f, 116f)
        assertEquals(Offset(120f, 174f), coverCorner(Offset(152f, 156f), 64f, 320f, 500f, badge))
        assertEquals(Offset(32f, 0f), coverCorner(Offset(14f, 10f), 64f, 320f, 140f))
        assertEquals(Offset(228f, 0f), coverCorner(Offset(310f, 10f), 64f, 320f, 140f))
        assertEquals(Offset(256f, 58f), coverCorner(Offset(310f, 140f), 64f, 320f, 140f))
    }
}
