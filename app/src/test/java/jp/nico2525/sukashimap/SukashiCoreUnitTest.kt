package jp.nico2525.sukashimap

import jp.nico2525.sukashimap.data.AirlineEntry
import jp.nico2525.sukashimap.data.AirlinesCatalog
import jp.nico2525.sukashimap.data.keepUnreadable
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import jp.nico2525.sukashimap.data.RailwayRepository
import jp.nico2525.sukashimap.data.StyleCodec
import jp.nico2525.sukashimap.data.shouldUsePhotoAsVia
import jp.nico2525.sukashimap.data.simplifyRdpMeters
import jp.nico2525.sukashimap.export.awaitWhileMoving
import jp.nico2525.sukashimap.export.exifLocationFor
import jp.nico2525.sukashimap.export.shrinkWarning
import jp.nico2525.sukashimap.export.videoTakenAt
import jp.nico2525.sukashimap.model.Coord
import jp.nico2525.sukashimap.model.Corner
import jp.nico2525.sukashimap.model.CropAspectPreset
import jp.nico2525.sukashimap.model.CropFrameSettings
import jp.nico2525.sukashimap.model.DateDisplay
import jp.nico2525.sukashimap.model.End
import jp.nico2525.sukashimap.model.Flight
import jp.nico2525.sukashimap.model.GeoCoordinate
import jp.nico2525.sukashimap.model.LocationDisplay
import jp.nico2525.sukashimap.model.NormOffset
import jp.nico2525.sukashimap.model.OverlayFont
import jp.nico2525.sukashimap.model.OverlayStyle
import jp.nico2525.sukashimap.model.Place
import jp.nico2525.sukashimap.model.Road
import jp.nico2525.sukashimap.model.Spot
import jp.nico2525.sukashimap.model.TextRole
import jp.nico2525.sukashimap.model.Train
import jp.nico2525.sukashimap.model.TransportInfo
import jp.nico2525.sukashimap.model.TransportMode
import jp.nico2525.sukashimap.model.code
import jp.nico2525.sukashimap.model.summary
import jp.nico2525.sukashimap.render.MapProjection
import jp.nico2525.sukashimap.render.ProjectionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.math.sin

class SukashiCoreUnitTest {
    @Test
    fun exifLocationUsesOnlyVisiblePhotoCoordinates() {
        val visible = TransportInfo().withPhoto(Coord(135.2440, 34.4342), "Osaka")
        assertEquals(Coord(135.2440, 34.4342), exifLocationFor(visible))
        assertNull(exifLocationFor(visible.copy(photo = visible.photo.copy(display = LocationDisplay.NONE))))
        // Departure/arrival coordinates must never become the camera location.
        val noPhoto = visible.withPhoto(null, "").with(Flight(from = Place("HND", "HND", Coord(139.7798, 35.5523)), to = Place("OKA", "OKA", Coord(127.6459, 26.1958))))
        assertNull(exifLocationFor(noPhoto))
    }

    @Test
    fun switchingModesKeepsEveryRecordAndLegFollowsTheMode() {
        val info = TransportInfo().copy(mode = TransportMode.TRAIN)
        val edited = info.with(info.train.copy(name = "のぞみ 1")).copy(mode = TransportMode.AIRPLANE).copy(mode = TransportMode.TRAIN)
        assertEquals("のぞみ 1", (edited.leg as Train).name)
        assertEquals(TransportMode.OTHER, edited.with(Road("Drive")).mode)
        val swapped = edited.withEnd(End.FROM, Place("京都")).withEnd(End.TO, Place("新大阪"))
        assertEquals("京都", swapped.train.from.name)
        assertEquals("新大阪", swapped.train.to.name)
        assertEquals(TransportInfo().flight, swapped.flight)
    }

    @Test
    fun anchorsAndLabelsComeFromTheActiveLeg() {
        val spot = TransportInfo(mode = TransportMode.SPOT).withPhoto(Coord(139.7022, 35.6585), "")
        assertEquals(listOf(Coord(139.7022, 35.6585)), spot.anchors)
        assertEquals("SHIBUYA SKY", spot.leg.summary)
        assertEquals("NH 1731 · KIX ✈ OKA", TransportInfo().leg.summary)
        assertEquals("Spot", Spot().summary)
    }

