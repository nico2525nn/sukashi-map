import type { Coord } from '@/types'

const RAD = Math.PI / 180

export function formatLatLon({ lat, lon }: Coord, decimals = 5): string {
  const ns = lat >= 0 ? 'N' : 'S'
  const ew = lon >= 0 ? 'E' : 'W'
  return `${Math.abs(lat).toFixed(decimals)}°${ns}, ${Math.abs(lon).toFixed(decimals)}°${ew}`
}

/** Great-circle polyline (inclusive of both ends) for flight arcs. */
export function greatCircle(a: Coord, b: Coord, segments = 96): Coord[] {
  const [p1, l1, p2, l2] = [a.lat * RAD, a.lon * RAD, b.lat * RAD, b.lon * RAD]
  const d =
    2 * Math.asin(Math.sqrt(Math.sin((p2 - p1) / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin((l2 - l1) / 2) ** 2))
  if (Math.abs(Math.sin(d)) < 1e-6) return [a, b]
  return Array.from({ length: segments + 1 }, (_, i) => {
    const f = i / segments
    const s = Math.sin((1 - f) * d) / Math.sin(d)
    const t = Math.sin(f * d) / Math.sin(d)
    const x = s * Math.cos(p1) * Math.cos(l1) + t * Math.cos(p2) * Math.cos(l2)
    const y = s * Math.cos(p1) * Math.sin(l1) + t * Math.cos(p2) * Math.sin(l2)
    const z = s * Math.sin(p1) + t * Math.sin(p2)
    return { lon: Math.atan2(y, x) / RAD, lat: Math.atan2(z, Math.hypot(x, y)) / RAD }
  })
}

type Axis = 'lat' | 'lon'
const HEMISPHERES: Record<Axis, string> = { lat: 'NS', lon: 'EW' }
const LIMITS: Record<Axis, number> = { lat: 90, lon: 180 }
const SIGNS: Partial<Record<string, 1 | -1>> = { N: 1, E: 1, S: -1, W: -1 }

/** Splits an optional leading or trailing hemisphere letter from the numbers. */
function splitHemisphere(raw: string, axis: Axis): { body: string; sign: 1 | -1 | null } | null {
  const match = /^([NSEW])?\s*([^NSEW]*?)\s*([NSEW])?$/.exec(raw)
  if (!match || (match[1] && match[3])) return null
  const letter = match[1] ?? match[3]
  if (letter && !HEMISPHERES[axis].includes(letter)) return null
  return { body: match[2] ?? '', sign: letter ? (SIGNS[letter] ?? null) : null }
}

/** Degrees, minutes and seconds as numbers; comma is a decimal point unless DMS marks appear. */
function dmsParts(body: string): number[] | null {
  const isDms = /['"′″:]/.test(body)
  const decimal = !isDms && (body.match(/,/g) ?? []).length === 1 ? body.replace(',', '.') : body
  const tokens = decimal.replace(/[°'"′″:,]/g, ' ').trim().split(/\s+/).filter(Boolean)
  const values = tokens.map(Number)
  if (!tokens.length || tokens.length > 3 || values.some((v) => !Number.isFinite(v))) return null
  return values.length === 1 || isSexagesimal(values) ? values : null
}

const isSexagesimal = ([degrees = 0, minutes = 0, seconds = 0]: number[]) =>
  Number.isInteger(degrees) && minutes >= 0 && minutes < 60 && seconds >= 0 && seconds < 60

/**
 * Parses decimal degrees (`35.6`, `-139,7`) or degrees-minutes-seconds
 * (`35°39'30"N`, `N 35 39 30`). Returns null for malformed or out-of-range input.
 */
export function parseDegrees(text: string, axis: Axis): number | null {
  const split = splitHemisphere(text.trim().toUpperCase().replace(/，/g, ','), axis)
  const parts = split && dmsParts(split.body)
  const [degrees = 0, minutes = 0, seconds = 0] = parts ?? []
  if (!split || !parts || (split.sign && degrees < 0)) return null
  const value = (split.sign ?? (Math.sign(degrees) || 1)) * (Math.abs(degrees) + minutes / 60 + seconds / 3600)
  return Math.abs(value) <= LIMITS[axis] ? value : null
}
