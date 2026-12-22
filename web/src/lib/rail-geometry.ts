import { loadRailLines } from '@/lib/data'
import { HttpError } from '@/lib/errors'
import type { Coord, Train } from '@/types'

const SNAP_DEG = 0.05 // ~5.5 km: a station must be near the line
const GOOD_SNAP_DEG = 0.02 // ~2.2 km: prefer a chain containing both stations
const LINK_DEG = 0.09 // ~10 km: maximum gap between adjacent fragments
const MAX_STEP_DEG = 0.9 // reject corrupted 100 km jumps inside a chain

/** One zigzag varint of an encoded polyline: [delta, next index], or null when truncated. */
function readDelta(encoded: string, start: number): [number, number] | null {
  let result = 0
  let shift = 0
  for (let index = start; index < encoded.length; index++) {
    const byte = encoded.charCodeAt(index) - 63
    result |= (byte & 0x1f) << shift
    shift += 5
    if (byte < 0x20) return [result & 1 ? ~(result >> 1) : result >> 1, index + 1]
  }
  return null
}

/** Google encoded polyline (lat first) at 1e-5 precision. */
export function decodePolyline(encoded: string): Coord[] {
  const points: Coord[] = []
  let lat = 0
  let lon = 0
  let index = 0
  while (index < encoded.length) {
    const dLat = readDelta(encoded, index)
    const dLon = dLat && readDelta(encoded, dLat[1])
    if (!dLat || !dLon) return points
    lat += dLat[0]
    lon += dLon[0]
    index = dLon[1]
    points.push({ lat: lat / 1e5, lon: lon / 1e5 })
  }
  return points
}

const geometryCache = new Map<string, Promise<Coord[][]>>()

function fetchGeometry(key: string): Promise<Coord[][]> {
  const cached = geometryCache.get(key)
  if (cached) return cached
  const url = `${import.meta.env.BASE_URL}data/rail_geometry/${key}.json`
  const promise = fetch(url, { signal: AbortSignal.timeout(5000) }).then(async (res) => {
    if (!res.ok) throw new HttpError(url, res.status)
    const data = (await res.json()) as { chains?: string[] }
    return (data.chains ?? []).map(decodePolyline).filter((chain) => chain.length >= 2)
  })
  geometryCache.set(key, promise)
  promise.catch(() => geometryCache.delete(key))
  return promise
}

function distance(a: Coord, b: Coord): number {
  return Math.hypot((a.lon - b.lon) * Math.cos(((a.lat + b.lat) / 2) * (Math.PI / 180)), a.lat - b.lat)
}

/** Dijkstra on a small adjacency list (a few thousand nodes at most). */
function shortestPath(adjacency: Map<number, number>[], source: number, sink: number): number[] {
  const dist = adjacency.map(() => Infinity)
  const previous = adjacency.map(() => -1)
  const done = adjacency.map(() => false)
  dist[source] = 0
  for (;;) {
    let current = -1
    dist.forEach((d, i) => {
      if (!done[i] && d < Infinity && (current < 0 || d < (dist[current] ?? Infinity))) current = i
    })
    if (current < 0 || current === sink) break
    done[current] = true
    for (const [to, cost] of adjacency[current] ?? []) {
      const candidate = (dist[current] ?? Infinity) + cost
      if (!done[to] && candidate < (dist[to] ?? Infinity)) {
        dist[to] = candidate
        previous[to] = current
      }
    }
  }
  const path: number[] = []
  for (let at = sink; at !== -1; at = previous[at] ?? -1) path.unshift(at)
  return path[0] === source ? path : []
}

function nearest(points: Coord[], from: number, to: number, target: Coord): { index: number; distance: number } {
  let best = { index: -1, distance: Infinity }
  for (let i = from; i <= to; i++) {
    const d = distance(points[i] ?? target, target)
    if (d < best.distance) best = { index: i, distance: d }
  }
  return best
}

function withStations(departure: Coord, track: Coord[], arrival: Coord): Coord[][] {
  const result: Coord[] = []
  for (const point of [departure, ...track, arrival]) {
    const last = result.at(-1)
    if (!last || distance(last, point) > 1e-6) result.push(point)
  }
  return result.length >= 2 ? [result] : []
}