    @Test
    fun locationAndDateTextRespectDisplayModes() {
        val info = TransportInfo().withTaken(LocalDateTime.of(2026, 5, 25, 15, 40))
        assertEquals("2026/05/25", info.dateText)
        assertEquals("2026/05/25 15:40", info.copy(dateDisplay = DateDisplay.DATE_AND_TIME).dateText)
        assertNull(info.copy(dateDisplay = DateDisplay.NONE).dateText)
        assertNull(info.withTaken(null).dateText)
        // A day the user entered alone is shown, but never completed with an invented time.
        val dayOnly = info.copy(time = null, dateDisplay = DateDisplay.DATE_AND_TIME)
        assertEquals("2026/05/25", dayOnly.dateText)
        assertNull(dayOnly.taken)
        assertEquals("Osaka, Japan", info.locationText)
        val coords = info.copy(photo = info.photo.copy(display = LocationDisplay.COORDINATES))
        assertEquals("34.43420°N, 135.24400°E", coords.locationText)
        // COORDINATES never falls back to a stale place name.
        assertNull(coords.withPhoto(null, "Osaka").locationText)
    }

    @Test
    fun projectionSelectsMercatorForDomesticAndRobinsonForTransPacific() {
        val domestic = MapProjection.select(listOf(Coord(135.244, 34.427), Coord(127.646, 26.196)))
        assertEquals(ProjectionKind.SCALED_MERCATOR, domestic.kind)
        assertFalse(domestic.wrapAntimeridian)
        val pacific = MapProjection.select(listOf(Coord(139.780, 35.552), Coord(-157.922, 21.319)))
        assertEquals(ProjectionKind.ROBINSON, pacific.kind)
        assertTrue(pacific.wrapAntimeridian)
        assertTrue(pacific.projectX(-157.922, 21.319) > pacific.projectX(139.780, 35.552))
        assertTrue(abs(pacific.normalizeLon(0.5) - pacific.normalizeLon(-0.5)) > 170.0)
    }

    @Test
    fun photoWaypointIsOnlyUsedWhenItDoesNotCreateALargeDetour() {
        val tokyo = Coord(139.767, 35.681)
        val osaka = Coord(135.502, 34.694)
        assertTrue(shouldUsePhotoAsVia(tokyo, osaka, Coord(138.2, 35.45)))
        assertFalse(shouldUsePhotoAsVia(tokyo, osaka, Coord(121.47, 31.23)))
    }

    @Test
    fun iterativeRdpHandles100kPointsWithoutStackOverflow() {
        val massive = List(100_000) { Coord(135.0 + it * 0.00005, 35.0 + sin(it * 0.01) * 0.02) }
        val simplified = simplifyRdpMeters(massive, 150.0)
        assertTrue(simplified.size in 2..2000)
        assertEquals(massive.first(), simplified.first())
        assertEquals(massive.last(), simplified.last())
    }

    @Test
    fun rdpSimplificationReducesCollinearPointsWhilePreservingCorners() {
        val pts = listOf(Coord(139.5000, 35.3), Coord(139.5005, 35.3), Coord(139.5010, 35.3), Coord(139.52, 35.3), Coord(139.52, 35.33))
        assertEquals(listOf(pts.first(), Coord(139.52, 35.3), pts.last()), simplifyRdpMeters(pts, 150.0))
    }

    @Test
    fun flightCodeDeduplicatesRepeatedCarrierPrefix() {
        assertEquals("NH 1731", Flight(airline = "NH", number = "1731").code)
        assertEquals("NH 1731", Flight(airline = "NH", number = "NH1731").code)
        assertEquals("NH", Flight(airline = "NH", number = "NH").code)
    }

    @Test
    fun shinkansenCorridorExpandsConnectedCorridorsAndExcludesDisconnectedNishiKyushu() {
        val hokuriku = RailwayRepository.expandedCorridorLines("北陸新幹線")
        assertTrue(listOf("北陸新幹線", "上越新幹線", "東北新幹線").all { it in hokuriku })
        val kyushu = RailwayRepository.expandedCorridorLines("九州新幹線")
        assertTrue("東海道新幹線" in kyushu && "山陽新幹線" in kyushu)
        assertFalse("西九州新幹線" in kyushu)
        assertEquals("山手線 (JR東日本)", RailwayRepository.formatViaChipLabel("JR東日本::山手線"))
    }

