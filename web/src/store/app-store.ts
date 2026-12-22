import { create } from 'zustand'
import { persist } from 'zustand/middleware'
import {
  defaultCropFrame,
  defaultOverlayStyle,
  defaultTransportInfo,
  type AppSettings,
  type Coord2,
  type CropFrameSettings,
  type MediaAsset,
  type OverlayStyle,
  type StylePreset,
  type TransportInfo,
} from '@/types'

const preset = (id: string, name: string, patch: Partial<OverlayStyle>): StylePreset => ({
  id,
  name,
  style: { ...defaultOverlayStyle, ...patch },
})

const corners = (text: OverlayStyle['text']['corner'], map: OverlayStyle['map']['corner']) => ({
  text: { ...defaultOverlayStyle.text, corner: text },
  map: { ...defaultOverlayStyle.map, corner: map },
})

const builtInPresets: StylePreset[] = [
  preset('classic_sukashi', 'Sukashi Classic (Outfit)', {}),
  preset('rail_amber', 'Shinkansen Amber (Barlow)', { font: 'barlow', routeColor: '#ffb900', ...corners('TOP_LEFT', 'TOP_RIGHT') }),
  preset('kaisei_mincho', 'Kaisei 旅情明朝', { font: 'kaisei-tokumin', routeColor: '#d83b01', ...corners('BOTTOM_LEFT', 'TOP_RIGHT') }),
  preset('white_frame_ink', 'White Frame Ink', { font: 'dm-sans', textColor: '#1a1a1a', routeColor: '#0078d7', borderColor: '#1a1a1a' }),
]

const defaultSettings: AppSettings = {
  themeMode: 'SYSTEM',
  dynamicColor: true,
  exportFormat: 'JPEG_95',
  autoLocationEnabled: true,
}

export interface AppState {
  media: MediaAsset | null
  info: TransportInfo
  style: OverlayStyle
  crop: CropFrameSettings
  settings: AppSettings
  /** Recent transport entries without photo, date or route. */
  history: TransportInfo[]
  presets: StylePreset[]
  /** Bumped on every committed info or media change; async writers compare it. */
  infoRevision: number
  /** Replaces the media, resetting crop and everything tied to the old photo. */
  setMedia: (media: MediaAsset, photo: Pick<TransportInfo, 'photo' | 'date' | 'time'>) => number
  setInfo: (info: TransportInfo, record?: boolean) => number
  /** Applies [update] only if nothing changed the info since [revision]; returns the new revision. */
  updateInfoIf: (revision: number, update: (info: TransportInfo) => TransportInfo) => number | null
  updateStyle: (patch: Partial<OverlayStyle>) => void
  resetLayout: () => void
  updateCrop: (patch: Partial<CropFrameSettings>) => void
  resetCrop: () => void
  updateSettings: (patch: Partial<AppSettings>) => void
  savePreset: (name: string) => void
  deletePreset: (id: string) => void
  clearHistory: () => void
}

function remember(history: TransportInfo[], entry: TransportInfo): TransportInfo[] {
  const key = JSON.stringify(entry)
  const others = history.filter((h) => JSON.stringify(h) !== key)
  const sameMode = others.filter((h) => h.mode === entry.mode).slice(0, 4)
  return [entry, ...sameMode, ...others.filter((h) => h.mode !== entry.mode)].slice(0, 20)
}

/** Fields of the pre-v4 flat style; only what migration needs. */
interface LegacyStyle {
  font?: OverlayStyle['font']
  textColor?: string
  routeColor?: string
  borderColor?: string
  showMap?: boolean
  showOriginPlaneBadge?: boolean
  textCorner?: OverlayStyle['text']['corner']
  mapCorner?: OverlayStyle['map']['corner']
  textScale?: number
  mapBoxScale?: number
  textFreePos?: Coord2 | null
  mapFreePos?: Coord2 | null
  titleScale?: number
  subtitleScale?: number
  locationScale?: number
  dateScale?: number
  mapInternalZoom?: number
  mapInternalPanX?: number
  mapInternalPanY?: number
}

const LEGACY_DEFAULTS: Required<LegacyStyle> = {
  font: defaultOverlayStyle.font,
  textColor: defaultOverlayStyle.textColor,
  routeColor: defaultOverlayStyle.routeColor,
  borderColor: defaultOverlayStyle.borderColor,
  showMap: defaultOverlayStyle.showMap,
  showOriginPlaneBadge: defaultOverlayStyle.showOriginPlaneBadge,
  textCorner: defaultOverlayStyle.text.corner,
  mapCorner: defaultOverlayStyle.map.corner,
  textScale: 1,
  mapBoxScale: 1,
  textFreePos: null,
  mapFreePos: null,
  titleScale: 1,
  subtitleScale: 1,
  locationScale: 1,
  dateScale: 1,
  mapInternalZoom: 1,
  mapInternalPanX: 0,
  mapInternalPanY: 0,
}

