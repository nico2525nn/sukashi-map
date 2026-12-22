import { findAirportByIata, searchAirlines, searchAirports, searchPlaces, searchRailLines, searchStations, type PlaceCandidate } from '@/lib/data'
import { formatLatLon } from '@/lib/geo'
import { EMPTY_PLACE, type Coord, type Place, type TransportInfo } from '@/types'

export type RouteKey = 'flight' | 'train' | 'road'
type End = 'from' | 'to'

export function patch<K extends RouteKey>(info: TransportInfo, key: K, change: Partial<TransportInfo[K]>): TransportInfo {
  return { ...info, [key]: { ...info[key], ...change } }
}

export const withPhoto = (info: TransportInfo, coord: Coord | null, name: string): TransportInfo => ({ ...info, photo: { ...info.photo, coord, name } })

/** One pick of a search; it knows how to apply itself. */
export interface Option {
  key: string
  title: string
  subtitle: string
  apply: (info: TransportInfo) => TransportInfo
}

export interface SearchResult {
  options: Option[]
  /** Set when the online half of the search failed and [options] is only what is bundled. */
  failure: string | null
}

export interface SearchSpec {
  title: string
  run: (query: string, info: TransportInfo) => Promise<SearchResult>
  /** Accepts the typed text as-is; absent when a coordinate is required. */
  freeText?: (text: string, info: TransportInfo) => Promise<TransportInfo>
}

const complete = (options: Option[]): SearchResult => ({ options, failure: null })

const placeOption = (p: PlaceCandidate, apply: (place: Place) => (i: TransportInfo) => TransportInfo): Option => ({
  key: `${p.name}:${p.coord.lat}:${p.coord.lon}`,
  title: p.name,
  subtitle: [p.subtitle, formatLatLon(p.coord, 4)].filter(Boolean).join(' · '),
  apply: apply({ name: p.name, code: '', coord: p.coord }),
})

async function findPlaces(query: string, info: TransportInfo, option: (p: PlaceCandidate) => Option): Promise<SearchResult> {
  const { places, failure } = await searchPlaces(query, info.photo.coord)
  return { options: places.map(option), failure }
}

const named = (key: RouteKey, end: End) => async (text: string, info: TransportInfo) => patch(info, key, { [end]: { ...EMPTY_PLACE, name: text } })

function airportSearch(end: End): SearchSpec {
  const set = (place: Place) => (i: TransportInfo) => patch(i, 'flight', { [end]: place })
  return {
    title: end === 'from' ? '出発空港を検索' : '到着空港を検索',
    run: async (q) =>
      complete((await searchAirports(q)).map((a) => ({
        key: `${a.iata}-${a.icao}`,
        title: `${a.iata} — ${a.name}`,
        subtitle: `${a.city}, ${a.country}`,
        apply: set({ name: a.name, code: a.iata, coord: { lat: a.lat, lon: a.lon } }),
      }))),
    freeText: async (text, info) => {
      const found = await findAirportByIata(text)
      const place = found ? { name: found.name, code: found.iata, coord: { lat: found.lat, lon: found.lon } } : { ...EMPTY_PLACE, code: text.toUpperCase() }
      return set(place)(info)
    },
  }
}

/** Stations of the chosen line, plus geocoded places for trains outside the database. */
function stationSearch(end: End): SearchSpec {
  const set = (place: Place) => (i: TransportInfo) => patch(i, 'train', { [end]: place })
  return {
    title: end === 'from' ? '出発駅を検索' : '到着駅を検索',
    run: async (q, info) => {
      const stations = (await searchStations(q, info.train.line, info.train.company)).map((s, n) => ({
        key: `${s.name}-${s.line}-${n}`,
        title: s.name,
        subtitle: `${s.company} · ${s.line}`,
        apply: (i: TransportInfo) =>
          patch(set({ name: s.name, code: s.code, coord: { lat: s.lat, lon: s.lon } })(i), 'train', {
            line: i.train.line || s.line,
            company: s.company,
          }),
      }))
      if (!q.trim()) return complete(stations)
      const places = await findPlaces(q, info, (p) => placeOption(p, set))
      return { ...places, options: [...stations, ...places.options] }
    },
    freeText: named('train', end),
  }
}

function placeSearch(end: End): SearchSpec {
  return {
    title: end === 'from' ? '出発地を検索' : '目的地を検索',
    run: (q, info) => findPlaces(q, info, (p) => placeOption(p, (place) => (i) => patch(i, 'road', { [end]: place }))),
    freeText: named('road', end),
  }
}

export const SEARCHES = {
  'flight.from': airportSearch('from'),
  'flight.to': airportSearch('to'),
  'train.from': stationSearch('from'),
  'train.to': stationSearch('to'),
  'road.from': placeSearch('from'),
  'road.to': placeSearch('to'),
  airline: {
    title: '航空会社を選択',
    run: async (q) =>
      complete((await searchAirlines(q)).map((a) => ({
        key: a.code,
        title: a.code,
        subtitle: `${a.shortName} · ${a.fullName}`,
        apply: (i) => patch(i, 'flight', { airline: a.code, airlineName: a.fullName }),
      }))),
    freeText: async (text, info) => patch(info, 'flight', { airline: text.toUpperCase(), airlineName: text }),
  },
  line: {
    title: '路線を検索',
    run: async (q) =>
      complete((await searchRailLines(q)).map((l) => ({
        key: `${l.line}-${l.company}`,
        title: l.line,
        subtitle: l.company,
        apply: (i) => {
          const same = i.train.line === l.line && i.train.company === l.company
          return patch(i, 'train', { line: l.line, company: l.company, ...(same ? {} : { from: EMPTY_PLACE, to: EMPTY_PLACE }) })
        },
      }))),
    freeText: async (text, info) => patch(info, 'train', { line: text, company: '' }),
  },
  photo: {
    title: '撮影地を検索',
    run: (q, info) =>
      findPlaces(q, info, (p) => ({
        ...placeOption(p, () => (i) => i),
        apply: (i: TransportInfo) => withPhoto(i, p.coord, p.subtitle ? `${p.name}, ${p.subtitle}` : p.name),
      })),
  },
} satisfies Record<string, SearchSpec>
export type SearchKey = keyof typeof SEARCHES
