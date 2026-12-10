package metrovoice.core

import metrovoice.core.anchor.AnchorBook
import metrovoice.core.announce.AnnouncementKind
import metrovoice.core.graph.MetroGraph
import metrovoice.core.graph.MetroNetwork
import metrovoice.core.trace.TraceReplayer
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two rides recorded on a phone in the Tbilisi metro, cut down to the accelerometer, location fixes and the
 * registered cell (resources/rides). The moments the train really stopped were read off vibration and
 * pressure by hand; the engine never sees them.
 */
class RealRideTest {
    private val network = MetroNetwork(MetroGraph.parse(File("../app/src/main/assets/cities/tbilisi.json").readText()))

    private fun replay(name: String, anchors: AnchorBook? = null): List<TraceReplayer.Spoken> {
        val stream = assertNotNull(javaClass.getResourceAsStream("/rides/$name.jsonl.gz"), "missing ride $name")
        return GZIPInputStream(stream).bufferedReader().useLines { TraceReplayer.replay(it, network, anchors = anchors) }.spoken
    }

    private fun List<TraceReplayer.Spoken>.at(kind: AnnouncementKind, stationId: String): Double {
        val hits = filter { it.announcement.kind == kind && it.announcement.stationId == stationId }
        assertEquals(1, hits.size, "$kind $stationId in ${describe()}")
        return hits.single().t
    }

    private fun List<TraceReplayer.Spoken>.describe() = joinToString("\n", "\n") { "%.1f %s".format(it.t, it.announcement.text) }

    /** "Arriving" has to leave time to get to the doors, and must not come in the middle of the segment. */
    private fun List<TraceReplayer.Spoken>.assertArrivingAhead(stationId: String, stop: Double) {
        val ahead = stop - at(AnnouncementKind.APPROACHING, stationId)
        assertTrue(ahead in 10.0..35.0, "arriving at $stationId came $ahead s before the stop: ${describe()}")
    }

    private fun List<TraceReplayer.Spoken>.assertNoOtherStations(vararg expected: String) {
        val named = filter { it.announcement.kind in setOf(AnnouncementKind.STATION, AnnouncementKind.APPROACHING, AnnouncementKind.ARRIVED) }
            .mapNotNull { it.announcement.stationId }.toSet()
        assertEquals(expected.toSet(), named, describe())
    }

    private fun List<TraceReplayer.Spoken>.assertSilentAfterGoodbye(stationId: String) {
        assertEquals(AnnouncementKind.ARRIVED, last().announcement.kind, describe())
        assertEquals(stationId, last().announcement.stationId, describe())
    }

    // Liberty Square → Avlabari (stop ≈348 s) → 300 Aragveli (≈436 s) → Isani (≈540 s), destination Isani.
    // Before boarding: a walk along the platform read as a departure. Between Avlabari and 300 Aragveli the
    // phone was taken out of the pocket. No location fix at all at the last two stations.
    private val toIsani = "liberty-square-isani"

    @Test
    fun isaniRide_everyStationIsAnnouncedBeforeTheTrainStops() {
        val said = replay(toIsani)
        said.assertArrivingAhead("avlabari", 348.0)
        said.assertArrivingAhead("300-aragveli", 436.0)
        said.assertArrivingAhead("isani", 540.0)
        said.assertNoOtherStations("liberty-square", "avlabari", "300-aragveli", "isani")
    }

    @Test
    fun isaniRide_theStopBeforeTheDestinationSaysSo() {
        val said = replay(toIsani)
        val next = said.filter { it.announcement.kind == AnnouncementKind.NEXT_STATION && it.announcement.stationId == "isani" }
        assertEquals(1, next.size, said.describe())
        assertTrue(next.single().t in 426.0..446.0, "with the station's cell tower it comes as the train stops: ${said.describe()}")
        assertTrue("your stop" in next.single().announcement.text, next.single().announcement.text)
    }

    @Test
    fun isaniRide_goodbyeComesAtTheDestinationAndNothingAfterIt() {
        val said = replay(toIsani)
        assertTrue(said.at(AnnouncementKind.ARRIVED, "isani") in 535.0..552.0, said.describe())
        said.assertSilentAfterGoodbye("isani")
    }

    /** Another operator, or towers not learned yet: the segment clock alone still gets the order and the warnings right. */
    @Test
    fun isaniRide_withoutCellTowersIsLateButNotWrong() {
        val said = replay(toIsani, AnchorBook())
        said.assertArrivingAhead("avlabari", 348.0)
        said.assertArrivingAhead("300-aragveli", 436.0)
        said.assertArrivingAhead("isani", 540.0)
        said.assertNoOtherStations("liberty-square", "avlabari", "300-aragveli", "isani")
        val next = said.single { it.announcement.kind == AnnouncementKind.NEXT_STATION && it.announcement.stationId == "isani" }
        assertTrue(next.t in 426.0..470.0, said.describe())
        assertTrue(said.at(AnnouncementKind.ARRIVED, "isani") in 535.0..565.0, said.describe())
        said.assertSilentAfterGoodbye("isani")
    }

    // Marjanishvili → Rustaveli (stop ≈283 s) → Liberty Square (≈410 s), destination Liberty Square.
    // After getting off: a long escalator, which shakes like a departing train.
    private val toLibertySquare = "marjanishvili-liberty-square"

    @Test
    fun libertySquareRide_stationsAheadOfTheStopThenGoodbyeAndSilence() {
        for (anchors in listOf(null, AnchorBook())) {
            val said = replay(toLibertySquare, anchors)
            said.assertArrivingAhead("rustaveli", 283.0)
            said.assertArrivingAhead("liberty-square", 410.0)
            said.assertNoOtherStations("marjanishvili", "rustaveli", "liberty-square")
            assertTrue(said.at(AnnouncementKind.ARRIVED, "liberty-square") in 400.0..425.0, said.describe())
            said.assertSilentAfterGoodbye("liberty-square")
        }
    }
}