    @Test
    fun cropAspectFlipsPortraitLandscapeAndSupportsFreeAspect() {
        assertEquals(0.8f, CropFrameSettings(aspectPreset = CropAspectPreset.RATIO_4_5).effectiveAspect(1920, 1080), 1e-4f)
        assertEquals(1.25f, CropFrameSettings(aspectPreset = CropAspectPreset.RATIO_4_5, isLandscapeOrientation = true).effectiveAspect(1920, 1080), 1e-4f)
        assertEquals(1.6f, CropFrameSettings(aspectPreset = CropAspectPreset.FREE, freeAspectRatio = 1.6f).effectiveAspect(1920, 1080), 1e-4f)
    }

    @Test
    fun coordinateFormattingUsesPreciseDecimalsAndHemispheres() {
        assertEquals("35.65850°N, 139.70220°E", GeoCoordinate.format(35.6585, 139.7022))
        assertEquals("39.23726°N, 123.15003°W", GeoCoordinate.format(39.237255, -123.15003166666666))
        assertEquals("33.86880°S, 151.20930°W", GeoCoordinate.format(-33.8688, -151.2093))
        assertEquals("0.00000°N, 0.00000°E", GeoCoordinate.format(0.0, 0.0))
    }

    @Test
    fun coordinateParserAcceptsDecimalAndDmsForms() {
        assertEquals(35.6585, GeoCoordinate.parseLatitude("35.6585")!!, 1e-9)
        assertEquals(-33.8688, GeoCoordinate.parseLatitude("33°52'7.68\"S")!!, 1e-6)
        assertEquals(35.6585, GeoCoordinate.parseLatitude("N 35.6585")!!, 1e-9)
        assertEquals(139.7022, GeoCoordinate.parseLongitude("E139.7022")!!, 1e-9)
        assertEquals(-123.15003, GeoCoordinate.parseLongitude("123°9'0.11\"W")!!, 1e-5)
        assertEquals(-123.15, GeoCoordinate.parseLongitude("-123.15")!!, 1e-9)
    }

    @Test
    fun coordinateParserRejectsOutOfRangeAndGarbage() {
        listOf("91", "-90.0001", "", "35.6W", "35°60'0\"N", "35°0'60\"N", "1.2.3").forEach { assertNull(it, GeoCoordinate.parseLatitude(it)) }
        listOf("180.5", "not a coordinate", "139.7S", "..", "-180.0001").forEach { assertNull(it, GeoCoordinate.parseLongitude(it)) }
    }

    @Test
    fun coordinateParserHandlesNegativeDmsDecimalCommaAndBoundaries() {
        assertEquals(-33.8688, GeoCoordinate.parseLatitude("-33°52'7.68\"")!!, 1e-6)
        assertEquals(-0.5, GeoCoordinate.parseLatitude("-0°30'0\"")!!, 1e-9)
        listOf("48,8587", "48,8587 N", "48,8587°N").forEach { assertEquals(48.8587, GeoCoordinate.parseLatitude(it)!!, 1e-9) }
        assertEquals(90.0, GeoCoordinate.parseLatitude("90")!!, 1e-9)
        assertEquals(-180.0, GeoCoordinate.parseLongitude("180W")!!, 1e-9)
    }

    @Test
    fun legacyFlatStyleJsonMigratesToPlacementsAndRoleSizes() {
        val style = StyleCodec.decodeStyle(
            """{"font":"BARLOW","textScale":1.4,"mapBoxScale":0.8,"titleScale":1.2,"textCorner":"TOP_LEFT",
               "mapFreePos":{"x":0.3,"y":0.7},"mapInternalZoom":2.0,"mapInternalPanX":0.1,"textColorArgb":-16777216}""",
        )
        assertEquals(OverlayFont.BARLOW, style.font)
        assertEquals(1.4f, style.text.scale, 1e-6f)
        assertEquals(Corner.TOP_LEFT, style.text.corner)
        assertEquals(0.8f, style.map.scale, 1e-6f)
        assertEquals(NormOffset(0.3f, 0.7f), style.map.free)
        assertEquals(1.2f, style.size(TextRole.TITLE), 1e-6f)
        assertEquals(1f, style.size(TextRole.DATE), 1e-6f)
        assertEquals(2f, style.zoom, 1e-6f)
        assertEquals(0.1f, style.pan.x, 1e-6f)
        assertEquals(-16777216, style.textColor)
    }

