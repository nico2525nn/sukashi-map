package jp.nico2525.sukashimap.render

import jp.nico2525.sukashimap.data.GeoBounds
import jp.nico2525.sukashimap.data.MapAsset
import jp.nico2525.sukashimap.data.MapVectorRepository
import jp.nico2525.sukashimap.data.PackedRing
import jp.nico2525.sukashimap.model.TransportInfo
import kotlin.math.max

/** Extra layers drawn only for Japan-only maps. */
class JapanLayers(val prefectures: List<PackedRing>, val neighbours: List<PackedRing>, val water: List<PackedRing>)

/** Map datasets for one overlay. Identity equality on purpose: the preview cache compares slices by reference. */
class MapSlice(
    val coastline: List<PackedRing>,
    val japan: JapanLayers? = null,
    /** Framing for a single-point map (prefecture, state or country), if known. */
    val singlePointBounds: GeoBounds? = null,
)

/**
 * Chooses datasets from the anchors only (endpoints and photo GPS), like the Web: testing every route
 * vertex against high-res coastlines cost 60-200 ms per edit and cannot change the answer.
 */
suspend fun prepareMapSlice(info: TransportInfo, repo: MapVectorRepository): MapSlice {
    val points = info.anchors
    val single = points.singleOrNull()
    return when {
        points.isEmpty() -> MapSlice(repo.rings(MapAsset.JAPAN_COAST))
        points.all { repo.isInJapan(it) } -> MapSlice(
            coastline = repo.rings(MapAsset.JAPAN_COAST),
            japan = JapanLayers(repo.rings(MapAsset.JAPAN_PREFECTURES), repo.japanNeighbours(), repo.rings(MapAsset.JAPAN_WATER)),
            singlePointBounds = single?.let { p -> repo.prefectureAt(p)?.bounds?.let(::padPrefecture) ?: GeoBounds.around(p, 1.5, 1.2) },
        )
        points.all { repo.isInUs(it) } -> MapSlice(
            coastline = repo.rings(MapAsset.US_STATES),
            singlePointBounds = single?.let { p ->
                repo.rings(MapAsset.US_STATES).firstOrNull { it.containsPoint(p) }?.bounds ?: GeoBounds.around(p, 4.0, 3.0)
            },
        )
        else -> MapSlice(
            coastline = repo.rings(
                if (MapProjection.select(points).kind == ProjectionKind.ROBINSON) MapAsset.WORLD_COARSE else MapAsset.WORLD_FINE,
            ),
            singlePointBounds = single?.let { repo.countryAt(it, info.photo.countryCode)?.bounds },
        )
    }
}

/** Small prefectures still get a readable frame (at least 1.6° wide). */
private fun padPrefecture(b: GeoBounds): GeoBounds {
    val cx = (b.minLon + b.maxLon) / 2.0
    val cy = (b.minLat + b.maxLat) / 2.0
    val halfW = max((b.maxLon - b.minLon) / 2.0, 0.8)
    val halfH = max((b.maxLat - b.minLat) / 2.0, 1.6 * 0.42)
    return GeoBounds(cx - halfW, cx + halfW, cy - halfH, cy + halfH)
}