/**
 * Picks the actual track between two stations. A chain containing both stations
 * is sliced directly; otherwise every vertex becomes a graph node, fragments are
 * linked at nearby endpoints, and the shortest connected path wins. This avoids
 * both "draw the whole line" and "jump across the country" through corrupted
 * stitches, and adds short spurs where the geometry stops before a station.
 */
export function selectRouteFromChains(chains: Coord[][], departure: Coord, arrival: Coord): Coord[][] {
  const points = chains.filter((c) => c.length >= 2).flat()
  const ranges: { start: number; end: number }[] = []
  for (const chain of chains.filter((c) => c.length >= 2)) {
    const start = ranges.at(-1) ? (ranges.at(-1)?.end ?? 0) + 1 : 0
    ranges.push({ start, end: start + chain.length - 1 })
  }
  const stepOk = (i: number) => distance(points[i] ?? departure, points[i + 1] ?? departure) <= MAX_STEP_DEG

  const direct = ranges
    .map(({ start, end }) => {
      const dep = nearest(points, start, end, departure)
      const arr = nearest(points, start, end, arrival)
      if (dep.distance > GOOD_SNAP_DEG || arr.distance > GOOD_SNAP_DEG) return null
      const [low, high] = [Math.min(dep.index, arr.index), Math.max(dep.index, arr.index)]
      let length = 0
      for (let i = low; i < high; i++) {
        if (!stepOk(i)) return null
        length += distance(points[i] ?? departure, points[i + 1] ?? departure)
      }
      return { dep: dep.index, arr: arr.index, length }
    })
    .filter((c) => c != null)
    .toSorted((a, b) => a.length - b.length)[0]
  if (direct) {
    const slice = points.slice(Math.min(direct.dep, direct.arr), Math.max(direct.dep, direct.arr) + 1)
    return withStations(departure, direct.dep <= direct.arr ? slice : slice.toReversed(), arrival)
  }

  const source = points.length
  const sink = source + 1
  const adjacency = Array.from({ length: sink + 1 }, () => new Map<number, number>())
  const link = (a: number, b: number, cost: number) => {
    adjacency[a]?.set(b, cost)
    adjacency[b]?.set(a, cost)
  }
  ranges.forEach(({ start, end }, chain) => {
    // A 100 km jump means the generator stitched unrelated fragments.
    for (let i = start; i < end; i++) if (stepOk(i)) link(i, i + 1, distance(points[i] ?? departure, points[i + 1] ?? departure))
    ranges.forEach((other, otherChain) => {
      if (otherChain <= chain) return
      for (const a of [start, end]) {
        for (const b of [other.start, other.end]) {
          const gap = distance(points[a] ?? departure, points[b] ?? departure)
          if (gap <= LINK_DEG) link(a, b, gap)
        }
      }
    })
    const dep = nearest(points, start, end, departure)
    const arr = nearest(points, start, end, arrival)
    if (dep.distance <= SNAP_DEG) link(source, dep.index, dep.distance)
    if (arr.distance <= SNAP_DEG) link(arr.index, sink, arr.distance)
  })
  if (!adjacency[source]?.size || !adjacency[sink]?.size) return []
  const track = shortestPath(adjacency, source, sink)
    .filter((node) => node < points.length)
    .map((node) => points[node])
    .filter((p): p is Coord => p != null)
  return track.length ? withStations(departure, track, arrival) : []
}

/**
 * The track polyline between the two stations of a line. Geometry files are a
 * few hundred bytes and fetched only for the selected line.
 */
export async function loadTrainRoute(train: Train): Promise<Coord[][]> {
  const { from, to } = train
  if (!train.line.trim() || !from.coord || !to.coord) return []
  const lines = await loadRailLines()
  const exact = lines.find((e) => e.line === train.line && e.company === train.company && e.geometryKey)
  // Entries without a company may use the line only when the name is unambiguous;
  // never merge JR East / Central / West by name alone.
  const byName = lines.filter((e) => e.line === train.line && e.geometryKey)
  const line = exact ?? (!train.company.trim() && byName.length === 1 ? byName[0] : undefined)
  if (!line?.geometryKey) return []
  return selectRouteFromChains(await fetchGeometry(line.geometryKey), from.coord, to.coord)
}
