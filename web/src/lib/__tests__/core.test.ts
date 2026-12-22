import { describe, expect, it } from 'vitest'
import { computeCropRect, effectiveAspect } from '@/lib/export'
import { parseDegrees } from '@/lib/geo'
import { decodeRings, isInJapan, isInUs, mapDatasetsReady, type MapDatasets } from '@/lib/map-data'
import { buildRows, hitTest, overlayUnits, type Row } from '@/lib/renderer'
import { migrateStyle } from '@/store/app-store'
import {
  defaultCropFrame,
  defaultOverlayStyle,
  defaultTransportInfo,
  flightCode,
  mapAnchorPoints,
  summaryLabel,
  type OverlayStyle,
  type TransportInfo,
} from '@/types'

const base = defaultTransportInfo(new Date(2026, 0, 2, 3, 4))
const sized = (sizes: Partial<OverlayStyle['sizes']>, textScale = 1): OverlayStyle => ({
  ...defaultOverlayStyle,
  text: { ...defaultOverlayStyle.text, scale: textScale },
  sizes: { ...defaultOverlayStyle.sizes, ...sizes },
})

describe('effectiveAspect', () => {
  it('keeps the original media aspect', () => {
    expect(effectiveAspect(defaultCropFrame, 1600, 1200)).toBeCloseTo(4 / 3)
  })
  it('supports fixed portrait and landscape ratios', () => {
    expect(effectiveAspect({ ...defaultCropFrame, aspectPreset: 'RATIO_4_5' }, 1600, 1200)).toBeCloseTo(0.8)
    expect(effectiveAspect({ ...defaultCropFrame, aspectPreset: 'RATIO_4_5', isLandscapeOrientation: true }, 1600, 1200)).toBeCloseTo(1.25)
    expect(effectiveAspect({ ...defaultCropFrame, aspectPreset: 'RATIO_1_1' }, 1600, 1200)).toBe(1)
  })
  it('clamps free ratios', () => {
    expect(effectiveAspect({ ...defaultCropFrame, aspectPreset: 'FREE', freeAspectRatio: 4 }, 1600, 1200)).toBe(2.5)
    expect(effectiveAspect({ ...defaultCropFrame, aspectPreset: 'FREE', freeAspectRatio: 0.1 }, 1600, 1200)).toBe(0.4)
  })
})

describe('computeCropRect', () => {
  it('centers and respects zoom', () => {
    expect(computeCropRect(1600, 1200, { ...defaultCropFrame, cropZoom: 2 })).toEqual({ x: 400, y: 300, width: 800, height: 600 })
  })
  it('clamps the center to the source bounds', () => {
    const r = computeCropRect(1600, 1200, { ...defaultCropFrame, cropCenterX: 2, cropCenterY: -1 })
    expect([r.x, r.y]).toEqual([0, 0])
  })
})

describe('decodeRings', () => {
  it('decodes delta-encoded integer rings', () => {
    expect(decodeRings({ scale: 1000, rings: [[123000, 24000, -10, 5, -10, 5]] })).toEqual([
      [
        [123, 24],
        [122.99, 24.005],
        [122.98, 24.01],
      ],
    ])
  })
})

describe('regions', () => {
  it('includes Alaska, Hawaii and the Aleutians in the US', () => {
    for (const [lon, lat] of [[-157.858, 21.306], [-149.9, 61.218], [-73.78, 40.64], [179.2, 52]] as const) {
      expect(isInUs({ lon, lat })).toBe(true)
    }
    expect(isInUs({ lon: 139.767, lat: 35.681 })).toBe(false)
  })
  it('includes Minamitorishima in Japan', () => {
    expect(isInJapan({ lon: 139.767, lat: 35.681 })).toBe(true)
    expect(isInJapan({ lon: 153.98, lat: 24.28 })).toBe(true)
    expect(isInJapan({ lon: -73.78, lat: 40.64 })).toBe(false)
  })
  it('requires only the map layers used by the current anchors', () => {
    const worldOnly: MapDatasets = { world: [[[0, 0]]], japanCoast: [], japanPrefectures: [], japanWater: [], usStates: [] }
    const withJapan: MapDatasets = { ...worldOnly, japanCoast: [[[139, 35]]], japanPrefectures: [[[139, 35]]] }
    expect(mapDatasetsReady([{ lon: 2.35, lat: 48.85 }], worldOnly)).toBe(true)
    expect(mapDatasetsReady([{ lon: 139.767, lat: 35.681 }], worldOnly)).toBe(false)
    expect(mapDatasetsReady([{ lon: 139.767, lat: 35.681 }], withJapan)).toBe(true)
  })
})

