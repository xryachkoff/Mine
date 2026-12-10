package metrovoice.core

import metrovoice.core.anchor.AnchorBook
import metrovoice.core.announce.Announcement
import metrovoice.core.announce.AnnouncementKind
import metrovoice.core.engine.TripEngine
import metrovoice.core.trace.TraceRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnchorTest {
    @Test
    fun aLearnedCellNeedsTwoVisitsAndOneStation() {
        val book = AnchorBook()
        book.observe("c1", "A2")
        assertNull(book.stationFor("c1"), "one visit is a coincidence")
        book.observe("c1", "A2")
        assertEquals("A2", book.stationFor("c1"))

        // Heard at the neighbouring station as well: it no longer tells the two apart.
        book.observe("c1", "A3")
        assertNull(book.stationFor("c1"))
        repeat(6) { book.observe("c1", "A2") } // 8 of 9: the odd one out is forgiven
        assertEquals("A2", book.stationFor("c1"))
    }

    @Test
    fun cellsFromTheCityPackageAreTrustedAndNotRelearned() {
        val book = AnchorBook(seed = mapOf("c1" to "A2"))
        assertEquals("A2", book.stationFor("c1"))
        repeat(5) { book.observe("c1", "A4") }
        assertEquals("A2", book.stationFor("c1"))
        assertTrue(book.learned().isEmpty())
    }

    @Test
    fun learnedVotesSurviveSavingAndLoading() {
        val book = AnchorBook()
        repeat(2) { book.observe("c1", "A2") }
        book.observe("c2", "A3")
        val restored = AnchorBook(learned = book.learned())
        assertEquals("A2", restored.stationFor("c1"))
        assertNull(restored.stationFor("c2"))
        restored.observe("c2", "A3")
        assertEquals("A3", restored.stationFor("c2"))
    }

    @Test
    fun cellKeyIgnoresPlaceholderIdentities() {
        assertEquals("282-02-501319", TraceRecord.CellObs("lte", 501319, mcc = "282", mnc = "02").key())
        assertNull(TraceRecord.CellObs("lte", Int.MAX_VALUE.toLong(), mcc = "282", mnc = "02").key())
        assertNull(TraceRecord.CellObs("lte", 501319).key())
        assertNull(TraceRecord.CellObs("lte", null, mcc = "282", mnc = "02").key())
    }

    private class Heard : TripEngine.Listener {
        val said = mutableListOf<Announcement>()
        val learned = mutableListOf<Pair<String, String>>()
        override fun onAnnouncements(announcements: List<Announcement>) { said += announcements }
        override fun onAnchorObserved(cell: String, stationId: String) { learned += cell to stationId }
    }

    /** A1 → A2 → A3 with the phone moving to each station's cell as the train stops; accurate fixes only where [fixes] says. */
    private fun ride(engine: TripEngine, fixes: Set<String>, cells: Map<String, String>) {
        val sim = ManualRide(engine)
        engine.onCell(sim.t, "street", -100) // picked up on the way in
        sim.stand(5.0); sim.fixAt("A1", accuracy = 20.0); engine.setDirectionTowards("A5")
        engine.onCell(sim.t, cells.getValue("A1"), -80)
        sim.stand(15.0)
        for (station in listOf("A2", "A3")) {
            sim.ride(90.0)
            sim.stand(3.0)
            engine.onCell(sim.t, cells.getValue(station), -85)
            sim.stand(5.0)
            if (station in fixes) sim.fixAt(station, accuracy = 20.0)
            sim.stand(15.0)
        }
    }

    private val cells = mapOf("A1" to "1-1-11", "A2" to "1-1-12", "A3" to "1-1-13")

    @Test
    fun theEngineLearnsTheCellItSwitchedToAsTheTrainArrived() {
        val heard = Heard()
        val book = AnchorBook()
        ride(TripEngine(Fixtures.network, listOf("en"), listener = heard, anchors = book), fixes = setOf("A2", "A3"), cells = cells)
        // Not the street cell, and not the one picked up on foot at the entry station.
        assertEquals(listOf("1-1-12" to "A2", "1-1-13" to "A3"), heard.learned)
        assertNull(book.stationFor("1-1-12"), "one trip is not enough")
    }

    @Test
    fun aKnownCellAnnouncesTheStationWhereLocationIsSilent() {
        fun stationsSaid(book: AnchorBook): List<String?> {
            val heard = Heard()
            ride(TripEngine(Fixtures.network, listOf("en"), listener = heard, anchors = book), fixes = emptySet(), cells = cells)
            return heard.said.filter { it.kind == AnnouncementKind.NEXT_STATION }.map { it.stationId }
        }
        val known = AnchorBook(seed = cells.entries.associate { it.value to it.key })
        assertEquals(listOf("A2", "A3", "A4"), stationsSaid(known))
    }

    @Test
    fun aCellOfAStationFarFromWhereWeAreChangesNothing() {
        val heard = Heard()
        // A wrongly learned tower: the cell heard at A2 is filed under B3, on another line.
        val book = AnchorBook(seed = mapOf("1-1-12" to "B3"))
        ride(TripEngine(Fixtures.network, listOf("en"), listener = heard, anchors = book), fixes = emptySet(), cells = cells)
        val named = heard.said.filter { it.kind != AnnouncementKind.NEXT_STATION && it.kind != AnnouncementKind.DIRECTION_UNKNOWN }.mapNotNull { it.stationId }
        assertTrue("B3" !in named, heard.said.joinToString { it.text })
    }
}