    @Test
    fun currentStyleRoundTripsAndLegacyPresetsMigrate() {
        val style = OverlayStyle(sizes = mapOf(TextRole.DATE to 1.5f)).withLayoutReset().copy(zoom = 3f)
        assertEquals(style, StyleCodec.decodeStyle(StyleCodec.json.encodeToString(OverlayStyle.serializer(), style)))
        val presets = StyleCodec.decodePresets("""[{"id":"custom_1","name":"Mine","style":{"font":"DM_SANS","mapCorner":"TOP_RIGHT"}}]""")
        assertEquals("Mine", presets.single().name)
        assertEquals(Corner.TOP_RIGHT, presets.single().style.map.corner)
        assertTrue(presets.single().isCustom)
    }

    @Test
    fun unreadableSavedStateIsKeptBeforeItCanBeOverwritten() {
        val presets = stringPreferencesKey("saved_style_presets")
        val style = stringPreferencesKey("saved_overlay_style")
        val prefs = mutablePreferencesOf(presets to "[{broken", style to """{"font":"BARLOW"}""")
        prefs.keepUnreadable()
        assertEquals("[{broken", prefs[stringPreferencesKey("saved_style_presets_unreadable")])
        assertNull(prefs[stringPreferencesKey("saved_overlay_style_unreadable")])
    }

    @Test
    fun failureReasonsTellRateLimitTimeoutAndOfflineApart() {
        assertEquals("アクセスが集中しています", failureReason(HttpException(429)))
        assertEquals("サーバーエラー 503", failureReason(HttpException(503)))
        assertEquals("タイムアウト", failureReason(java.net.SocketTimeoutException()))
        assertEquals("通信エラー", failureReason(java.net.UnknownHostException()))
    }

    @Test
    fun videoCreationTimeIsLocalisedAndTheUnsetEpochIsUnknown() {
        val tokyo = ZoneId.of("Asia/Tokyo")
        assertEquals(LocalDateTime.of(2026, 3, 5, 8, 6, 7), videoTakenAt("20260304T230607.000Z", tokyo))
        assertNull(videoTakenAt("19040101T000000.000Z", tokyo))
    }

    @Test
    fun exportWatchdogOnlyStopsAnEncoderThatStandsStill() = runTest {
        val slow = CompletableDeferred<Unit>()
        var progress = 0
        val job = launch { awaitWhileMoving(slow, stallMs = 30_000, pollMs = 500) { progress } }
        repeat(60) { // 20 minutes, one step every 20 s
            delay(20_000)
            progress++
        }
        assertTrue(job.isActive)
        slow.complete(Unit)
        job.join()
        assertFalse(job.isCancelled)

        val stuck = runCatching { awaitWhileMoving(CompletableDeferred<Unit>(), stallMs = 30_000, pollMs = 500) { 0 } }
        assertTrue(stuck.exceptionOrNull() is java.io.IOException)
    }

    @Test
    fun aShrunkVideoIsReportedButRotationAndAlignmentAreNot() {
        assertTrue(shrinkWarning(240 to 180, 176 to 128).orEmpty().contains("176×128"))
        assertEquals(null, shrinkWarning(1080 to 1920, 1920 to 1080))
        assertEquals(null, shrinkWarning(1919 to 1079, 1918 to 1078))
    }

    @Test
    fun historyRoundTripsLegsAndKeepsFivePerModeNewestFirst() {
        val trains = (1..7).map { Train(line = "L$it") }
        val history = (trains + Flight(number = "1")).fold(emptyList<jp.nico2525.sukashimap.model.Leg>()) { acc, leg -> StyleCodec.withEntry(acc, leg) }
        assertEquals(listOf("L7", "L6", "L5", "L4", "L3"), history.filterIsInstance<Train>().map { it.line })
        assertEquals(1, history.filterIsInstance<Flight>().size)
        assertEquals(history, StyleCodec.decodeHistory(StyleCodec.encodeHistory(history)))
        assertEquals(1, StyleCodec.withEntry(listOf(Train(line = "A")), Train(line = "A")).size)
    }

    @Test
    fun airlinesSearchFindsAnaAndJalFirst() {
        val file = listOf(File("src/main/assets/airlines.tsv"), File("app/src/main/assets/airlines.tsv")).first { it.exists() }
        val all = file.readLines().filter { it.isNotBlank() }.map { it.split('\t') }.map { AirlineEntry(it[0], it[1], it[2]) }
        assertEquals("NH", AirlinesCatalog.search(all, "NH").first().code)
        assertEquals("NH", AirlinesCatalog.search(all, "ANA").first().code)
        assertEquals("JL", AirlinesCatalog.search(all, "JAL").first().code)
    }
}
