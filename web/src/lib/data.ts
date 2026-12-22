import { failureReason, HttpError } from '@/lib/errors'
import { formatLatLon } from '@/lib/geo'
import type { AirlineEntry, AirportRecord, Coord, RailLineEntry, StationRecord } from '@/types'

export interface PlaceCandidate {
  name: string
  subtitle: string
  coord: Coord
}

const curatedPlaces: PlaceCandidate[] = (
  [
    ['鎌倉', '神奈川県鎌倉市', 35.3192, 139.5467],
    ['箱根湯本', '神奈川県足柄下郡箱根町', 35.2324, 139.1069],
    ['江ノ島', '神奈川県藤沢市', 35.2998, 139.4803],
    ['熱海', '静岡県熱海市', 35.1036, 139.0777],
    ['河口湖', '山梨県南都留郡富士河口湖町', 35.5171, 138.7518],
    ['軽井沢', '長野県北佐久郡軽井沢町', 36.3427, 138.6352],
    ['日光東照宮', '栃木県日光市', 36.7581, 139.5989],
    ['東京タワー', '東京都港区', 35.6586, 139.7454],
    ['渋谷スカイ', '東京都渋谷区', 35.6585, 139.7022],
    ['横浜みなとみらい', '神奈川県横浜市', 35.455, 139.6313],
    ['京都嵐山', '京都府京都市', 35.0116, 135.6767],
    ['天橋立', '京都府宮津市', 35.57, 135.1917],
    ['淡路島', '兵庫県淡路市', 34.5947, 135.0203],
    ['しまなみ海道（尾道）', '広島県尾道市', 34.4048, 133.1932],
    ['出雲大社', '島根県出雲市', 35.402, 132.6854],
    ['阿蘇草千里', '熊本県阿蘇市', 32.8851, 131.0518],
    ['別府温泉', '大分県別府市', 33.2795, 131.4975],
    ['美ら海水族館', '沖縄県国頭郡本部町', 26.6943, 127.8779],
    ['小樽運河', '北海道小樽市', 43.1994, 141.0018],
    ['知床五湖', '北海道斜里郡斜里町', 44.1228, 145.0805],
    ['Honolulu', 'Hawaii, United States', 21.3069, -157.8583],
    ['San Francisco', 'California, United States', 37.7749, -122.4194],
    ['New York', 'New York, United States', 40.7128, -74.006],
    ['London St Pancras', 'United Kingdom', 51.5319, -0.1263],
    ['Paris Gare du Nord', 'France', 48.8809, 2.3553],
    ['Taipei Main Station', 'Taiwan', 25.0478, 121.517],
    ['Seoul Station', 'South Korea', 37.5547, 126.9707],
  ] as const
).map(([name, subtitle, lat, lon]) => ({ name, subtitle, coord: { lat, lon } }))

const POPULAR_AIRPORTS = ['HND', 'NRT', 'KIX', 'ITM', 'OKA', 'CTS', 'FUK', 'NGO', 'LAX', 'JFK', 'LHR', 'CDG', 'HNL', 'SIN', 'ICN']
const LIMIT = 24

async function fetchJson<T>(url: string | URL, timeoutMs = 10_000): Promise<T> {
  const res = await fetch(url, { signal: AbortSignal.timeout(timeoutMs) })
  if (!res.ok) throw new HttpError(String(url), res.status)
  return (await res.json()) as T
}

/** A bundled JSON list, fetched once; failures are forgotten so a retry can succeed. */
function bundled<T>(name: string): () => Promise<T[]> {
  let promise: Promise<T[]> | null = null
  return () => {
    promise ??= fetchJson<T[]>(`${import.meta.env.BASE_URL}data/${name}.json`).catch((err: unknown) => {
      promise = null
      throw err
    })
    return promise
  }
}

const loadAirlines = bundled<AirlineEntry>('airlines')
const loadAirports = bundled<AirportRecord>('airports')
const loadStations = bundled<StationRecord>('stations')
export const loadRailLines = bundled<RailLineEntry>('rail_lines')

const matches = (query: string, ...fields: string[]) => fields.some((field) => field.toUpperCase().includes(query))

export async function searchAirlines(query: string): Promise<AirlineEntry[]> {
  const q = query.trim().toUpperCase()
  return (await loadAirlines()).filter((a) => matches(q, a.code, a.shortName, a.fullName)).slice(0, 30)
}

export async function searchAirports(query: string): Promise<AirportRecord[]> {
  const q = query.trim().toUpperCase()
  const list = await loadAirports()
  return q ? list.filter((a) => matches(q, a.iata, a.icao, a.name, a.city)).slice(0, LIMIT) : list.filter((a) => POPULAR_AIRPORTS.includes(a.iata))
}

export async function findAirportByIata(code: string): Promise<AirportRecord | null> {
  const c = code.trim().toUpperCase()
  return (await loadAirports()).find((a) => a.iata === c) ?? null
}

/** Stations of the chosen line and operator only; never mixes same-name lines of other companies. */
export async function searchStations(query: string, line: string, company: string): Promise<StationRecord[]> {
  const q = query.trim().toUpperCase()
  return (await loadStations())
    .filter((s) => (!line.trim() || s.line === line.trim()) && (!company.trim() || s.company === company.trim()))
    .filter((s) => matches(q, s.name, s.line, s.company))
    .slice(0, LIMIT)
}

