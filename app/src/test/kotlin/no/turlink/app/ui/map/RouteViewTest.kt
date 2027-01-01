package no.turlink.app.ui.map

import no.turlink.app.routes.PathHit
import no.turlink.app.trips.FinderRow
import no.turlink.app.trips.LonLatPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** R39 and the handoff, section 7. Changes of height and page are independent of network and camera answers. */
class RouteViewTest {
    private val place = LonLatPoint(10.1, 60.1)
    private val route = Trail.Public(PathHit("one", 1.0, lengthM = 4000.0))
    private val other = Trail.Public(PathHit("two", 2.0, lengthM = 2000.0))
    private val walk = Trail.Walk(FinderRow("trip", "Trip", 42, 0, 200.0, null, false, true, null), 2.0)
    private val card = RouteView.Map.press(listOf(route, other, walk), place)

    @Test
    fun onePublicHitOpensDirectlyAndBackSkipsTheCard() {
        val opened = RouteView.Map.press(listOf(route), place)
        assertEquals(RouteView.Step.OPEN, opened.step)
        assertEquals(route, opened.current)
        assertEquals(RouteView.Map, opened.back())
        assertEquals(RouteView.List, RouteView.List.press(listOf(other), place).back())
        assertEquals(RouteView.Map, opened.press(emptyList(), place))
    }

    @Test
    fun personalTrackWinsOverPublicLinesAndKeepsTheOtherChoices() {
        val review = RouteView.Map.press(listOf(walk, route, other), place)
        assertEquals(RouteView.Step.REVIEW, review.step)
        assertEquals(walk, review.current)
        assertEquals(listOf(walk, route, other), review.pages)
        assertTrue(review.hasAlternatives)
        val choices = review.alternatives()
        assertEquals(RouteView.Step.PICK, choices.step)
        assertEquals(RouteView.Map, choices.back())
        assertEquals(other, choices.page(2).current)
        assertEquals(choices.page(2), choices.page(2).open().back())
        assertEquals(RouteView.Map, review.back())
        assertEquals(RouteView.Map, review.press(emptyList(), place))
        assertEquals(RouteView.Step.REVIEW, RouteView.Map.press(listOf(walk), place).step)
        assertEquals(RouteView.Step.PICK, RouteView.Map.press(listOf(walk) + List(5) { route }, place).step)
    }

    @Test
    fun sharedAndOverlappingHeatWalksCanStillBeCompared() {
        val hot = walk.copy(fromHeat = true)
        val friend = hot.copy(row = walk.row.copy(owner = "Ada"))
        assertEquals(RouteView.Step.CARD, RouteView.Map.press(listOf(friend), place).step)
        assertEquals(RouteView.Step.CARD, RouteView.Map.press(listOf(hot, route), place).step)
        assertEquals(RouteView.Step.REVIEW, RouteView.Map.press(listOf(hot), place).step)
    }

    @Test
    fun detailsKeepTheExactCardForThePageButtonsAndChooser() {
        val full = card.page(1).open().height(true)
        assertEquals(card.page(1), full.underDetails())
        assertEquals(card, full.underDetails().page(0))
        assertEquals(card.page(1), full.underDetails().pick().back())
        val fromList = RouteView.List.open()
        assertEquals(fromList, fromList.underDetails())
    }

    @Test
    fun tapShowsTheCardAndTheSecondTapOpensIt() {
        assertEquals(RouteView.Step.CARD, card.step)
        assertEquals(route, card.current)
        assertEquals(card.open(), card.press(listOf(other, route), place))
        val replace = card.press(listOf(other), place)
        assertEquals(RouteView.Step.OPEN, replace.step)
        assertEquals(other, replace.current)
        assertEquals(RouteView.Map, card.press(emptyList(), place))
        assertEquals(RouteView.Map, card.open().press(emptyList(), place))
    }

    @Test
    fun backReturnsOneStepAtATimeToTheExactPageOrTheListOrTheMap() {
        val page = card.page(1)
        val full = page.open().height(true)
        assertTrue(full.full)
        assertFalse(full.back().full)
        assertEquals(page.open(), full.back())
        assertEquals(page, full.back().back())
        assertEquals(RouteView.Map, full.back().back().back())
        assertEquals(RouteView.List, RouteView.List.open().back())
        assertEquals(RouteView.List, RouteView.List.open(review = true).back())
        assertEquals(RouteView.Map, RouteView.Map.open().back())
        assertEquals(RouteView.Map, RouteView.List.back())
    }

