package metrovoice.app

import metrovoice.core.graph.MetroGraph
import metrovoice.core.graph.MetroNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnchorStoreTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val network = MetroNetwork(MetroGraph.parse(File("src/main/assets/cities/tbilisi.json").readText()))

    @Test
    fun towersLearnedOnOneTripAreThereOnTheNext() {
        val first = AnchorStore.load(context, network)
        assertEquals("the city package ships towers", "isani", first.stationFor("282-02-501472"))
        assertNull(first.stationFor("999-01-42"))

        first.observe("999-01-42", "samgori")
        AnchorStore.save(context, network, first)
        val second = AnchorStore.load(context, network)
        assertNull("one visit is not enough", second.stationFor("999-01-42"))

        second.observe("999-01-42", "samgori")
        AnchorStore.save(context, network, second)
        assertEquals("samgori", AnchorStore.load(context, network).stationFor("999-01-42"))
    }

    @Test
    fun aDamagedFileIsAnEmptyBookNotACrash() {
        File(context.filesDir, "anchors-tbilisi.json").writeText("{ not json")
        assertNull(AnchorStore.load(context, network).stationFor("999-01-42"))
        assertEquals("isani", AnchorStore.load(context, network).stationFor("282-02-501472"))
    }
}
