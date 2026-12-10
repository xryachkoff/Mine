package metrovoice.app

import android.content.Context
import metrovoice.core.anchor.AnchorBook
import metrovoice.core.graph.MetroNetwork
import org.json.JSONObject
import java.io.File

/**
 * Cell towers this phone has heard at stations, kept on the phone only (`files/anchors-<city>.json`,
 * cell -> station -> number of visits). Together with the towers that ship in the city package they let a
 * station be recognised with no internet. Nothing here says when or how often the rider travelled.
 */
object AnchorStore {
    private fun file(context: Context, city: String) = File(context.filesDir, "anchors-$city.json")

    fun load(context: Context, network: MetroNetwork): AnchorBook =
        AnchorBook(seed = network.graph.anchors.cells, learned = read(file(context, network.graph.city)))

    fun save(context: Context, network: MetroNetwork, book: AnchorBook) {
        val json = JSONObject()
        for ((cell, votes) in book.learned()) json.put(cell, JSONObject(votes as Map<*, *>))
        val target = file(context, network.graph.city)
        val tmp = File(target.path + ".tmp")
        runCatching {
            tmp.writeText(json.toString())
            if (!tmp.renameTo(target)) tmp.copyTo(target, overwrite = true)
        }
    }

    internal fun read(file: File): Map<String, Map<String, Int>> = runCatching {
        val json = JSONObject(file.readText())
        json.keys().asSequence().associateWith { cell ->
            val votes = json.getJSONObject(cell)
            votes.keys().asSequence().associateWith { votes.getInt(it) }
        }
    }.getOrDefault(emptyMap())
}
