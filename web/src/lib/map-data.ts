import type { Coord } from '@/types'

export type Ring = [number, number][]

interface EncodedRings {
  scale: number
  rings: number[][]
}

export interface Bounds {
  minLon: number
  maxLon: number
  minLat: number
  maxLat: number
}

export interface MapDatasets {
  world: Ring[]
  japanCoast: Ring[]
  japanPrefectures: Ring[]
  japanWater: Ring[]
  usStates: Ring[]
}

export const EMPTY_MAP_DATASETS: MapDatasets = {
  world: [],
  japanCoast: [],
  japanPrefectures: [],
  japanWater: [],
  usStates: [],
}

/** Decodes the delta-encoded integer rings written by scripts/build-web-map-data.py. */
export function decodeRings({ scale, rings }: EncodedRings): Ring[] {
  return rings.map((flat) => {
    const ring: Ring = []
    let x = 0
    let y = 0
    for (let i = 0; i + 1 < flat.length; i += 2) {
      x += flat[i] ?? 0
      y += flat[i + 1] ?? 0
      ring.push([x / scale, y / scale])
    }
    return ring
  })
}

const files = new Map<string, Promise<Ring[]>>()

/** Fetches one ring file once; a failed fetch is forgotten so it can be retried. */
function loadRings(name: string): Promise<Ring[]> {
  const cached = files.get(name)
  if (cached) return cached
  const promise = fetch(`${import.meta.env.BASE_URL}data/${name}.json`).then(async (res) => {
    if (!res.ok) throw new Error(`map asset ${name}: ${res.status}`)
    return decodeRings((await res.json()) as EncodedRings)
  })
  files.set(name, promise)
  promise.catch(() => files.delete(name))
  return promise
}

export function isInJapan({ lon, lat }: Coord): boolean {
  const main = lon >= 122 && lon <= 148 && lat >= 24 && lat <= 47
  // Minamitorishima is administered by Tokyo but lies far east of the main box.
  const minamitorishima = lon >= 153 && lon <= 154.5 && lat >= 23.5 && lat <= 25
  return main || minamitorishima
}

/** Mainland, Alaska, Hawaii and the Aleutians on both sides of the dateline. */
export function isInUs({ lon, lat }: Coord): boolean {
  return (lon <= -60 || lon >= 170) && lat >= 14 && lat <= 84
}

export function needsMapRegions(points: Coord[]): { japan: boolean; us: boolean } {
  return { japan: points.some(isInJapan), us: points.some(isInUs) }
}

/** True when every layer required by these anchors is already loaded. */
export function mapDatasetsReady(points: Coord[], datasets: MapDatasets | null): boolean {
  if (!datasets?.world.length) return false
  const { japan, us } = needsMapRegions(points)
  return (!japan || (datasets.japanCoast.length > 0 && datasets.japanPrefectures.length > 0)) &&
    (!us || datasets.usStates.length > 0)
}

let loaded: MapDatasets = EMPTY_MAP_DATASETS

/**
 * Loads only the layers needed by the anchors, keeping everything already fetched.
 * A pending request for another region is never awaited, so switching from Paris
 * to Tokyo cannot be blocked by (or fail because of) the Paris request.
 */
export async function ensureMapDatasetsFor(points: Coord[]): Promise<MapDatasets> {
  const { japan, us } = needsMapRegions(points)
  const [world, japanLayers, usStates] = await Promise.all([
    loadRings('world_map_coarse'),
    japan
      ? Promise.all([
          loadRings('japan_coastline_highres'),
          loadRings('japan_prefectures'),
          // Lakes are decorative; a missing lake file must not hide the whole map.
          loadRings('japan_waterbodies').catch((err: unknown): Ring[] => {
            console.error(err)
            return []
          }),
        ])
      : null,
    us ? loadRings('us_states') : null,
  ])
  const next: MapDatasets = {
    world,
    japanCoast: japanLayers?.[0] ?? loaded.japanCoast,
    japanPrefectures: japanLayers?.[1] ?? loaded.japanPrefectures,
    japanWater: japanLayers?.[2] ?? loaded.japanWater,
    usStates: usStates ?? loaded.usStates,
  }
  // Keep the same object when nothing new arrived so map caches stay valid.
  const same = (Object.keys(next) as (keyof MapDatasets)[]).every((k) => next[k] === loaded[k])
  if (!same) loaded = next
  return loaded
}

const boundsCache = new WeakMap<Ring, Bounds>()

export function ringBounds(ring: Ring): Bounds {
  const cached = boundsCache.get(ring)
  if (cached) return cached
  const bounds = { minLon: Infinity, maxLon: -Infinity, minLat: Infinity, maxLat: -Infinity }
  for (const [lon, lat] of ring) {
    bounds.minLon = Math.min(bounds.minLon, lon)
    bounds.maxLon = Math.max(bounds.maxLon, lon)
    bounds.minLat = Math.min(bounds.minLat, lat)
    bounds.maxLat = Math.max(bounds.maxLat, lat)
  }
  boundsCache.set(ring, bounds)
  return bounds
}

function pointInRing({ lon, lat }: Coord, ring: Ring): boolean {
  let inside = false
  for (let i = 0, j = ring.length - 1; i < ring.length; j = i++) {
    const [xi, yi] = ring[i] ?? [0, 0]
    const [xj, yj] = ring[j] ?? [0, 0]
    if (yi > lat !== yj > lat && lon < ((xj - xi) * (lat - yi)) / (yj - yi) + xi) inside = !inside
  }
  return inside
}

const enclosingCache = new WeakMap<Ring[], Map<string, Ring | null>>()

export function findEnclosingRing(point: Coord, rings: Ring[]): Ring | null {
  const cache = enclosingCache.get(rings) ?? new Map<string, Ring | null>()
  enclosingCache.set(rings, cache)
  const key = `${point.lon.toFixed(3)}:${point.lat.toFixed(3)}`
  const hit = cache.get(key)
  if (hit !== undefined) return hit
  const found =
    rings.find((ring) => {
      const b = ringBounds(ring)
      const inBox = point.lon >= b.minLon && point.lon <= b.maxLon && point.lat >= b.minLat && point.lat <= b.maxLat
      return inBox && pointInRing(point, ring)
    }) ?? null
  cache.set(key, found)
  return found
}