export function migrateStyle(old: LegacyStyle = {}): OverlayStyle {
  const o: Required<LegacyStyle> = { ...LEGACY_DEFAULTS, ...old }
  return {
    ...defaultOverlayStyle,
    font: o.font,
    textColor: o.textColor,
    routeColor: o.routeColor,
    borderColor: o.borderColor,
    showMap: o.showMap,
    showOriginPlaneBadge: o.showOriginPlaneBadge,
    text: { corner: o.textCorner, free: o.textFreePos, scale: o.textScale },
    map: { corner: o.mapCorner, free: o.mapFreePos, scale: o.mapBoxScale },
    sizes: { title: o.titleScale, subtitle: o.subtitleScale, location: o.locationScale, date: o.dateScale },
    zoom: o.mapInternalZoom,
    pan: { x: o.mapInternalPanX, y: o.mapInternalPanY },
  }
}

const STORAGE_KEY = 'sukashi-map-web'

export const useAppStore = create<AppState>()(
  persist(
    (set, get) => ({
      media: null,
      info: defaultTransportInfo(),
      style: defaultOverlayStyle,
      crop: defaultCropFrame,
      settings: defaultSettings,
      history: [],
      presets: builtInPresets,
      infoRevision: 0,
      setMedia: (media, photo) => {
        const { media: old, info, infoRevision } = get()
        if (old && old.url !== media.url) URL.revokeObjectURL(old.url)
        set({ media, crop: defaultCropFrame, info: { ...info, ...photo, route: [] }, infoRevision: infoRevision + 1 })
        return infoRevision + 1
      },
      setInfo: (info, record = false) => {
        const revision = get().infoRevision + 1
        const entry: TransportInfo = { ...structuredClone(info), route: [], photo: { ...info.photo, coord: null, name: '' } }
        set((s) => ({ info, infoRevision: revision, history: record ? remember(s.history, entry) : s.history }))
        return revision
      },
      updateInfoIf: (revision, update) => {
        const { info, infoRevision } = get()
        if (infoRevision !== revision) return null
        set({ info: update(info), infoRevision: revision + 1 })
        return revision + 1
      },
      updateStyle: (patch) => set((s) => ({ style: { ...s.style, ...patch } })),
      resetLayout: () =>
        set((s) => ({
          style: {
            ...s.style,
            text: { ...s.style.text, free: null, scale: 1 },
            map: { ...s.style.map, free: null, scale: 1 },
            sizes: defaultOverlayStyle.sizes,
            zoom: 1,
            pan: { x: 0, y: 0 },
          },
        })),
      updateCrop: (patch) => set((s) => ({ crop: { ...s.crop, ...patch } })),
      resetCrop: () => set({ crop: defaultCropFrame }),
      updateSettings: (patch) => set((s) => ({ settings: { ...s.settings, ...patch } })),
      savePreset: (name) =>
        set((s) => ({
          presets: [...s.presets, { id: `custom_${Date.now()}`, name: name.trim() || 'My Preset', style: s.style }],
        })),
      deletePreset: (id) => set((s) => ({ presets: s.presets.filter((p) => p.id !== id || !id.startsWith('custom_')) })),
      clearHistory: () => set({ history: [] }),
    }),
    {
      name: STORAGE_KEY,
      version: 4,
      // v4 restructured info and style; old history entries are dropped.
      migrate: (persisted) => {
        const old = persisted as { style?: LegacyStyle; settings?: Partial<AppSettings>; presets?: { id: string; name: string; style?: LegacyStyle }[] }
        const custom = (old.presets ?? []).filter((p) => p.id.startsWith('custom_'))
        return {
          style: migrateStyle(old.style),
          settings: { ...defaultSettings, ...old.settings },
          history: [],
          presets: [...builtInPresets, ...custom.map((p) => ({ id: p.id, name: p.name, style: migrateStyle(p.style) }))],
        }
      },
      // The next change overwrites the stored state, so keep what could not be read.
      onRehydrateStorage: () => (_state, error) => {
        if (!error) return
        console.error(error)
        const raw = localStorage.getItem(STORAGE_KEY)
        if (raw) localStorage.setItem(`${STORAGE_KEY}-unreadable`, raw)
      },
      partialize: (s) => ({ style: s.style, settings: s.settings, history: s.history, presets: s.presets }),
    },
  ),
)