describe('mapAnchorPoints', () => {
  it('uses only the active mode, never stale coordinates of other modes', () => {
    const info: TransportInfo = {
      ...base,
      mode: 'OTHER',
      photo: { ...base.photo, coord: null },
      road: { ...base.road, from: { name: 'NY', code: '', coord: { lat: 40.71, lon: -74.0 } }, to: { name: 'Boston', code: '', coord: { lat: 42.36, lon: -71.06 } } },
    }
    const points = mapAnchorPoints(info)
    expect(points).toHaveLength(2)
    expect(points.every((p) => p.lon < -60)).toBe(true)
  })
})

describe('labels', () => {
  it('builds flight codes without duplicating the carrier', () => {
    expect(flightCode({ ...base.flight, airline: 'NH', number: '1731' })).toBe('NH 1731')
    expect(flightCode({ ...base.flight, airline: 'NH', number: 'NH1731' })).toBe('NH 1731')
    expect(flightCode({ ...base.flight, airline: '', number: '1731' })).toBe('1731')
  })
  it('summarizes every mode', () => {
    expect(summaryLabel({ ...base, mode: 'AIRPLANE' })).toBe('NH 1731 · KIX ✈ OKA')
    expect(summaryLabel({ ...base, mode: 'TRAIN' })).toBe('北陸新幹線 · 飯山 → 東京')
    expect(summaryLabel({ ...base, mode: 'OTHER' })).toBe('湘南ドライブ · 鎌倉 → 箱根湯本')
    expect(summaryLabel({ ...base, mode: 'SPOT' })).toBe('SHIBUYA SKY')
  })
})

describe('parseDegrees', () => {
  it('reads decimal degrees, comma decimals and hemispheres', () => {
    expect(parseDegrees('35.65858', 'lat')).toBeCloseTo(35.65858)
    expect(parseDegrees('139,7454', 'lon')).toBeCloseTo(139.7454)
    expect(parseDegrees('S 33.86', 'lat')).toBeCloseTo(-33.86)
    expect(parseDegrees('151.2W', 'lon')).toBeCloseTo(-151.2)
  })
  it('reads degrees, minutes and seconds', () => {
    expect(parseDegrees(`35°39'30"N`, 'lat')).toBeCloseTo(35.658333)
    expect(parseDegrees('139 44 43 E', 'lon')).toBeCloseTo(139.745278)
  })
  it('rejects out-of-range, wrong-hemisphere and malformed input', () => {
    for (const [text, axis] of [['91', 'lat'], ['181', 'lon'], ['35N', 'lon'], ['-35N', 'lat'], ['35 61', 'lat'], ['abc', 'lat'], ['', 'lat']] as const) {
      expect(parseDegrees(text, axis)).toBeNull()
    }
  })
})

describe('overlayUnits', () => {
  it('compounds the global scale with each role percentage', () => {
    expect(overlayUnits(sized({ title: 0.5, subtitle: 1.25, location: 1.5, date: 0.75 }, 2), 10)).toEqual({ title: 10, subtitle: 25, location: 30, date: 15 })
  })
  it('clamps persisted values to 50–250% and ignores non-finite ones', () => {
    expect(overlayUnits(sized({ title: 0.1 }), 10).title).toBe(5)
    expect(overlayUnits(sized({ title: 9 }), 10).title).toBe(25)
    expect(overlayUnits(sized({ title: Number.NaN }), 10).title).toBe(10)
    expect(overlayUnits(sized({}, Number.POSITIVE_INFINITY), 10).title).toBe(10)
  })
})

