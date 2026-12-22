import { formatLatLon, greatCircle } from '@/lib/geo'
import { idle } from '@/lib/idle'
import {
  findEnclosingRing,
  isInJapan,
  isInUs,
  ringBounds,
  type Bounds,
  type MapDatasets,
  type Ring,
} from '@/lib/map-data'
import {
  endpoints,
  flightCode,
  FONTS,
  leg,
  mapAnchorPoints,
  type Coord,
  type OverlayStyle,
  type Placement,
  type TextRole,
  type TransportInfo,
} from '@/types'

export interface Rect {
  x: number
  y: number
  width: number
  height: number
}

export interface OverlayLayout {
  text: Rect
  map: Rect | null
}

export interface OverlayInput {
  width: number
  height: number
  info: TransportInfo
  style: OverlayStyle
  datasets: MapDatasets
}

/** Preview-only raster of the map box so text edits and drags do not redraw coastlines. */
export interface MapLayer {
  canvas: HTMLCanvasElement
  key: string
  route: TransportInfo['route'] | null
  datasets: MapDatasets | null
}

export function createMapLayer(): MapLayer {
  return { canvas: document.createElement('canvas'), key: '', route: null, datasets: null }
}

// ---------------------------------------------------------------------------
// Text rows: each row is a list of spans laid out left to right.

export type Span =
  | { kind: 'text'; text: string; size: number; alpha: number; bold: boolean }
  | { kind: 'plane'; size: number }
  | { kind: 'arrow'; size: number }
  | { kind: 'pin'; size: number }
  | { kind: 'gap'; size: number }

export interface Row {
  spans: Span[]
  height: number
}

const clamp = (value: number, min: number, max: number, fallback = min) =>
  Number.isFinite(value) ? Math.min(max, Math.max(min, value)) : fallback

const scale = (value: number) => clamp(value, 0.5, 2.5, 1)

/** Resolves the global and per-role percentage controls into canvas units. */
export function overlayUnits(style: OverlayStyle, unit: number): Record<TextRole, number> {
  const master = unit * scale(style.text.scale)
  return {
    title: master * scale(style.sizes.title),
    subtitle: master * scale(style.sizes.subtitle),
    location: master * scale(style.sizes.location),
    date: master * scale(style.sizes.date),
  }
}

const font = (style: OverlayStyle, size: number, bold: boolean) =>
  `${bold ? 700 : 400} ${size}px ${FONTS[style.font].family}`

const text = (value: string, size: number, alpha = 1, bold = true): Span | null =>
  value.trim() ? { kind: 'text', text: value.trim(), size, alpha, bold } : null

/** Present spans separated by gaps; empty when nothing is present. */
function spaced(gap: number, parts: (Span | null)[]): Span[] {
  return parts
    .filter((part): part is Span => part != null)
    .flatMap((part, i) => (i === 0 ? [part] : [{ kind: 'gap', size: gap } satisfies Span, part]))
}

function spanWidth(ctx: CanvasRenderingContext2D, style: OverlayStyle, span: Span): number {
  if (span.kind !== 'text') return span.size
  ctx.font = font(style, span.size, span.bold)
  return ctx.measureText(span.text).width
}

export function rowWidth(ctx: CanvasRenderingContext2D, style: OverlayStyle, row: Row): number {
  return row.spans.reduce((sum, span) => sum + spanWidth(ctx, style, span), 0)
}

function arrowRows(from: string, to: string, u: number, fits: (row: Row) => boolean): Row[] {
  const size = 46 * u
  const arrow = [{ kind: 'arrow', size: 34 * u } satisfies Span, { kind: 'gap', size: 12 * u } satisfies Span]
  const dep = text(from, size)
  const arr = text(to, size)
  if (!dep || !arr) return [{ spans: spaced(0, [dep ?? arr]), height: 54 * u }].filter((r) => r.spans.length)
  const single: Row = { spans: [dep, { kind: 'gap', size: 12 * u }, ...arrow, arr], height: 54 * u }
  return fits(single) ? [single] : [{ spans: [dep], height: 52 * u }, { spans: [...arrow, arr], height: 54 * u }]
}

