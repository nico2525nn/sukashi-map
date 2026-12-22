export type TransportMode = 'AIRPLANE' | 'TRAIN' | 'OTHER' | 'SPOT'
export type DateDisplay = 'DATE_ONLY' | 'DATE_AND_TIME' | 'NONE'
export type LocationDisplay = 'NAME' | 'COORDINATES' | 'NONE'
export type Corner = 'TOP_LEFT' | 'TOP_RIGHT' | 'BOTTOM_LEFT' | 'BOTTOM_RIGHT'
export type ExportFormat = 'JPEG_95' | 'PNG_LOSSLESS'
export type ThemeMode = 'SYSTEM' | 'LIGHT' | 'DARK'
export type CropAspectPreset = 'ORIGINAL' | 'FREE' | 'RATIO_4_5' | 'RATIO_9_16' | 'RATIO_2_3' | 'RATIO_1_1'
export type TextRole = 'title' | 'subtitle' | 'location' | 'date'

export interface Coord {
  lon: number
  lat: number
}

/** A route endpoint: an airport (code = IATA), a station or a free place (code = ''). */
export interface Place {
  name: string
  code: string
  coord: Coord | null
}

export interface Endpoints {
  from: Place
  to: Place
}

export interface Flight extends Endpoints {
  airline: string
  airlineName: string
  number: string
  registration: string
}

export interface Train extends Endpoints {
  company: string
  line: string
  name: string
  vehicle: string
}

export interface Road extends Endpoints {
  title: string
}

export interface Spot {
  lines: [string, string, string]
}

export interface Photo {
  coord: Coord | null
  name: string
  display: LocationDisplay
}

/**
 * Every mode keeps its own record so switching modes never loses input;
 * [leg] exposes the active one as a discriminated union.
 */
export interface TransportInfo {
  mode: TransportMode
  flight: Flight
  train: Train
  road: Road
  spot: Spot
  /** Resolved track (rail geometry or driving route) for TRAIN / OTHER. */
  route: Coord[][]
  photo: Photo
  /** `YYYY-MM-DD` and `HH:mm`, the native date/time input formats; empty when unknown. */
  date: string
  time: string
  dateDisplay: DateDisplay
}

export type Leg =
  | { mode: 'AIRPLANE'; flight: Flight }
  | { mode: 'TRAIN'; train: Train }
  | { mode: 'OTHER'; road: Road }
  | { mode: 'SPOT'; spot: Spot }

export interface Placement {
  corner: Corner
  /** Centre as a fraction of the canvas, or null to snap to [corner]. */
  free: Coord2 | null
  scale: number
}

export interface Coord2 {
  x: number
  y: number
}

export interface OverlayStyle {
  font: FontKey
  textColor: string
  routeColor: string
  borderColor: string
  showMap: boolean
  showOriginPlaneBadge: boolean
  text: Placement
  map: Placement
  sizes: Record<TextRole, number>
  zoom: number
  pan: Coord2
}

export interface CropFrameSettings {
  aspectPreset: CropAspectPreset
  isLandscapeOrientation: boolean
  freeAspectRatio: number
  cropCenterX: number
  cropCenterY: number
  cropZoom: number
  frameMarginRatio: number
  frameColor: string
}

export interface StylePreset {
  id: string
  name: string
  style: OverlayStyle
}

export interface AppSettings {
  themeMode: ThemeMode
  dynamicColor: boolean
  exportFormat: ExportFormat
  autoLocationEnabled: boolean
}

interface MediaBase {
  url: string
  name: string
  width: number
  height: number
  file: File
}

/** Images carry their decoded element so the editor, crop sheet and export never re-decode. */
export type MediaAsset = (MediaBase & { type: 'image'; image: HTMLImageElement }) | (MediaBase & { type: 'video' })

export interface AirportRecord {
  iata: string
  icao: string
  name: string
  city: string
  country: string
  lat: number
  lon: number
}

export interface StationRecord {
  name: string
  line: string
  company: string
  code: string
  lat: number
  lon: number
}

export interface RailLineEntry {
  line: string
  company: string
  geometryKey?: string
}

export interface AirlineEntry {
  code: string
  shortName: string
  fullName: string
}

export const MODE_LABELS: Record<TransportMode, string> = {
  AIRPLANE: 'フライト',
  TRAIN: '鉄道',
  OTHER: '移動',
  SPOT: 'スポット',
}

export const CORNER_LABELS: Record<Corner, string> = {
  TOP_LEFT: '左上',
  TOP_RIGHT: '右上',
  BOTTOM_LEFT: '左下',
  BOTTOM_RIGHT: '右下',
}

export const ASPECT_LABELS: Record<CropAspectPreset, string> = {
  ORIGINAL: '元画像',
  FREE: 'フリー',
  RATIO_4_5: '4:5',
  RATIO_9_16: '9:16',
  RATIO_2_3: '2:3',
  RATIO_1_1: '1:1',
}

export const FONTS = {
  outfit: { label: 'Outfit', family: '"Outfit", system-ui, sans-serif' },
  barlow: { label: 'Barlow', family: '"Barlow", system-ui, sans-serif' },
  'jetbrains-mono': { label: 'JetBrains Mono', family: '"JetBrains Mono", ui-monospace, monospace' },
  'dm-sans': { label: 'DM Sans', family: '"DM Sans", system-ui, sans-serif' },
  'kaisei-tokumin': { label: 'Kaisei Tokumin', family: '"Kaisei Tokumin", serif' },
  'noto-sans-jp': { label: 'Noto Sans JP', family: '"Noto Sans JP", system-ui, sans-serif' },
  'noto-serif-jp': { label: 'Noto Serif JP', family: '"Noto Serif JP", serif' },
  artemis: { label: 'ARTEMIS INTER', family: '"Artemis Inter", "Outfit", system-ui, sans-serif' },
  default: { label: 'Default', family: 'system-ui, sans-serif' },
} as const satisfies Record<string, { label: string; family: string }>
export type FontKey = keyof typeof FONTS

