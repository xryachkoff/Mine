package metrovoice.core.engine

import metrovoice.core.announce.Announcement
import metrovoice.core.announce.AnnouncementKind
import metrovoice.core.announce.Announcer
import metrovoice.core.anchor.AnchorBook
import metrovoice.core.graph.MetroNetwork
import metrovoice.core.graph.distanceMeters
import metrovoice.core.trace.TraceRecord
import metrovoice.core.motion.MotionDetector
import metrovoice.core.motion.Phase
import metrovoice.core.motion.PhaseChange
import metrovoice.core.tracking.Estimate
import metrovoice.core.tracking.Tracker

/**
 * Glue between sensors and output. The Android service forwards raw sensor callbacks here;
 * the same class replays recorded traces in tests and on a laptop.
 */
class TripEngine(
    private val network: MetroNetwork,
    languages: List<String> = listOf("ru", "en"),
    detectorConfig: MotionDetector.Config = MotionDetector.Config(),
    trackerConfig: Tracker.Config = Tracker.Config(),
    private val listener: Listener,
    /** Cell towers known to mean a station: from the city package plus what this rider's phone has learned. */
    private val anchors: AnchorBook = AnchorBook(network.graph.anchors.cells),
) {
    interface Listener {
        fun onAnnouncements(announcements: List<Announcement>) {}
        fun onEstimate(estimate: Estimate, phase: Phase) {}
        fun onPhase(change: PhaseChange) {}
        /** The rider reached the destination and has been told so: time to end the trip. */
        fun onFinished(stationId: String) {}
        /** [cell] was heard at a station confirmed by an accurate fix: worth saving for the next trips. */
        fun onAnchorObserved(cell: String, stationId: String) {}
    }

    val detector = MotionDetector(detectorConfig)
    val tracker = Tracker(network, trackerConfig)
    private val announcer = Announcer(network, languages)

    private var movingSince: Double? = null
    private var movedInSegment = 0.0

    private var lastApproachCheck = 0.0

    private var operator: String? = null
    private var lastCell: String? = null
    private var lastCellDbm: Int? = null
    /** When the cell reading last changed. In a tunnel the phone keeps repeating the last value it had. */
    private var cellFreshAt = Double.NEGATIVE_INFINITY
    private val anchorsLearned = HashSet<Pair<String, String>>()
    /** The current cell appeared between a departure and shortly after the stop that followed. */
    private var cellFromRide = false
    private var segmentStartedAt: Double? = null
    /** The station the last departure was from: an "arrival" back at it was an escalator, not a ride. */
    private var segmentFrom: String? = null
    private var rideStoppedAt: Double? = null

    fun onAccelerometer(tSeconds: Double, x: Double, y: Double, z: Double) {
        val change = detector.onSample(tSeconds, x, y, z)
        if (change != null) {
            listener.onPhase(change)
            handlePhase(change)
        }
        // Once a second while riding: are we close enough to the next station to say so?
        val since = movingSince
        if (since != null && detector.phase == Phase.MOVING && tSeconds - lastApproachCheck >= 1.0) {
            lastApproachCheck = tSeconds
            emit(announcer.onApproach(tracker.approach(movingForSeconds = tSeconds - since, atSeconds = tSeconds)))
        }
    }

    fun onLocation(tSeconds: Double, lat: Double, lon: Double, accuracyMeters: Double) {
        // Never gated by the motion phase: a detector stuck in MOVING must not blind the tracker.
        fix(tSeconds, lat, lon, accuracyMeters)
        learnAnchor(tSeconds, lat, lon, accuracyMeters)
    }

    private fun fix(tSeconds: Double, lat: Double, lon: Double, accuracyMeters: Double) {
        val wasOutside = tracker.outside
        tracker.onFix(lat, lon, accuracyMeters, tSeconds, moving = detector.phase == Phase.MOVING)
        // Out of the metro: the next ride starts from a clean slate (the same station may be announced again).
        if (tracker.outside && !wasOutside) announcer.reset()
        publishStanding()
    }

    /** Everything the phone reports about cell towers right now; see [onCell] for what is done with it. */
    fun onCells(tSeconds: Double, cells: List<TraceRecord.CellObs>) {
        // One SIM is followed, the first operator seen: a second SIM must not look like a change of tower.
        val registered = cells.filter { it.registered && it.key() != null }
        val followed = operator ?: registered.firstOrNull()?.operator()?.also { operator = it }
        val serving = registered.firstOrNull { it.operator() == followed } ?: return
        onCell(tSeconds, serving.key(), serving.dbm)
    }

    private fun TraceRecord.CellObs.operator() = "$mcc-$mnc"

    /**
     * The cell the phone is registered on ("mcc-mnc-cellId") and its signal level. A switch to a cell known
     * to mean a station is evidence of being there — with no internet, which is exactly where network
     * location stays silent. Only the switch counts: in a tunnel the phone keeps reporting the cell of the
     * station it left, and that must not pull the train back.
     */
    fun onCell(tSeconds: Double, cell: String?, dbm: Int? = null) {
        cell ?: return
        val changed = cell != lastCell
        if (changed || dbm != lastCellDbm) cellFreshAt = tSeconds
        if (changed) {
            // Worth learning only if the phone moved to it as a train was pulling in (see learnAnchor).
            val departed = segmentStartedAt
            val stopped = rideStoppedAt
            cellFromRide = lastCell != null && departed != null &&
                (stopped == null || stopped < departed || tSeconds - stopped <= AFTER_STOP_SECONDS)
        }
        lastCell = cell
        lastCellDbm = dbm
        if (!changed) return
        val station = anchors.stationFor(cell)?.let(network::stationOrNull) ?: return
        tracker.onLandmark(station.lat, station.lon, tSeconds)
        publishStanding()
    }

    /**
     * An accurate fix at the station we are sure about, and a cell the phone switched to as the train
     * arrived there: remember the pair. Cells picked up on foot — at the entrance, on the escalator, in
     * the street — are left out: they cover far more than one station.
     */
    private fun learnAnchor(tSeconds: Double, lat: Double, lon: Double, accuracyMeters: Double) {
        val cell = lastCell ?: return
        if (!cellFromRide || accuracyMeters > LEARN_ACCURACY_METERS || tSeconds - cellFreshAt > CELL_FRESH_SECONDS) return
        val estimate = tracker.estimate()
        val current = estimate.current ?: return
        if (current.probability < 0.9 || estimate.atStationProbability < 0.9) return
        if (segmentFrom == null || current.stationId == segmentFrom) return
        val station = network.station(current.stationId)
        if (distanceMeters(station.lat, station.lon, lat, lon) > LEARN_RADIUS_METERS) return
        if (!anchorsLearned.add(cell to current.stationId)) return // one vote per trip
        anchors.observe(cell, current.stationId)
        listener.onAnchorObserved(cell, current.stationId)
    }

    fun setStation(stationId: String, towardsStationId: String? = null) {
        tracker.setStation(stationId, towardsStationId)
        publishStanding() // re-announces only if the station differs from what was last said
    }

    /** "Going home / to work": destination may be on another line. Null clears it. */
    fun setDestination(stationId: String?) {
        tracker.setDestination(stationId)
        announcer.destination = stationId
        publishStanding()
    }

    fun setDirectionTowards(stationId: String) {
        tracker.setDirectionTowards(stationId)
        publishStanding()
    }

    fun reset() {
        tracker.reset()
        announcer.reset()
        movingSince = null
        movedInSegment = 0.0
        segmentStartedAt = null
        segmentFrom = null
        rideStoppedAt = null
        cellFromRide = false
    }

    private fun handlePhase(change: PhaseChange) {
        val t = change.atSeconds
        when (change.phase) {
            Phase.MOVING -> {
                // "Walking, then moving" in the middle of a segment is the rider handling the phone, not a new
                // departure: the segment clock keeps running. On the third recorded ride restarting it here
                // moved "arriving" to 15 s after the train had stopped.
                val sameRide = change.previous == Phase.WALKING && movingSince != null && inSegment()
                if (!sameRide && (change.previous == Phase.STOPPED || change.previous == Phase.WALKING)) {
                    // A departure from a station resets the segment clock; resuming after a tunnel stop does not.
                    movingSince = t
                    segmentStartedAt = t
                    segmentFrom = tracker.estimate().current?.stationId
                    tracker.onDeparture(t)
                    emit(announcer.onDeparture(tracker.estimate()))
                }
            }
            Phase.STOPPED -> {
                // Also after "walking" during a ride: the phone was in the rider's hand as the train pulled in.
                val since = movingSince
                if (since != null) {
                    tracker.onStop(movedSeconds = t - since, atSeconds = t)
                    movingSince = null
                    rideStoppedAt = t
                    publishStanding()
                }
            }
            Phase.WALKING -> tracker.onWalking()
            Phase.UNKNOWN -> Unit
        }
        listener.onEstimate(tracker.estimate(), detector.phase)
    }

    private fun inSegment(): Boolean = tracker.estimate().let { it.hypothesisCount > 0 && it.atStationProbability < 0.5 }

    private fun publishStanding() {
        val estimate = tracker.estimate()
        emit(announcer.onStandingUpdate(estimate))
        listener.onEstimate(estimate, detector.phase)
    }

    private fun emit(list: List<Announcement>) {
        if (list.isEmpty()) return
        listener.onAnnouncements(list)
        list.firstOrNull { it.kind == AnnouncementKind.ARRIVED }?.stationId?.let(listener::onFinished)
    }

    private companion object {
        /** A platform cell shows up within seconds of the stop (third recorded ride: 1–9 s); the street takes minutes. */
        const val AFTER_STOP_SECONDS = 30.0
        const val LEARN_ACCURACY_METERS = 100.0
        const val LEARN_RADIUS_METERS = 150.0
        const val CELL_FRESH_SECONDS = 15.0
    }
}