    @Test
    fun rotatingAnExpandedDetailIntoAColumnLeavesOnlyOneVisibleBackStep() {
        assertEquals(card, card.open().height(true).back(wide = true))
        assertEquals(
            RouteView.List,
            RouteView.List
                .open()
                .height(true)
                .back(wide = true),
        )
        assertEquals(
            RouteView.Map,
            RouteView.Map
                .open()
                .height(true)
                .back(wide = true),
        )
    }

    @Test
    fun pagesWrapAndTheWalkKeepsItsOwnReviewAndTheCardBehindIt() {
        val last = card.page(-1)
        assertEquals(walk, last.current)
        assertEquals(RouteView.Step.REVIEW, last.open().step)
        assertEquals(last, last.open().back())
        assertEquals(card, last.page(last.index + 1))
        assertEquals(last, last.pick().back())
        assertEquals(card, last.pick().page(0))
    }

    @Test
    fun choosingAPersonalHeatWalkOpensReviewWithAllEightChoicesAndNoIntermediateCard() {
        val shared = walk.copy(row = walk.row.copy(uuid = "other", owner = "Ada"), fromHeat = true)
        val personal = walk.copy(fromHeat = true)
        val crowd = listOf(shared, personal) + (0..5).map { Trail.Public(PathHit("path-$it", 0.0)) }
        val chooser = RouteView.Map.press(crowd, place)
        val review = chooser.page(1)
        assertEquals(RouteView.Step.REVIEW, review.step)
        assertEquals(personal, review.current)
        assertTrue(review.hasAlternatives)
        val again = review.alternatives()
        assertEquals(crowd, again.pages)
        assertEquals(1, again.index)
        assertTrue(again.marksChoice)
        assertEquals(again, review.back())
        assertEquals(RouteView.Map, again.back())
        assertEquals(RouteView.Step.CARD, again.page(0).step)
        assertEquals(RouteView.Step.CARD, again.page(2).step)
        assertEquals(RouteView.Step.REVIEW, card.pick().page(2).step)
        assertEquals(card.page(2), card.page(2).pick().back())
    }

    @Test
    fun onlyMoreThanFiveOpensTheChooserFirst() {
        val crowd = (0..5).map { Trail.Public(PathHit("path-$it", 0.0)) }
        val chooser = RouteView.Map.press(crowd, place)
        assertEquals(RouteView.Step.PICK, chooser.step)
        assertEquals(RouteView.Map, chooser.back())
        assertEquals(crowd.last(), chooser.page(5).current)
        assertEquals(RouteView.Step.CARD, RouteView.Map.press(crowd.drop(1), place).step)
    }

    @Test
    fun deduplicateAcrossLayersKeepOnlyTheNearPathAndSortOwnThenShort() {
        val distant = Trail.Public(PathHit("far", 8.0))
        val hits = listOf(route, distant, walk, other, route, walk)
        assertEquals(listOf(walk, other, route), trailsHere(hits))
        val part = Trail.Public(route.hit.copy(part = 1))
        assertEquals(listOf(route, part), trailsHere(listOf(route, route, part)))
        assertEquals(emptyList<Trail>(), trailsHere(listOf(Trail.Public(PathHit("far", 18.1)))))
        assertEquals(emptyList<Trail>(), trailsHere(listOf(Trail.Public(PathHit("far", 9.1))), reach = 9.0))
    }

    @Test
    fun revokingALayerDropsItsPagesAndCannotReopenItsWalkFromHistory() {
        assertEquals(RouteView.Map, card.withoutMissing { it !is Trail.Public })
        assertEquals(listOf(route, other), card.withoutMissing { it !is Trail.Walk }.pages)
        val onlyWalk = card.page(2).withoutMissing { it is Trail.Walk }
        assertEquals(0, onlyWalk.index)
        assertEquals(walk, onlyWalk.current)
        assertEquals(RouteView.Map, onlyWalk.open().withoutMissing { false }.back())
    }
}
