package jp.nico2525.sukashimap.data

import android.content.Context
import android.database.Cursor
import jp.nico2525.sukashimap.model.Coord
import jp.nico2525.sukashimap.model.Place
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AirportRecord(val iata: String, val icao: String, val name: String, val city: String, val country: String, val coord: Coord) {
    val code: String get() = iata.ifBlank { icao }
    val place: Place get() = Place(name, code, coord)
}

private const val COLUMNS = "iata, icao, name, city, country, latitude, longitude"
private val POPULAR = listOf("HND", "NRT", "KIX", "ITM", "CTS", "FUK", "OKA", "NGO", "SDJ", "HIJ", "ICN", "TPE", "SIN", "HNL", "LAX", "LHR")

private fun Cursor.toAirport() = AirportRecord(
    getString(0).orEmpty(), getString(1).orEmpty(), getString(2).orEmpty(), getString(3).orEmpty(), getString(4).orEmpty(),
    Coord(getDouble(6), getDouble(5)),
)

private fun hiraganaToKatakana(input: String) = input.map { if (it in 'ぁ'..'ゖ') it + 0x60 else it }.joinToString("")

class AirportRepository(private val context: Context) {
    private val db = lazy { context.openAssetDatabase("airports.db", "sukashi_airports_v1.db", 100_000L) }

    /** Japanese names / readings → IATA codes in hub priority order (OKA before ISG, LHR before LGW). */
    private val aliases by lazy { context.tsv("airport_aliases.tsv").map { it[0] to it[1].split(',') } }

    private fun byIata(codes: List<String>): List<AirportRecord> =
        db.value.rows("SELECT $COLUMNS FROM airports WHERE iata IN (${codes.joinToString(",") { "?" }})", codes) { it.toAirport() }
            .sortedBy { codes.indexOf(it.iata) }

    suspend fun findByCode(code: String): AirportRecord? = withContext(Dispatchers.IO) {
        val clean = code.trim().uppercase().ifEmpty { return@withContext null }
        db.value.rows(
            "SELECT $COLUMNS FROM airports WHERE UPPER(iata) = ? OR UPPER(icao) = ? ORDER BY CASE WHEN UPPER(iata) = ? THEN 0 ELSE 1 END LIMIT 1",
            listOf(clean, clean, clean),
        ) { it.toAirport() }.firstOrNull()
    }

    suspend fun search(query: String, limit: Int = 20): List<AirportRecord> = withContext(Dispatchers.IO) {
        val raw = query.trim()
        if (raw.isEmpty()) return@withContext byIata(POPULAR)
        val cleaned = raw.removeSuffix("国際空港").removeSuffix("空港").trim()
        val kana = hiraganaToKatakana(cleaned)
        val aliasCodes = if (cleaned.isEmpty()) emptyList() else aliases.filter { (key, _) ->
            listOf(cleaned, kana).any { it.isNotEmpty() && (key.contains(it) || it.contains(key)) }
        }.flatMap { it.second }.distinct()
        val like = "%$raw%"
        val prefix = "$raw%"
        val matches = db.value.rows(
            """
            SELECT $COLUMNS FROM airports
            WHERE iata LIKE ? OR icao LIKE ? OR city LIKE ? OR name LIKE ?
            ORDER BY CASE
                WHEN UPPER(iata) = UPPER(?) THEN 1 WHEN UPPER(icao) = UPPER(?) THEN 2
                WHEN UPPER(iata) LIKE UPPER(?) THEN 3 WHEN UPPER(icao) LIKE UPPER(?) THEN 4
                WHEN UPPER(city) LIKE UPPER(?) THEN 5 WHEN UPPER(name) LIKE UPPER(?) THEN 6 ELSE 7
            END, CASE WHEN iata != '' THEN 0 ELSE 1 END, name ASC
            LIMIT ?
            """.trimIndent(),
            listOf(like, like, like, like, raw, raw, prefix, prefix, prefix, prefix, limit),
        ) { it.toAirport() }
        val aliased = if (aliasCodes.isEmpty()) emptyList() else byIata(aliasCodes)
        (aliased + matches).distinctBy { "${it.iata}:${it.icao}" }.take(maxOf(limit, aliased.size))
    }
}