function transportRows(info: TransportInfo, u: Record<TextRole, number>, fits: (row: Row) => boolean): Row[] {
  const active = leg(info)
  switch (active.mode) {
    case 'AIRPLANE': {
      const { flight } = active
      const lineU = Math.max(u.title, u.subtitle)
      const iata = [flight.from.code, flight.to.code].map((code) => code.trim().toUpperCase())
      return [
        {
          spans: spaced(12 * lineU, [text(flightCode(flight), 46 * u.title), text(flight.registration, 39 * u.subtitle, 0.92)]),
          height: flightCode(flight) ? 54 * (flight.registration.trim() ? lineU : u.title) : 52 * u.subtitle,
        },
        {
          spans: spaced(15 * u.title, [text(iata[0] ?? '', 52 * u.title), iata.every(Boolean) ? { kind: 'plane', size: 42 * u.title } : null, text(iata[1] ?? '', 52 * u.title)]),
          height: 62 * u.title,
        },
        { spans: spaced(0, [text(flight.from.name, 24 * u.subtitle, 0.88, false)]), height: 30 * u.subtitle },
        {
          spans: flight.to.name.trim()
            ? [{ kind: 'plane', size: 19 * u.subtitle }, { kind: 'gap', size: 9 * u.subtitle }, ...spaced(0, [text(flight.to.name, 24 * u.subtitle, 0.88, false)])]
            : [],
          height: 32 * u.subtitle,
        },
      ]
    }
    case 'TRAIN': {
      const { train } = active
      return [
        { spans: spaced(0, [text(train.line, 46 * u.title)]), height: 54 * u.title },
        { spans: spaced(12 * u.subtitle, [text(train.name, 45 * u.subtitle), text(train.vehicle, 39 * u.subtitle, 0.92)]), height: 52 * u.subtitle },
        ...arrowRows(train.from.name, train.to.name, u.subtitle, fits),
      ]
    }
    case 'OTHER':
      return [
        { spans: spaced(0, [text(active.road.title, 46 * u.title)]), height: 54 * u.title },
        ...arrowRows(active.road.from.name, active.road.to.name, u.subtitle, fits),
      ]
    case 'SPOT':
      return active.spot.lines
        .filter((line) => line.trim())
        .map((line, i) => {
          const lineU = i === 0 ? u.title : u.subtitle
          return { spans: spaced(0, [text(line, 48 * lineU)]), height: 56 * lineU }
        })
  }
}

function locationLabel(info: TransportInfo): string {
  const { coord, name, display } = info.photo
  const coordinates = coord ? formatLatLon(coord) : ''
  switch (display) {
    case 'NONE':
      return ''
    case 'COORDINATES':
      return coordinates
    case 'NAME':
      return name.trim() || coordinates
  }
}

function dateLabel({ date, time, dateDisplay }: TransportInfo): string {
  if (dateDisplay === 'NONE' || !date) return ''
  const day = date.replaceAll('-', '/')
  return dateDisplay === 'DATE_AND_TIME' && time ? `${day} ${time}` : day
}

export function buildRows(ctx: CanvasRenderingContext2D, info: TransportInfo, style: OverlayStyle, unit: number, width: number): Row[] {
  const u = overlayUnits(style, unit)
  const fits = (row: Row) => rowWidth(ctx, style, row) <= width * 0.5
  const location = locationLabel(info)
  const date = dateLabel(info)
  const rows: Row[] = [
    ...transportRows(info, u, fits),
    {
      spans: location ? [{ kind: 'pin', size: 26 * u.location }, { kind: 'gap', size: 8 * u.location }, ...spaced(0, [text(location, 28 * u.location)])] : [],
      height: 38 * u.location,
    },
    { spans: date ? spaced(0, [text(date, 25 * u.date, 0.82)]) : [], height: 34 * u.date },
  ]
  return rows.filter((row) => row.spans.length > 0)
}

// ---------------------------------------------------------------------------
// Glyphs