export const COLOR_SWATCHES = [
  '#ffffff',
  '#1a1a1a',
  '#767676',
  '#0078d7',
  '#002050',
  '#ffb900',
  '#d83b01',
  '#008272',
  '#107c10',
] as const

const pad = (n: number) => String(n).padStart(2, '0')

export function localDateTime(d: Date): { date: string; time: string } {
  return {
    date: `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`,
    time: `${pad(d.getHours())}:${pad(d.getMinutes())}`,
  }
}

const place = (name: string, code: string, lat: number, lon: number): Place => ({
  name,
  code,
  coord: { lat, lon },
})

export const EMPTY_PLACE: Place = { name: '', code: '', coord: null }

export function defaultTransportInfo(now = new Date()): TransportInfo {
  return {
    mode: 'AIRPLANE',
    flight: {
      airline: 'NH',
      airlineName: 'ANA (All Nippon Airways)',
      number: '1731',
      registration: '',
      from: place('Kansai International Airport', 'KIX', 34.427299, 135.244003),
      to: place('Naha Airport', 'OKA', 26.195801, 127.646004),
    },
    train: {
      company: 'JR東日本',
      line: '北陸新幹線',
      name: 'はくたか 570',
      vehicle: 'E7系',
      from: place('飯山', '001769', 36.845143, 138.359011),
      to: place('東京', '003766', 35.681103, 139.76788),
    },
    road: {
      title: '湘南ドライブ',
      from: place('鎌倉', '', 35.3192, 139.5467),
      to: place('箱根湯本', '', 35.2324, 139.1069),
    },
    spot: { lines: ['SHIBUYA SKY', 'Tokyo Twilight', '229m Above Ground'] },
    route: [],
    photo: { coord: { lat: 34.4342, lon: 135.244 }, name: 'Osaka, Japan', display: 'NAME' },
    ...localDateTime(now),
    dateDisplay: 'DATE_ONLY',
  }
}

export const defaultOverlayStyle: OverlayStyle = {
  font: 'outfit',
  textColor: '#ffffff',
  routeColor: '#ffffff',
  borderColor: '#ffffff',
  showMap: true,
  showOriginPlaneBadge: true,
  text: { corner: 'BOTTOM_RIGHT', free: null, scale: 1 },
  map: { corner: 'BOTTOM_LEFT', free: null, scale: 1 },
  sizes: { title: 1, subtitle: 1, location: 1, date: 1 },
  zoom: 1,
  pan: { x: 0, y: 0 },
}

export const defaultCropFrame: CropFrameSettings = {
  aspectPreset: 'ORIGINAL',
  isLandscapeOrientation: false,
  freeAspectRatio: 1,
  cropCenterX: 0.5,
  cropCenterY: 0.5,
  cropZoom: 1,
  frameMarginRatio: 0,
  frameColor: '#ffffff',
}

export function withPlacement(style: OverlayStyle, target: 'text' | 'map', patch: Partial<Placement>): OverlayStyle {
  return { ...style, [target]: { ...style[target], ...patch } }
}

export function leg(info: TransportInfo): Leg {
  switch (info.mode) {
    case 'AIRPLANE':
      return { mode: info.mode, flight: info.flight }
    case 'TRAIN':
      return { mode: info.mode, train: info.train }
    case 'OTHER':
      return { mode: info.mode, road: info.road }
    case 'SPOT':
      return { mode: info.mode, spot: info.spot }
  }
}

export function endpoints(info: TransportInfo): Endpoints | null {
  const active = leg(info)
  switch (active.mode) {
    case 'AIRPLANE':
      return active.flight
    case 'TRAIN':
      return active.train
    case 'OTHER':
      return active.road
    case 'SPOT':
      return null
  }
}

/** Coordinates that decide which map datasets and viewport are needed. */
export function mapAnchorPoints(info: TransportInfo): Coord[] {
  const ends = endpoints(info)
  return [ends?.from.coord, ends?.to.coord, info.photo.coord].filter((p): p is Coord => p != null)
}

export function flightCode(flight: Flight): string {
  const code = flight.airline.trim().toUpperCase()
  const num = flight.number.trim().toUpperCase()
  const bare = code && num.startsWith(code) ? num.slice(code.length).trim() : num
  return [code, bare].filter(Boolean).join(' ')
}

const joined = (separator: string, parts: string[]) => parts.filter(Boolean).join(separator)

export function summaryLabel(info: TransportInfo): string {
  const active = leg(info)
  switch (active.mode) {
    case 'AIRPLANE': {
      const { from, to } = active.flight
      return joined(' · ', [flightCode(active.flight), joined(' ✈ ', [from.code, to.code])]) || 'Flight'
    }
    case 'TRAIN': {
      const { line, from, to } = active.train
      return joined(' · ', [line, joined(' → ', [from.name, to.name])]) || 'Train'
    }
    case 'OTHER': {
      const { title, from, to } = active.road
      return joined(' · ', [title, joined(' → ', [from.name, to.name])]) || 'Drive'
    }
    case 'SPOT':
      return active.spot.lines.find(Boolean) ?? 'Spot'
  }
}
