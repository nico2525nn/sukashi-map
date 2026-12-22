package jp.nico2525.sukashimap.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

enum class TransportMode(val label: String) { AIRPLANE("フライト"), TRAIN("鉄道"), OTHER("移動"), SPOT("スポット") }

enum class DateDisplay(val label: String) { DATE_ONLY("日付のみ"), DATE_AND_TIME("日時"), NONE("非表示") }

enum class LocationDisplay(val label: String) { NAME("地名"), COORDINATES("緯度・経度"), NONE("非表示") }

enum class End { FROM, TO }

@Serializable
data class Coord(val lon: Double, val lat: Double)

/** A route endpoint: an airport (code = IATA), a station (code = group code) or a free place (code = ""). */
@Serializable
data class Place(val name: String = "", val code: String = "", val coord: Coord? = null)

/** The record the active mode shows. Every mode keeps its own record so switching never loses input. */
@Serializable
sealed interface Leg

/** A leg with a departure and an arrival. */
sealed interface Journey : Leg {
    val from: Place
    val to: Place
    fun withEnds(from: Place, to: Place): Journey
}

@Serializable
@SerialName("flight")
data class Flight(
    val airline: String = "",
    val airlineName: String = "",
    val number: String = "",
    val registration: String = "",
    override val from: Place = Place(),
    override val to: Place = Place(),
) : Journey {
    override fun withEnds(from: Place, to: Place) = copy(from = from, to = to)
}

@Serializable
@SerialName("train")
data class Train(
    val company: String = "",
    val line: String = "",
    val name: String = "",
    val vehicle: String = "",
    override val from: Place = Place(),
    override val to: Place = Place(),
    /** Line keys (`company::line`) the user forced; empty means the shortest transfer path. */
    val via: List<String> = emptyList(),
) : Journey {
    override fun withEnds(from: Place, to: Place) = copy(from = from, to = to)
}

@Serializable
@SerialName("road")
data class Road(
    val title: String = "",
    override val from: Place = Place(),
    override val to: Place = Place(),
) : Journey {
    override fun withEnds(from: Place, to: Place) = copy(from = from, to = to)
}

@Serializable
@SerialName("spot")
data class Spot(val lines: List<String> = listOf("", "", "")) : Leg

data class Photo(
    val coord: Coord? = null,
    val name: String = "",
    val countryCode: String = "",
    val display: LocationDisplay = LocationDisplay.NAME,
)

val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy/MM/dd")
val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

data class TransportInfo(
    val mode: TransportMode = TransportMode.AIRPLANE,
    val flight: Flight = Flight(
        "NH", "ANA (All Nippon Airways)", "1731", "",
        Place("Kansai International Airport", "KIX", Coord(135.244003, 34.427299)),
        Place("Naha Airport", "OKA", Coord(127.646004, 26.195801)),
    ),
    val train: Train = Train(
        "JR東日本", "北陸新幹線", "はくたか 570", "E7系",
        Place("飯山", "001769", Coord(138.359011, 36.845143)),
        Place("東京", "003766", Coord(139.767880, 35.681103)),
    ),
    val road: Road = Road(
        "湘南ドライブ",
        Place("鎌倉", "", Coord(139.5467, 35.3192)),
        Place("箱根湯本", "", Coord(139.1069, 35.2324)),
    ),
    val spot: Spot = Spot(listOf("SHIBUYA SKY", "Tokyo Twilight", "229m Above Ground")),
    /** Resolved ground track (rail geometry or driving route) for TRAIN / OTHER. */
    val track: List<List<Coord>> = emptyList(),
    val photo: Photo = Photo(Coord(135.2440, 34.4342), "Osaka, Japan", "JP"),
    /** Capture date and time; null when the media does not record them, never filled in with a guess. */
    val date: LocalDate? = LocalDate.of(2026, 5, 25),
    val time: LocalTime? = LocalTime.of(15, 40),
    val dateDisplay: DateDisplay = DateDisplay.DATE_ONLY,
) {
    val leg: Leg
        get() = when (mode) {
            TransportMode.AIRPLANE -> flight
            TransportMode.TRAIN -> train
            TransportMode.OTHER -> road
            TransportMode.SPOT -> spot
        }

    val journey: Journey? get() = leg as? Journey

    fun with(leg: Leg): TransportInfo = when (leg) {
        is Flight -> copy(mode = TransportMode.AIRPLANE, flight = leg)
        is Train -> copy(mode = TransportMode.TRAIN, train = leg)
        is Road -> copy(mode = TransportMode.OTHER, road = leg)
        is Spot -> copy(mode = TransportMode.SPOT, spot = leg)
    }

    fun withEnd(end: End, place: Place): TransportInfo {
        val active = journey ?: return this
        return with(if (end == End.FROM) active.withEnds(place, active.to) else active.withEnds(active.from, place))
    }

    fun withPhoto(coord: Coord?, name: String, countryCode: String = "") =
        copy(photo = photo.copy(coord = coord, name = name, countryCode = countryCode))

    /** Coordinates that decide which map datasets are needed (anchors only, never route vertices). */
    val anchors: List<Coord> get() = listOfNotNull(journey?.from?.coord, journey?.to?.coord, photo.coord)

    fun withTaken(taken: LocalDateTime?) = copy(date = taken?.toLocalDate(), time = taken?.toLocalTime())

    /** The full capture time for file metadata; null while either half is unknown. */
    val taken: LocalDateTime? get() = time?.let { date?.atTime(it) }

    val dateText: String?
        get() {
            val day = date?.takeIf { dateDisplay != DateDisplay.NONE }?.format(DAY) ?: return null
            return listOfNotNull(day, time?.takeIf { dateDisplay == DateDisplay.DATE_AND_TIME }?.format(CLOCK)).joinToString(" ")
        }

    /** Location label; COORDINATES never falls back to a (possibly stale) place name. */
    val locationText: String?
        get() {
            val coordText = photo.coord?.let { GeoCoordinate.format(it.lat, it.lon) }
            return when (photo.display) {
                LocationDisplay.NONE -> null
                LocationDisplay.NAME -> photo.name.trim().ifBlank { coordText }
                LocationDisplay.COORDINATES -> coordText
            }?.takeIf { it.isNotBlank() }
        }
}

val Leg.mode: TransportMode
    get() = when (this) {
        is Flight -> TransportMode.AIRPLANE
        is Train -> TransportMode.TRAIN
        is Road -> TransportMode.OTHER
        is Spot -> TransportMode.SPOT
    }

private fun joined(separator: String, vararg parts: String) =
    parts.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(separator)

val Flight.code: String
    get() {
        val carrier = airline.trim().uppercase()
        val num = number.trim().uppercase()
        val bare = if (carrier.isNotEmpty() && num.startsWith(carrier)) num.removePrefix(carrier) else num
        return joined(" ", carrier, bare)
    }

val Leg.summary: String
    get() = when (this) {
        is Flight -> joined(" · ", code, joined(" ✈ ", from.code, to.code)).ifBlank { "Flight" }
        is Train -> joined(" · ", line, joined(" → ", from.name, to.name)).ifBlank { "Train" }
        is Road -> joined(" · ", title, joined(" → ", from.name, to.name)).ifBlank { "Drive" }
        is Spot -> lines.firstOrNull { it.isNotBlank() } ?: "Spot"
    }