const luminance = (hex: string) => {
  const [r = 1, g = 1, b = 1] = (/^#?([\da-f]{2})([\da-f]{2})([\da-f]{2})$/i.exec(hex)?.slice(1) ?? []).map(
    (part) => parseInt(part, 16) / 255,
  )
  return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

function withAlpha(hex: string, alpha: number): string {
  const parts = /^#?([\da-f]{2})([\da-f]{2})([\da-f]{2})$/i.exec(hex)?.slice(1)
  return parts ? `rgba(${parts.map((p) => parseInt(p, 16)).join(',')},${alpha})` : hex
}

const textShadow = (color: string) => (luminance(color) < 0.25 ? 'rgba(255,255,255,0.5)' : 'rgba(0,0,0,0.65)')

function circle(ctx: CanvasRenderingContext2D, x: number, y: number, r: number, fill: string) {
  ctx.fillStyle = fill
  ctx.beginPath()
  ctx.arc(x, y, r, 0, Math.PI * 2)
  ctx.fill()
}

function drawPlane(ctx: CanvasRenderingContext2D, [cx, cy]: [number, number], size: number, color: string, degrees = 90) {
  ctx.save()
  ctx.translate(cx, cy)
  ctx.rotate((degrees * Math.PI) / 180)
  ctx.scale(size / 21, size / 21)
  ctx.fillStyle = color
  ctx.fill(
    new Path2D('M9 4V2L1-3v-5.5C1-9.33.33-10-.5-10S-2-9.33-2-8.5V-3l-8 5v2l8-2.5V7l-2 1.5V10l3.5-1L3 10V8.5L1 7V1.5Z'),
  )
  ctx.restore()
}

function drawBullseye(ctx: CanvasRenderingContext2D, x: number, y: number, r: number, color: string) {
  ctx.save()
  ctx.shadowColor = 'rgba(0,0,0,0.35)'
  ctx.shadowBlur = r * 0.7
  circle(ctx, x, y, r, 'rgba(255,255,255,0.9)')
  ctx.shadowColor = 'transparent'
  ctx.lineWidth = Math.max(2, r * 0.32)
  ctx.strokeStyle = color
  ctx.beginPath()
  ctx.arc(x, y, r * 0.62, 0, Math.PI * 2)
  ctx.stroke()
  circle(ctx, x, y, r * 0.2, color)
  ctx.restore()
}

function drawPlaneDisc(ctx: CanvasRenderingContext2D, x: number, y: number, r: number, degrees: number) {
  ctx.save()
  ctx.shadowColor = 'rgba(0,0,0,0.35)'
  ctx.shadowBlur = r * 0.7
  circle(ctx, x, y, r, '#ffffff')
  ctx.shadowColor = 'transparent'
  drawPlane(ctx, [x, y], r * 1.45, '#263238', degrees + 90)
  ctx.restore()
}

function drawPin(ctx: CanvasRenderingContext2D, x: number, y: number, r: number) {
  const path = new Path2D()
  path.moveTo(x, y)
  path.bezierCurveTo(x - r * 0.9, y - r * 1.1, x - r * 0.95, y - r * 2.2, x, y - r * 2.2)
  path.bezierCurveTo(x + r * 0.95, y - r * 2.2, x + r * 0.9, y - r * 1.1, x, y)
  ctx.save()
  ctx.shadowColor = 'rgba(0,0,0,0.35)'
  ctx.shadowBlur = r * 0.6
  ctx.fillStyle = '#e53935'
  ctx.fill(path)
  ctx.shadowColor = 'transparent'
  ctx.lineWidth = Math.max(1.2, r * 0.18)
  ctx.strokeStyle = '#ffffff'
  ctx.stroke(path)
  circle(ctx, x, y - r * 1.45, r * 0.32, '#ffffff')
  ctx.restore()
}

function drawSpan(ctx: CanvasRenderingContext2D, style: OverlayStyle, span: Span, x: number, baseline: number) {
  const color = style.textColor
  switch (span.kind) {
    case 'text':
      ctx.font = font(style, span.size, span.bold)
      ctx.fillStyle = withAlpha(color, span.alpha)
      ctx.shadowBlur = span.size * 0.28
      ctx.shadowOffsetY = span.size * 0.045
      ctx.fillText(span.text, x, baseline)
      return
    case 'plane':
      drawPlane(ctx, [x + span.size / 2, baseline - span.size * 0.4], span.size, color)
      return
    case 'arrow': {
      const y = baseline - span.size * 0.45
      const head = span.size * 0.34
      ctx.strokeStyle = color
      ctx.lineWidth = Math.max(2, span.size * 0.13)
      ctx.beginPath()
      ctx.moveTo(x, y)
      ctx.lineTo(x + span.size * 0.92, y)
      ctx.moveTo(x + span.size - head, y - head * 0.78)
      ctx.lineTo(x + span.size, y)
      ctx.lineTo(x + span.size - head, y + head * 0.78)
      ctx.stroke()
      return
    }
    case 'pin': {
      const cx = x + span.size * 0.45
      ctx.strokeStyle = '#cfd8dc'
      ctx.lineWidth = Math.max(1.2, span.size * 0.11)
      ctx.beginPath()
      const bottom = baseline + span.size * 0.077
      ctx.moveTo(cx, bottom - span.size * 0.55)
      ctx.lineTo(cx, bottom)
      ctx.stroke()
      circle(ctx, cx, bottom - span.size * 0.72, span.size * 0.28, '#e53935')
      return
    }
    case 'gap':
      return
  }
}

// ---------------------------------------------------------------------------
// Map

const MERCATOR_MAX = 85.05112878
const RAD = Math.PI / 180
const mercatorY = (lat: number) => Math.log(Math.tan(Math.PI / 4 + (clamp(lat, -MERCATOR_MAX, MERCATOR_MAX) * RAD) / 2))
const normalizeLon = (lon: number, center: number) => lon - 360 * Math.round((lon - center) / 360)
const around = ({ lon, lat }: Coord, lonSpan: number, latSpan: number): Bounds => ({
  minLon: lon - lonSpan / 2,
  maxLon: lon + lonSpan / 2,
  minLat: lat - latSpan / 2,
  maxLat: lat + latSpan / 2,
})
/** Widens a degenerate span to [half] on each side of its middle. */
const widen = (min: number, max: number, half: number): [number, number] =>
  max - min < 0.01 ? [(min + max) / 2 - half, (min + max) / 2 + half] : [min, max]

type Region = 'japan' | 'us' | 'world'

interface MapView {
  points: Coord[]
  start: Coord | null
  end: Coord | null
  region: Region
  /** Padded geographic frame in degrees (longitudes continuous around the first point). */
  frame: Bounds
}

function focusPoints(info: TransportInfo): Coord[] {
  const ends = endpoints(info)
  const [from, to] = [ends?.from.coord ?? null, ends?.to.coord ?? null]
  if (info.mode === 'AIRPLANE' && from && to) return greatCircle(from, to, 64)
  const route = info.mode === 'SPOT' ? [] : info.route.flat()
  const arcTop = from && to && !route.length ? [{ lon: (from.lon + to.lon) / 2, lat: Math.max(from.lat, to.lat) + 0.18 }] : []
  const points = [...route, from, to, ...arcTop].filter((p): p is Coord => p != null)
  return points.length || !info.photo.coord ? points : [info.photo.coord]
}

/** Frames a lone point by its prefecture / state, or a fixed window elsewhere. */
function singlePointBounds(point: Coord, datasets: MapDatasets): Bounds {
  if (isInUs(point)) {
    const state = findEnclosingRing(point, datasets.usStates)
    return state ? { ...ringBounds(state) } : around(point, 8, 6)
  }
  const prefecture = isInJapan(point) ? findEnclosingRing(point, datasets.japanPrefectures) : null
  if (!prefecture) return isInJapan(point) ? around(point, 3, 2.4) : around(point, 4, 3.2)
  const b = ringBounds(prefecture)
  const center = { lon: (b.minLon + b.maxLon) / 2, lat: (b.minLat + b.maxLat) / 2 }
  return around(center, Math.max(b.maxLon - b.minLon, 1.6), Math.max(b.maxLat - b.minLat, 0.84))
}

function regionOf(points: Coord[], datasets: MapDatasets): Region {
  if (points.every((p) => findEnclosingRing(p, datasets.japanPrefectures))) return 'japan'
  return points.every((p) => findEnclosingRing(p, datasets.usStates)) ? 'us' : 'world'
}

function mapView(info: TransportInfo, datasets: MapDatasets): MapView | null {
  const points = focusPoints(info)
  const first = points[0]
  if (!first) return null
  const ends = info.mode === 'SPOT' ? null : endpoints(info)
  const anchors = mapAnchorPoints(info)
  const raw =
    points.length === 1
      ? singlePointBounds(first, datasets)
      : {
          minLon: Math.min(...points.map((p) => normalizeLon(p.lon, first.lon))),
          maxLon: Math.max(...points.map((p) => normalizeLon(p.lon, first.lon))),
          minLat: Math.min(...points.map((p) => p.lat)),
          maxLat: Math.max(...points.map((p) => p.lat)),
        }
  const [minLon, maxLon] = widen(normalizeLon(raw.minLon, first.lon), normalizeLon(raw.maxLon, first.lon), 0.5)
  const [minLat, maxLat] = widen(raw.minLat, raw.maxLat, 0.4)
  const padX = (maxLon - minLon) * 0.24
  const padY = maxLat - minLat
  return {
    points,
    start: ends?.from.coord ?? null,
    end: ends?.to.coord ?? null,
    region: regionOf(anchors.length ? anchors : points, datasets),
    frame: {
      minLon: minLon - padX,
      maxLon: maxLon + padX,
      minLat: minLat - padY * 0.24,
      maxLat: maxLat + padY * (info.mode === 'AIRPLANE' ? 0.3 : 0.24),
    },
  }
}

interface Frame {
  width: number
  height: number
  margin: number
  minBound: number
}

/** Box position: the free centre (clamped inside the canvas) or the chosen corner. */
function place(placement: Placement, frame: Frame, w: number, h: number): { x: number; y: number } {
  const { width, height, margin, minBound } = frame
  if (placement.free) {
    return {
      x: clamp(placement.free.x * width - w / 2, minBound, Math.max(minBound, width - w - minBound)),
      y: clamp(placement.free.y * height - h / 2, minBound, Math.max(minBound, height - h - minBound)),
    }
  }
  return {
    x: placement.corner.endsWith('LEFT') ? margin : Math.max(0, width - margin - w),
    y: placement.corner.startsWith('TOP') ? margin : Math.max(0, height - margin - h),
  }
}

/** Per-ring longitudes and Mercator Y, computed once instead of on every frame. */
const ringArrays = new WeakMap<Ring, { lon: Float64Array; merc: Float64Array }>()

function projectedRing(ring: Ring): { lon: Float64Array; merc: Float64Array } {
  const cached = ringArrays.get(ring)
  if (cached) return cached
  const arrays = { lon: Float64Array.from(ring, ([lon]) => lon), merc: Float64Array.from(ring, ([, lat]) => mercatorY(lat)) }
  ringArrays.set(ring, arrays)
  return arrays
}

/** Precomputes ring projections in idle time so the first map draw after opening a photo is fast. */
export function prewarmMap(datasets: MapDatasets) {
  const rings = Object.values(datasets).flat()
  let index = 0
  const work = (remaining: () => number) => {
    while (index < rings.length && remaining() > 2) {
      const ring = rings[index++]
      if (ring) projectedRing(ring)
    }
    if (index < rings.length) idle(work)
  }
  idle(work)
}

/** Map box on the canvas; drawing functions work in box-local coordinates (0,0 = top-left of the box). */
interface Projection {
  rect: Rect
  spanX: number
  x: (lon: number) => number
  y: (merc: number) => number
  project: (p: Coord) => [number, number]
  /** Rings outside the view or smaller than a pixel are skipped. */
  visible: (ring: Ring) => boolean
}

function projection(input: OverlayInput, view: MapView, rasterScale: number): Projection {
  const { width, height, style } = input
  const { frame } = view
  const centerLon = (frame.minLon + frame.maxLon) / 2
  const spanX = Math.max(0.008, (frame.maxLon - frame.minLon) * RAD)
  const spanY = Math.max(0.008, mercatorY(frame.maxLat) - mercatorY(frame.minLat))
  const centerY = (mercatorY(frame.maxLat) + mercatorY(frame.minLat)) / 2

  const landscape = width > height
  const minBound = 0.012 * width
  const boxScale = scale(style.map.scale)
  const maxW = Math.min((landscape ? 0.33 * 0.85 : 0.45) * width * boxScale, width - minBound * 2)
  const maxH = Math.min((landscape ? 0.45 * 0.85 : 0.33) * height * boxScale, height - minBound * 2)
  const aspect = Math.max(spanX / spanY, 0.85)
  const single = view.points.length === 1
  const fitH = Math.min(maxW, maxH * aspect) / aspect
  const boxH = single ? Math.max(fitH, 0.45 * maxH) : fitH
  const boxW = single ? Math.min(Math.max(fitH * aspect, boxH * 0.85), maxW) : fitH * aspect
  const margin = 0.03 * width * (landscape ? 0.85 : 1)
  const rect = { ...place(style.map, { width, height, margin, minBound }, boxW, boxH), width: boxW, height: boxH }

  const zoom = clamp(style.zoom, 0.5, 5, 1)
  const fit = Math.min(boxW / spanX, boxH / spanY) * zoom
  const panLon = (style.pan.x * spanX) / zoom
  const panY = (style.pan.y * spanY) / zoom
  const x = (lon: number) => boxW / 2 + ((normalizeLon(lon, centerLon) - centerLon) * RAD + panLon) * fit
  const y = (merc: number) => boxH / 2 - (merc - centerY + panY) * fit
  const project = (p: Coord): [number, number] => [x(p.lon), y(mercatorY(p.lat))]
  const viewLon = centerLon - panLon / RAD
  const cull = (spanX / zoom / RAD) * 1.25 + 6
  const minPixels = 1.2 / Math.max(0.25, rasterScale)
  const visible = (ring: Ring) => {
    const b = ringBounds(ring)
    if (normalizeLon(b.maxLon, viewLon) < viewLon - cull || normalizeLon(b.minLon, viewLon) > viewLon + cull) return false
    const [x1, y1] = project({ lon: b.minLon, lat: b.minLat })
    const [x2, y2] = project({ lon: b.maxLon, lat: b.maxLat })
    return Math.max(Math.abs(x2 - x1), Math.abs(y2 - y1)) >= minPixels
  }
  return { rect, spanX: spanX / zoom, x, y, project, visible }
}

/** Adds a polyline, breaking at antimeridian jumps and skipping steps shorter than [minStep]. */
function trace(path: Path2D, coords: Coord[], { project, rect }: Projection, minStep: number) {
  let last: [number, number] | null = null
  for (const coord of coords) {
    const [x, y] = project(coord)
    const jump = !last || Math.abs(x - last[0]) > rect.width * 0.5
    if (!jump && last && Math.hypot(x - last[0], y - last[1]) < minStep) continue
    if (jump) path.moveTo(x, y)
    else path.lineTo(x, y)
    last = [x, y]
  }
}

/** Ring variant of [trace] over the cached arrays; no per-point allocation. */
function traceRing(path: Path2D, ring: Ring, proj: Projection, minStep: number) {
  const { lon, merc } = projectedRing(ring)
  const jump = proj.rect.width * 0.5
  let lastX = Number.NaN
  let lastY = 0
  for (let i = 0; i < lon.length; i++) {
    const x = proj.x(lon[i] ?? 0)
    const y = proj.y(merc[i] ?? 0)
    if (Number.isNaN(lastX) || Math.abs(x - lastX) > jump) path.moveTo(x, y)
    else if (Math.hypot(x - lastX, y - lastY) < minStep) continue
    else path.lineTo(x, y)
    lastX = x
    lastY = y
  }
}

function strokePath(ctx: CanvasRenderingContext2D, path: Path2D, color: string, lineWidth: number, halo = false) {
  if (halo) {
    ctx.strokeStyle = luminance(color) < 0.5 ? 'rgba(255,255,255,0.55)' : 'rgba(0,0,0,0.55)'
    ctx.lineWidth = lineWidth * 1.65
    ctx.stroke(path)
  }
  ctx.strokeStyle = color
  ctx.lineWidth = lineWidth
  ctx.stroke(path)
}

function drawOutlines(ctx: CanvasRenderingContext2D, input: OverlayInput, view: MapView, proj: Projection, rasterScale: number) {
  const { datasets, style } = input
  const w = proj.rect.width
  const rings = (list: Ring[], color: string, lineWidth: number, halo: boolean) => {
    const path = new Path2D()
    for (const ring of list) if (proj.visible(ring)) traceRing(path, ring, proj, 0.6 / Math.max(0.25, rasterScale))
    strokePath(ctx, path, color, lineWidth, halo)
  }
  switch (view.region) {
    case 'japan':
      if (proj.spanX / RAD >= 2.5) {
        rings(datasets.japanPrefectures, withAlpha(style.borderColor, 0.38), Math.max(0.7, 0.0015 * w), false)
        rings(datasets.japanCoast, style.borderColor, Math.max(1.2, 0.005 * w), true)
      } else {
        rings(datasets.japanPrefectures, style.borderColor, Math.max(1.1, 0.004 * w), true)
      }
      rings(datasets.japanWater, withAlpha(style.borderColor, 0.75), Math.max(0.9, 0.004 * w), false)
      return
    case 'us':
      rings(datasets.usStates, style.borderColor, Math.max(1.1, 0.005 * w), true)
      return
    case 'world':
      rings(datasets.world, style.borderColor, Math.max(1.1, 0.005 * w), true)
  }
}

function drawRoute(ctx: CanvasRenderingContext2D, info: TransportInfo, view: MapView, proj: Projection, color: string) {
  const width = Math.max(2.2, 0.01 * proj.rect.width)
  const path = new Path2D()
  const { start, end } = view
  if (info.mode !== 'AIRPLANE' && info.mode !== 'SPOT' && info.route.length) {
    for (const line of info.route) trace(path, line, proj, 0)
    ctx.globalAlpha = 0.5
    strokePath(ctx, path, color, width * 1.65)
    ctx.globalAlpha = 1
    strokePath(ctx, path, color, width)
    return
  }
  if (!start || !end) return
  const arc = info.mode === 'AIRPLANE' ? greatCircle(start, end, 96) : [start, { lon: (start.lon + end.lon) / 2, lat: Math.max(start.lat, end.lat) + 0.18 }, end]
  trace(path, arc, proj, 0)
  ctx.setLineDash([width * 0.85, width * 2.15])
  strokePath(ctx, path, withAlpha(color, 0.45), width * 1.6)
  strokePath(ctx, path, color, width)
  ctx.setLineDash([])
}

function drawMarkers(ctx: CanvasRenderingContext2D, input: OverlayInput, view: MapView, { project, rect }: Projection) {
  const { info, style } = input
  const r = Math.max(6, 0.04 * rect.width)
  const photo = info.photo.coord
  if (!view.start || !view.end) {
    const [x, y] = project(photo ?? view.points[0] ?? { lon: 0, lat: 0 })
    drawBullseye(ctx, x, y, r, '#4fc3f7')
    return
  }
  const [sx, sy] = project(view.start)
  const [ex, ey] = project(view.end)
  drawBullseye(ctx, ex, ey, r, '#ff7043')
  if (info.mode === 'AIRPLANE' && style.showOriginPlaneBadge) drawPlaneDisc(ctx, sx, sy, r * 1.25, (Math.atan2(ey - sy, ex - sx) * 180) / Math.PI)
  else drawBullseye(ctx, sx, sy, r, '#4fc3f7')
  if (info.mode !== 'AIRPLANE' && photo) {
    const [px, py] = project(photo)
    drawPin(ctx, px, py, r * 1.2)
  }
}

/** Draws the map box contents in box-local coordinates. */
function paintMap(ctx: CanvasRenderingContext2D, input: OverlayInput, view: MapView, proj: Projection, rasterScale: number) {
  const { width, height } = proj.rect
  ctx.save()
  ctx.beginPath()
  ctx.roundRect(0, 0, width, height, Math.min(18, width * 0.06))
  ctx.clip()
  ctx.lineJoin = 'round'
  ctx.lineCap = 'round'
  drawOutlines(ctx, input, view, proj, rasterScale)
  drawRoute(ctx, input.info, view, proj, input.style.routeColor)
  drawMarkers(ctx, input, view, proj)
  ctx.restore()
}

/**
 * Everything that changes the map pixels except the route (compared by identity)
 * and the box position (applied when blitting). Text, labels and dates are absent,
 * so editing them never re-rasterizes the map.
 */
function mapLayerKey(input: OverlayInput, rasterScale: number): string {
  const { width, height, style, info } = input
  const ends = endpoints(info)
  return JSON.stringify([
    width, height, rasterScale, style.routeColor, style.borderColor, style.showOriginPlaneBadge, style.map.scale, style.zoom, style.pan,
    info.mode, ends?.from.coord, ends?.to.coord, info.photo.coord,
  ])
}

/**
 * Draws the map, through [layer] when given: the layer holds only the box, so
 * moving the map or editing text never re-rasterizes coastlines.
 */
function drawMap(ctx: CanvasRenderingContext2D, input: OverlayInput, layer: MapLayer | undefined, rasterScale: number): Rect | null {
  const view = mapView(input.info, input.datasets)
  if (!view) return null
  const proj = projection(input, view, rasterScale)
  const { rect } = proj
  const layerCtx = layer?.canvas.getContext('2d')
  if (!layer || !layerCtx) {
    ctx.save()
    ctx.translate(rect.x, rect.y)
    paintMap(ctx, input, view, proj, 1)
    ctx.restore()
    return rect
  }
  const key = mapLayerKey(input, rasterScale)
  if (layer.key !== key || layer.route !== input.info.route || layer.datasets !== input.datasets) {
    layer.canvas.width = Math.max(1, Math.ceil(rect.width * rasterScale))
    layer.canvas.height = Math.max(1, Math.ceil(rect.height * rasterScale))
    layerCtx.setTransform(rasterScale, 0, 0, rasterScale, 0, 0)
    paintMap(layerCtx, input, view, proj, rasterScale)
    Object.assign(layer, { key, route: input.info.route, datasets: input.datasets })
  }
  ctx.drawImage(layer.canvas, rect.x, rect.y, rect.width, rect.height)
  return rect
}

/** Draws text and map; returns their boxes for hit testing. */
export function renderOverlay(
  ctx: CanvasRenderingContext2D,
  input: OverlayInput,
  layer?: MapLayer,
  mapRasterScale = 1,
): OverlayLayout {
  const { width, height, info, style } = input
  const landscapeScale = width > height ? 0.85 : 1
  const unit = (width / 1000) * landscapeScale
  const margin = 0.05 * width * landscapeScale
  ctx.clearRect(0, 0, width, height)
  const map = style.showMap ? drawMap(ctx, input, layer, clamp(mapRasterScale, 0.25, 1)) : null

  const rows = buildRows(ctx, info, style, unit, width)
  const widths = rows.map((row) => rowWidth(ctx, style, row))
  const blockW = Math.max(0, ...widths)
  const blockH = rows.reduce((sum, row) => sum + row.height, 0)
  const alignRight = style.text.corner.endsWith('RIGHT')
  const pos = place(style.text, { width, height, margin, minBound: margin * 0.3 }, blockW, blockH)

  ctx.save()
  ctx.shadowColor = textShadow(style.textColor)
  ctx.lineCap = 'round'
  ctx.lineJoin = 'round'
  let y = pos.y
  rows.forEach((row, i) => {
    let x = alignRight ? pos.x + blockW - (widths[i] ?? 0) : pos.x
    const baseline = y + row.height * 0.78
    for (const span of row.spans) {
      drawSpan(ctx, style, span, x, baseline)
      x += spanWidth(ctx, style, span)
    }
    y += row.height
  })
  ctx.restore()
  return { text: { ...pos, width: blockW, height: blockH }, map }
}

export type Target = 'text' | 'map'

export function hitTest(layout: OverlayLayout, x: number, y: number): Target | null {
  const inside = (r: Rect, pad: number) => x >= r.x - pad && x <= r.x + r.width + pad && y >= r.y - pad && y <= r.y + r.height + pad
  if (inside(layout.text, 8)) return 'text'
  return layout.map && inside(layout.map, 0) ? 'map' : null
}

