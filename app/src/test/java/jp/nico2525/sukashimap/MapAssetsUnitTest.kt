package jp.nico2525.sukashimap

import jp.nico2525.sukashimap.data.MapVectorRepository
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class MapAssetsUnitTest {
    private fun projectFile(path: String): File =
        listOf(File(path), File("../$path")).first { it.exists() }

    private fun decode(name: String) =
        MapVectorRepository.decodeMapAsset(projectFile("app/src/main/assets/$name.bin").readBytes())

    private fun sourceRings(name: String): List<JsonArray> {
        val root = Json.parseToJsonElement(projectFile("data/maps/$name.json").readText()).jsonArray
        return root.map { entry ->
            if (entry is JsonObject) entry["points"]!!.jsonArray else entry.jsonArray
        }
    }

    @Test
    fun binaryAssetsDecodeToTheSameFloatsAsTheJsonSources() {
        for (name in listOf(
            "japan_coastline_highres", "japan_prefectures", "japan_waterbodies", "us_states",
            "world_map_fine", "world_map_coarse", "country_polygons",
        )) {
            val decoded = decode(name)
            val source = sourceRings(name)
            assertEquals(name, source.size, decoded.size)
            for ((index, ring) in source.withIndex()) {
                val expected = FloatArray(ring.size * 2)
                ring.forEachIndexed { i, point ->
                    expected[i * 2] = point.jsonArray[0].jsonPrimitive.double.toFloat()
                    expected[i * 2 + 1] = point.jsonArray[1].jsonPrimitive.double.toFloat()
                }
                val actual = decoded[index].second
                if (ring.size < 2) {
                    assertEquals(null, actual)
                } else {
                    assertArrayEquals("$name[$index]", expected, actual!!.lonLatPairs, 0f)
                }
            }
        }
        assertEquals("ID", decode("country_polygons").first().first)
    }
}