export async function searchRailLines(query: string): Promise<RailLineEntry[]> {
  const q = query.trim().toUpperCase()
  return (await loadRailLines()).filter((l) => matches(q, l.line, l.company)).slice(0, LIMIT)
}

interface PhotonResponse {
  features?: { geometry?: { coordinates?: [number, number] }; properties?: Record<string, string | undefined> }[]
}

export interface PlaceSearch {
  places: PlaceCandidate[]
  /** Why the online half is missing; null when the list is complete. */
  failure: string | null
}

/** Curated places plus Photon geocoding. Offline the curated matches are still returned, marked with [failure]. */
export async function searchPlaces(query: string, bias: Coord | null): Promise<PlaceSearch> {
  const q = query.trim()
  const local = curatedPlaces.filter((p) => matches(q.toUpperCase(), p.name, p.subtitle))
  if (!q) return { places: local.slice(0, 18), failure: null }
  const url = new URL('https://photon.komoot.io/api/')
  url.searchParams.set('q', q)
  url.searchParams.set('limit', '12')
  if (bias) {
    url.searchParams.set('lat', String(bias.lat))
    url.searchParams.set('lon', String(bias.lon))
  }
  let failure: string | null = null
  const json = await fetchJson<PhotonResponse>(url, 4500).catch((err: unknown): PhotonResponse => {
    console.error(err)
    failure = failureReason(err)
    return {}
  })
  const remote = (json.features ?? []).flatMap((f): PlaceCandidate[] => {
    const [lon, lat] = f.geometry?.coordinates ?? []
    const props = f.properties ?? {}
    const name = props.name ?? props.city ?? ''
    if (lon == null || lat == null || !name) return []
    const subtitle = [...new Set([props.city, props.state, props.country])].filter((v) => v && v !== name).join(', ')
    return [{ name, subtitle, coord: { lat, lon } }]
  })
  const unique = new Map([...local, ...remote].map((p) => [`${p.name}:${p.coord.lat.toFixed(2)}:${p.coord.lon.toFixed(2)}`, p]))
  return { places: [...unique.values()].slice(0, 20), failure }
}

let lastNominatim = 0
const reverseCache = new Map<string, string>()

/**
 * Region / country label for a coordinate, rate-limited to Nominatim's 1 request per second.
 * Rejects when the lookup fails, so a failure is neither cached nor mistaken for a place name.
 */
export async function reverseGeocode(coord: Coord): Promise<string> {
  const key = `${coord.lat.toFixed(4)},${coord.lon.toFixed(4)}`
  const cached = reverseCache.get(key)
  if (cached) return cached
  await new Promise((resolve) => setTimeout(resolve, Math.max(0, 1100 - (Date.now() - lastNominatim))))
  lastNominatim = Date.now()
  const url = new URL('https://nominatim.openstreetmap.org/reverse')
  for (const [k, v] of Object.entries({ format: 'jsonv2', lat: coord.lat, lon: coord.lon, zoom: 14, addressdetails: 1, 'accept-language': 'ja,en' })) {
    url.searchParams.set(k, String(v))
  }
  const json = await fetchJson<{ display_name?: string; address?: Record<string, string | undefined> }>(url, 4500)
  const a = json.address ?? {}
  const region = a.state ?? a.province ?? a.region ?? a.city ?? a.town ?? a.village
  const label =
    [region, a.country].filter(Boolean).join(', ') ||
    json.display_name?.split(',').slice(0, 2).join(', ') ||
    formatLatLon(coord)
  reverseCache.set(key, label)
  return label
}

const gap = (a: Coord, b: Coord) => Math.hypot(a.lat - b.lat, a.lon - b.lon)

/**
 * OSRM driving route: empty when no road connects the points, rejects when the request fails.
 * The photo is used as a waypoint only when it does not create a detour longer than
 * 145% of the direct chord (kept in sync with Android).
 */
export async function fetchDrivingRoute(dep: Coord, dest: Coord, via: Coord | null): Promise<Coord[][]> {
  const useVia = via != null && gap(via, dep) > 0.01 && gap(via, dest) > 0.01 && gap(via, dep) + gap(via, dest) <= gap(dep, dest) * 1.45
  const waypoints = (useVia ? [dep, via, dest] : [dep, dest]).map((p) => `${p.lon},${p.lat}`).join(';')
  const url = `https://router.project-osrm.org/route/v1/driving/${waypoints}?overview=full&geometries=geojson`
  const json = await fetchJson<{ routes?: { geometry?: { coordinates?: [number, number][] } }[] }>(url, 8000).catch((err: unknown) => {
    // OSRM answers "NoRoute" / "NoSegment" (e.g. across an ocean) with 400.
    if (err instanceof HttpError && err.status === 400) return null
    throw err
  })
  const coords = json?.routes?.[0]?.geometry?.coordinates ?? []
  return coords.length ? [coords.map(([lon, lat]) => ({ lon, lat }))] : []
}
