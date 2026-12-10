package metrovoice.core.anchor

/**
 * Which station a cell tower means. Works with no internet at all: the phone only has to hear the cell.
 *
 * [seed] comes with the city package and is trusted. Everything else is learned on the rider's own trips:
 * each time a station is confirmed by an accurate location fix, the cell heard there gets one more vote
 * ([observe], at most once per visit). A learned cell counts once it has [minVisits] votes and nearly all of
 * them ([minShare]) name the same station — a cell heard at two neighbouring stations names neither.
 */
class AnchorBook(
    private val seed: Map<String, String> = emptyMap(),
    learned: Map<String, Map<String, Int>> = emptyMap(),
    private val minVisits: Int = 2,
    private val minShare: Double = 0.8,
) {
    private val votes: MutableMap<String, MutableMap<String, Int>> =
        learned.mapValuesTo(HashMap()) { (_, v) -> HashMap(v) }

    fun stationFor(cell: String): String? {
        seed[cell]?.let { return it }
        val byStation = votes[cell] ?: return null
        val total = byStation.values.sum()
        val (station, count) = byStation.maxByOrNull { it.value } ?: return null
        return station.takeIf { count >= minVisits && count >= minShare * total }
    }

    /** One more visit where [cell] was heard at [stationId]. Seeded cells are not re-learned. */
    fun observe(cell: String, stationId: String) {
        if (cell in seed) return
        votes.getOrPut(cell) { HashMap() }.merge(stationId, 1, Int::plus)
    }

    /** Learned votes, for saving: cell -> station -> visits. */
    fun learned(): Map<String, Map<String, Int>> = votes.mapValues { it.value.toMap() }
}