describe('migrateStyle', () => {
  it('maps the pre-v4 flat style onto placements', () => {
    const style = migrateStyle({ font: 'barlow', textScale: 1.4, mapBoxScale: 0.8, textCorner: 'TOP_LEFT' })
    expect(style.font).toBe('barlow')
    expect(style.text).toEqual({ corner: 'TOP_LEFT', free: null, scale: 1.4 })
    expect(style.map.scale).toBe(0.8)
    expect(style.sizes).toEqual(defaultOverlayStyle.sizes)
    expect(migrateStyle(undefined)).toEqual(defaultOverlayStyle)
  })
  it('keeps per-role sizes, dragged positions and map zoom/pan', () => {
    const style = migrateStyle({
      titleScale: 1.5,
      subtitleScale: 0.8,
      locationScale: 1.2,
      dateScale: 0.9,
      textFreePos: { x: 0.2, y: 0.8 },
      mapFreePos: { x: 0.7, y: 0.3 },
      mapInternalZoom: 2,
      mapInternalPanX: 0.25,
      mapInternalPanY: -0.1,
    })
    expect(style.sizes).toEqual({ title: 1.5, subtitle: 0.8, location: 1.2, date: 0.9 })
    expect(style.text.free).toEqual({ x: 0.2, y: 0.8 })
    expect(style.map.free).toEqual({ x: 0.7, y: 0.3 })
    expect(style.zoom).toBe(2)
    expect(style.pan).toEqual({ x: 0.25, y: -0.1 })
  })
})

const textSizes = (row: Row | undefined) => row?.spans.flatMap((s) => (s.kind === 'text' ? [s.size] : [])) ?? []

describe('buildRows', () => {
  it('leaves out a date that is not known', () => {
    const spot: TransportInfo = { ...base, mode: 'SPOT', spot: { lines: ['A', '', ''] }, photo: { ...base.photo, display: 'NONE' }, dateDisplay: 'DATE_AND_TIME' }
    expect(buildRows(ctx, spot, defaultOverlayStyle, 1, 1000)).toHaveLength(2)
    expect(buildRows(ctx, { ...spot, date: '', time: '' }, defaultOverlayStyle, 1, 1000)).toHaveLength(1)
  })

  const ctx = { font: '', measureText: (text: string) => ({ width: text.length * 10 }) } as unknown as CanvasRenderingContext2D

  it('keeps a flight + registration row tall enough for an enlarged subtitle', () => {
    const [row] = buildRows(ctx, { ...base, flight: { ...base.flight, registration: 'JA123A' } }, sized({ title: 0.5, subtitle: 2.5 }), 1, 1000)
    expect(row?.height).toBe(54 * 2.5)
    expect(textSizes(row)).toEqual([23, 97.5])
  })

  it('applies location and date percentages to their own rows', () => {
    const info: TransportInfo = { ...base, mode: 'SPOT', photo: { ...base.photo, name: 'Osaka', display: 'NAME' } }
    const rows = buildRows(ctx, info, sized({ location: 1.5, date: 0.5 }), 1, 1000)
    expect(textSizes(rows.at(-2))).toEqual([42])
    expect(rows.at(-1)?.spans[0]).toMatchObject({ kind: 'text', text: '2026/01/02', size: 12.5 })
  })

  it('treats the first visible spot line as the title', () => {
    const info: TransportInfo = { ...base, mode: 'SPOT', spot: { lines: ['', 'Second', 'Third'] }, photo: { ...base.photo, display: 'NONE' }, dateDisplay: 'NONE' }
    const rows = buildRows(ctx, info, sized({ title: 2, subtitle: 0.5 }), 1, 1000)
    expect(rows.map((r) => r.height)).toEqual([112, 28])
  })

  it('splits a long station pair onto two rows', () => {
    const train = { ...base.train, line: '', name: '', vehicle: '' }
    const short = buildRows(ctx, { ...base, mode: 'TRAIN', train, dateDisplay: 'NONE', photo: { ...base.photo, display: 'NONE' } }, defaultOverlayStyle, 1, 1000)
    expect(short).toHaveLength(1)
    const long = { ...train, from: { ...train.from, name: 'A'.repeat(50) } }
    expect(buildRows(ctx, { ...base, mode: 'TRAIN', train: long, dateDisplay: 'NONE', photo: { ...base.photo, display: 'NONE' } }, defaultOverlayStyle, 1, 1000)).toHaveLength(2)
  })
})

describe('hitTest', () => {
  it('detects text and map', () => {
    const layout = { text: { x: 100, y: 100, width: 200, height: 80 }, map: { x: 10, y: 10, width: 50, height: 50 } }
    expect(hitTest(layout, 150, 120)).toBe('text')
    expect(hitTest(layout, 20, 20)).toBe('map')
    expect(hitTest(layout, 500, 500)).toBeNull()
  })
})
