package no.turlink.app.radar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** What the strip says (map-screen R54): never a silent blank, and never dry where nobody knows. */
class RadarSaidTest {
    private val dry = RadarSeen(wet = false, near = false, blind = false, middle = false)
    private val facts = RadarFacts(state = RadarState.OK, newest = RadarTime(NOW, "a"), seen = dry, resting = true)

    @Test
    fun `no precipitation here is said where all of the view is seen and the newest picture rests on the map`() {
        assertEquals(listOf(RadarNote.DryHere), radarNotes(facts))
    }

    @Test
    fun `it is not said when any one of those does not hold`() {
        val each =
            mapOf(
                "wet" to facts.copy(seen = dry.copy(wet = true)),
                "something in view is not seen" to facts.copy(seen = dry.copy(blind = true)),
                "the middle is not seen" to facts.copy(seen = dry.copy(middle = true)),
                "not read yet" to facts.copy(seen = null),
                "an older picture is shown, or it plays" to facts.copy(resting = false),
                "a radar is out" to facts.copy(out = listOf("Hafjell")),
                "old" to facts.copy(state = RadarState.OLD),
                "not to be had" to facts.copy(state = RadarState.UNAVAILABLE),
                "the first list is on its way" to facts.copy(state = null, newest = null),
                "nobody knows where the map looks" to facts.copy(newest = null),
            )
        each.forEach { (why, of) -> assertFalse(why, RadarNote.DryHere in radarNotes(of)) }
    }

    @Test
    fun `where some of the view is not seen that is said, wet or dry, and of the middle alone where that is not`() {
        val some = dry.copy(blind = true, unseen = true)
        listOf(some, some.copy(wet = true)).forEach {
            assertEquals(listOf(RadarNote.UnseenSome), radarNotes(facts.copy(seen = it)))
            // While the hour plays too: what is not drawn there is no more dry then.
            assertEquals(listOf(RadarNote.UnseenSome), radarNotes(facts.copy(seen = it, resting = false)))
        }
        assertEquals(listOf(RadarNote.UnseenHere), radarNotes(facts.copy(seen = some.copy(middle = true))))
    }

    @Test
    fun `where nobody knows whether it is seen, neither that nor dry is said`() {
        assertEquals(emptyList<RadarNote>(), radarNotes(facts.copy(seen = dry.copy(blind = true))))
        // Of the picture itself: outside the outline nobody knows, and the grey is what no radar sees.
        val whole = Part(0, 0, 20, 20)
        val seen =
            listOf(Sky.UNKNOWN, Sky.UNSEEN).map { beside ->
                val png = radarPng(20, 20, filter = { 0 }) { x, _ -> if (x < 3) beside else Sky.DRY }
                RadarPicture.of(png)!!.read(whole, whole, Pixel(12, 10), leaves = false)
            }
        assertEquals(listOf(true to false, true to true), seen.map { it.blind to it.unseen })
    }

    @Test
    fun `what cannot be had is said alone`() {
        val gone = facts.copy(state = RadarState.UNAVAILABLE, out = listOf("Hafjell"), lost = true, slow = true)
        assertEquals(listOf(RadarNote.Unavailable), radarNotes(gone))
        assertEquals(listOf(RadarNote.Offline), radarNotes(gone.copy(offline = true)))
    }

    @Test
    fun `without a network a picture that may be shown stays, and only what was asked for is said to be missing`() {
        val away = facts.copy(offline = true, state = RadarState.OLD)
        assertEquals(listOf(RadarNote.Old(NOW)), radarNotes(away))
        assertEquals(listOf(RadarNote.Offline, RadarNote.Old(NOW)), radarNotes(away.copy(lost = true)))
        assertEquals(listOf(RadarNote.Offline, RadarNote.Old(NOW)), radarNotes(away.copy(slow = true)))
    }

    @Test
    fun `what is fetched, lost, old, out and not seen is said`() {
        assertEquals(listOf(RadarNote.Fetching), radarNotes(RadarFacts(state = null, slow = true)))
        val all =
            facts.copy(state = RadarState.OLD, lost = true, out = listOf("Hafjell", "Rissa"), seen = dry.copy(middle = true, blind = true))
        assertEquals(
            listOf(RadarNote.Lost, RadarNote.Old(NOW), RadarNote.Out(listOf("Hafjell", "Rissa")), RadarNote.UnseenHere),
            radarNotes(all),
        )
        assertEquals(RadarNote.Fetching, radarNotes(all.copy(slow = true)).first())
    }
}
