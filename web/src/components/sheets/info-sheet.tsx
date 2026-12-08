import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { ArrowUpDown, Calendar, Check, ChevronRight, Clock, History, Loader2, LocateFixed, MapPin, Plane, Search, TrainFront, X } from 'lucide-react'
import { toast } from 'sonner'
import { ModeIcon } from '@/components/editor/route-chip'
import { SectionCard } from '@/components/section-card'
import { Segmented } from '@/components/segmented'
import { SheetShell } from '@/components/sheets/sheet-shell'
import { Button } from '@/components/ui/button'
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { ScrollArea } from '@/components/ui/scroll-area'
import { useDialogFocusReturn } from '@/hooks/use-dialog-focus'
import { useIsMobile } from '@/hooks/use-media-query'
import {
  fetchDrivingRoute,
  findAirportByIata,
  reverseGeocode,
  searchAirlines,
  searchAirports,
  searchPlaces,
  searchRailLines,
  searchStations,
  type PlaceCandidate,
} from '@/lib/data'
import { formatLatLon, parseDegrees } from '@/lib/geo'
import { currentPosition } from '@/lib/open-media'
import { loadTrainRoute } from '@/lib/rail-geometry'
import { useAppStore } from '@/store/app-store'
import { useUiStore } from '@/store/ui-store'
import {
  EMPTY_PLACE,
  MODE_LABELS,
  summaryLabel,
  type Coord,
  type Place,
  type TransportInfo,
  type TransportMode,
} from '@/types'

type RouteKey = 'flight' | 'train' | 'road'
type End = 'from' | 'to'

function patch<K extends RouteKey>(info: TransportInfo, key: K, change: Partial<TransportInfo[K]>): TransportInfo {
  return { ...info, [key]: { ...info[key], ...change } }
}

const withPhoto = (info: TransportInfo, coord: Coord | null, name: string): TransportInfo => ({ ...info, photo: { ...info.photo, coord, name } })

// ---------------------------------------------------------------------------
// Search: every picker lists options that know how to apply themselves.

interface Option {
  key: string
  title: string
  subtitle: string
  apply: (info: TransportInfo) => TransportInfo
}

interface SearchSpec {
  title: string
  run: (query: string, info: TransportInfo) => Promise<Option[]>
  /** Accepts the typed text as-is; absent when a coordinate is required. */
  freeText?: (text: string, info: TransportInfo) => Promise<TransportInfo>
}

const placeOption = (p: PlaceCandidate, apply: (place: Place) => (i: TransportInfo) => TransportInfo): Option => ({
  key: `${p.name}:${p.coord.lat}:${p.coord.lon}`,
  title: p.name,
  subtitle: [p.subtitle, formatLatLon(p.coord, 4)].filter(Boolean).join(' · '),
  apply: apply({ name: p.name, code: '', coord: p.coord }),
})

const named = (key: RouteKey, end: End) => async (text: string, info: TransportInfo) => patch(info, key, { [end]: { ...EMPTY_PLACE, name: text } })

function airportSearch(end: End): SearchSpec {
  const set = (place: Place) => (i: TransportInfo) => patch(i, 'flight', { [end]: place })
  return {
    title: end === 'from' ? '出発空港を検索' : '到着空港を検索',
    run: async (q) =>
      (await searchAirports(q)).map((a) => ({
        key: `${a.iata}-${a.icao}`,
        title: `${a.iata} — ${a.name}`,
        subtitle: `${a.city}, ${a.country}`,
        apply: set({ name: a.name, code: a.iata, coord: { lat: a.lat, lon: a.lon } }),
      })),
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
      const places = q.trim() ? (await searchPlaces(q, info.photo.coord)).map((p) => placeOption(p, set)) : []
      return [...stations, ...places]
    },
    freeText: named('train', end),
  }
}

function placeSearch(end: End): SearchSpec {
  return {
    title: end === 'from' ? '出発地を検索' : '目的地を検索',
    run: async (q, info) => (await searchPlaces(q, info.photo.coord)).map((p) => placeOption(p, (place) => (i) => patch(i, 'road', { [end]: place }))),
    freeText: named('road', end),
  }
}

const SEARCHES = {
  'flight.from': airportSearch('from'),
  'flight.to': airportSearch('to'),
  'train.from': stationSearch('from'),
  'train.to': stationSearch('to'),
  'road.from': placeSearch('from'),
  'road.to': placeSearch('to'),
  airline: {
    title: '航空会社を選択',
    run: async (q) =>
      (await searchAirlines(q)).map((a) => ({
        key: a.code,
        title: a.code,
        subtitle: `${a.shortName} · ${a.fullName}`,
        apply: (i) => patch(i, 'flight', { airline: a.code, airlineName: a.fullName }),
      })),
    freeText: async (text, info) => patch(info, 'flight', { airline: text.toUpperCase(), airlineName: text }),
  },
  line: {
    title: '路線を検索',
    run: async (q) =>
      (await searchRailLines(q)).map((l) => ({
        key: `${l.line}-${l.company}`,
        title: l.line,
        subtitle: l.company,
        apply: (i) => {
          const same = i.train.line === l.line && i.train.company === l.company
          return patch(i, 'train', { line: l.line, company: l.company, ...(same ? {} : { from: EMPTY_PLACE, to: EMPTY_PLACE }) })
        },
      })),
    freeText: async (text, info) => patch(info, 'train', { line: text, company: '' }),
  },
  photo: {
    title: '撮影地を検索',
    run: async (q, info) =>
      (await searchPlaces(q, info.photo.coord)).map((p) => ({
        ...placeOption(p, () => (i) => i),
        apply: (i: TransportInfo) => withPhoto(i, p.coord, p.subtitle ? `${p.name}, ${p.subtitle}` : p.name),
      })),
  },
} satisfies Record<string, SearchSpec>
type SearchKey = keyof typeof SEARCHES

/** Resolves the drawn track; returns a notice when it had to fall back to a straight line. */
async function withRoute(info: TransportInfo): Promise<[TransportInfo, string | null]> {
  const { from, to } = info.mode === 'TRAIN' ? info.train : info.road
  if (info.mode === 'AIRPLANE' || info.mode === 'SPOT' || !from.coord || !to.coord) return [{ ...info, route: [] }, null]
  const route =
    info.mode === 'TRAIN'
      ? await loadTrainRoute(info.train).catch(() => [])
      : await fetchDrivingRoute(from.coord, to.coord, info.photo.coord)
  const notice = info.mode === 'TRAIN' ? '鉄道形状を取得できませんでした。直線で表示します' : '道路経路を取得できませんでした。直線で表示します'
  return [{ ...info, route }, route.length ? null : notice]
}

// ---------------------------------------------------------------------------

export function InfoSheet() {
  const open = useUiStore((s) => s.sheet === 'info')
  const closeSheet = useUiStore((s) => s.closeSheet)
  const info = useAppStore((s) => s.info)
  const mediaUrl = useAppStore((s) => s.media?.url)
  const history = useAppStore((s) => s.history)
  const setInfo = useAppStore((s) => s.setInfo)
  const [draft, setDraft] = useState(info)
  const [search, setSearch] = useState<SearchKey | null>(null)
  const [coordOpen, setCoordOpen] = useState(false)
  const [busy, setBusy] = useState<'apply' | 'locate' | null>(null)
  const searchFocus = useDialogFocusReturn()
  /** Bumped by every edit, close and media change; stale async results compare it. */
  const generation = useRef(0)

  /** The store photo the draft was seeded with; while the draft still holds it, late location results flow in. */
  const seededPhoto = useRef(info.photo)

  useEffect(() => {
    generation.current++
    setBusy(null)
    if (!open) return
    const current = useAppStore.getState().info
    seededPhoto.current = current.photo
    setDraft(current)
  }, [open, mediaUrl])

  useEffect(() => {
    const seeded = seededPhoto.current
    if (info.photo === seeded) return
    seededPhoto.current = info.photo
    setDraft((d) => (d.photo === seeded ? { ...d, photo: info.photo } : d))
  }, [info.photo])

  const modeHistory = useMemo(() => history.filter((h) => h.mode === draft.mode).slice(0, 5), [history, draft.mode])

  function edit(update: (d: TransportInfo) => TransportInfo) {
    generation.current++
    setBusy(null)
    setDraft(update)
  }

  /** Sets the photo location now and replaces its label with a geocoded name later. */
  function locate(coord: Coord) {
    edit((d) => withPhoto(d, coord, formatLatLon(coord)))
    const mine = generation.current
    void reverseGeocode(coord).then((name) => {
      if (mine === generation.current) setDraft((d) => withPhoto(d, coord, name))
    })
  }

  async function apply() {
    const mine = ++generation.current
    setBusy('apply')
    const [next, notice] = await withRoute(draft)
    if (mine !== generation.current) return
    setBusy(null)
    setInfo(next, true)
    closeSheet()
    toast.success('透かし情報を適用しました')
    if (notice) toast.info(notice)
  }

  async function locateHere() {
    setBusy('locate')
    const coord = await currentPosition()
    setBusy(null)
    if (!coord) {
      toast.error('現在地を取得できませんでした。座標を手入力してください')
      return
    }
    locate(coord)
    toast.success('現在地を撮影地に設定しました')
  }

  const photo = draft.photo
  return (
    <>
      <SheetShell
        open={open}
        onOpenChange={(next) => !next && closeSheet()}
        title="透かし情報"
        action={
          <Button size="sm" className="rounded-full px-4 font-semibold" onClick={() => void apply()} disabled={busy === 'apply'}>
            {busy === 'apply' && <Loader2 className="size-3.5 animate-spin" />}
            適用
          </Button>
        }
      >
        <div className="space-y-4 pb-4">
          <Segmented
            ariaLabel="透かしモード"
            labels={MODE_LABELS}
            icons={MODE_ICONS}
            value={draft.mode}
            onChange={(mode) => edit((d) => ({ ...d, mode }))}
          />

          {modeHistory.length > 0 && (
            <div className="no-scrollbar flex gap-2 overflow-x-auto pb-1">
              {modeHistory.map((h, n) => (
                <Button
                  key={n}
                  variant="outline"
                  size="sm"
                  className="shrink-0 rounded-full text-xs"
                  onClick={() => edit((d) => ({ ...h, photo: d.photo, date: d.date, time: d.time, dateDisplay: d.dateDisplay }))}
                >
                  <History className="size-3.5" />
                  {summaryLabel(h)}
                </Button>
              ))}
            </div>
          )}

          <LegFields
            draft={draft}
            edit={edit}
            onSearch={(key) => {
              searchFocus.capture()
              setSearch(key)
            }}
          />

          <SectionCard title="日時・撮影地">
            <Segmented
              ariaLabel="日時表示"
              labels={{ DATE_ONLY: '日付のみ', DATE_AND_TIME: '日時', NONE: '非表示' }}
              value={draft.dateDisplay}
              onChange={(dateDisplay) => edit((d) => ({ ...d, dateDisplay }))}
            />
            {draft.dateDisplay !== 'NONE' && (
              <div className="grid grid-cols-2 gap-3">
                <IconInput icon={<Calendar />} type="date" label="日付" value={draft.date} onChange={(date) => edit((d) => ({ ...d, date }))} />
                {draft.dateDisplay === 'DATE_AND_TIME' && (
                  <IconInput icon={<Clock />} type="time" label="時刻" value={draft.time} onChange={(time) => edit((d) => ({ ...d, time }))} />
                )}
              </div>
            )}

            <div className="space-y-2">
              <p className="text-sm font-medium">撮影地</p>
              <div className="rounded-2xl border border-border/70 bg-background/60 p-3">
                <div className="flex items-start gap-2.5">
                  <MapPin className="mt-0.5 size-5 shrink-0 text-primary" />
                  <div className="min-w-0 flex-1">
                    <p className="truncate text-sm font-semibold">{photo.name || (photo.coord ? '座標から設定' : '未設定')}</p>
                    <p className="truncate text-xs text-muted-foreground">
                      {photo.coord ? formatLatLon(photo.coord) : '座標が未設定 — 検索・座標入力・現在地から設定できます'}
                    </p>
                  </div>
                </div>
                <div className="no-scrollbar mt-3 flex gap-2 overflow-x-auto">
                  <Button variant="outline" size="sm" className="shrink-0 rounded-full" onClick={() => setSearch('photo')}>
                    <Search className="size-3.5" />
                    場所を検索
                  </Button>
                  <Button variant="outline" size="sm" className="shrink-0 rounded-full" onClick={() => setCoordOpen(true)}>
                    <MapPin className="size-3.5" />
                    座標入力
                  </Button>
                  <Button variant="outline" size="sm" className="shrink-0 rounded-full" onClick={() => void locateHere()} disabled={busy === 'locate'}>
                    {busy === 'locate' ? <Loader2 className="size-3.5 animate-spin" /> : <LocateFixed className="size-3.5" />}
                    現在地
                  </Button>
                  {(photo.coord || photo.name) && (
                    <Button variant="ghost" size="sm" className="shrink-0 rounded-full text-muted-foreground" onClick={() => edit((d) => withPhoto(d, null, ''))}>
                      <X className="size-3.5" />
                      クリア
                    </Button>
                  )}
                </div>
              </div>
            </div>

            <div className="space-y-2">
              <p className="text-sm font-medium">撮影地ラベルの表示</p>
              <Segmented
                ariaLabel="撮影地ラベルの表示"
                labels={{ NAME: '地名', COORDINATES: '緯度・経度', NONE: '非表示' }}
                value={photo.display}
                onChange={(display) => edit((d) => ({ ...d, photo: { ...d.photo, display } }))}
              />
            </div>
            {photo.display === 'NAME' && (
              <TextField id="location-name" label="表示する地名" value={photo.name} placeholder="Osaka, Japan" onChange={(name) => edit((d) => withPhoto(d, d.photo.coord, name))} />
            )}
          </SectionCard>
        </div>
      </SheetShell>

      <SearchDialog
        spec={search ? SEARCHES[search] : null}
        info={draft}
        onClose={() => setSearch(null)}
        onCloseAutoFocus={searchFocus.onCloseAutoFocus}
        onPick={(update) => {
          edit(update)
          setSearch(null)
        }}
      />
      <CoordinateDialog open={coordOpen} initial={photo.coord} onOpenChange={setCoordOpen} onConfirm={locate} />
    </>
  )
}

const MODE_ICONS: Record<TransportMode, ReactNode> = {
  AIRPLANE: <ModeIcon mode="AIRPLANE" className="size-3.5 shrink-0" />,
  TRAIN: <ModeIcon mode="TRAIN" className="size-3.5 shrink-0" />,
  OTHER: <ModeIcon mode="OTHER" className="size-3.5 shrink-0" />,
  SPOT: <ModeIcon mode="SPOT" className="size-3.5 shrink-0" />,
}
const SPOT_LABELS = ['1行目（メイン見出し）', '2行目（サブ見出し・任意）', '3行目（補足・任意）'] as const
const airportLabel = (p: Place) => (p.code ? `${p.code} · ${p.name}` : '')
const withSpotLine = (info: TransportInfo, n: number, value: string): TransportInfo => ({
  ...info,
  spot: { lines: info.spot.lines.map((line, k) => (k === n ? value : line)) as [string, string, string] },
})

type Edit = (update: (info: TransportInfo) => TransportInfo) => void

/** Inputs of the active mode; pickers open the search dialog for [SearchKey]. */
function LegFields({ draft: d, edit, onSearch }: { draft: TransportInfo; edit: Edit; onSearch: (key: SearchKey) => void }) {
  const pick = (key: SearchKey, label: string, value: string, placeholder: string, icon: ReactNode) => (
    <PickerField label={label} value={value} placeholder={placeholder} icon={icon} onClick={() => onSearch(key)} />
  )
  const swap = (key: RouteKey, label: string) => (
    <Button variant="ghost" size="icon-sm" className="rounded-full" aria-label={label} onClick={() => edit((i) => patch(i, key, { from: i[key].to, to: i[key].from }))}>
      <ArrowUpDown className="size-4" />
    </Button>
  )
  switch (d.mode) {
    case 'AIRPLANE':
      return (
        <SectionCard title="フライト情報" trailing={swap('flight', '出発・到着を入れ替え')}>
          {pick('flight.from', '出発空港', airportLabel(d.flight.from), '空港を検索 (例: HND, KIX)', <Plane className="size-4" />)}
          {pick('flight.to', '到着空港', airportLabel(d.flight.to), '空港を検索 (例: OKA, CTS)', <Plane className="size-4 rotate-180" />)}
          <PickerField
            label="航空会社"
            value={d.flight.airline ? `${d.flight.airline} · ${d.flight.airlineName}` : ''}
            placeholder="航空会社を選択 (任意)"
            icon={<Search className="size-4" />}
            onClick={() => onSearch('airline')}
            onClear={() => edit((i) => patch(i, 'flight', { airline: '', airlineName: '' }))}
          />
          <div className="grid grid-cols-2 gap-3">
            <TextField id="flight-number" label="便名" value={d.flight.number} placeholder="1731" onChange={(number) => edit((i) => patch(i, 'flight', { number }))} />
            <TextField id="registration" label="機体記号 (任意)" value={d.flight.registration} placeholder="JA812A" onChange={(v) => edit((i) => patch(i, 'flight', { registration: v.toUpperCase() }))} />
          </div>
        </SectionCard>
      )
    case 'TRAIN':
      return (
        <SectionCard title="列車・路線情報" trailing={swap('train', '発着駅を入れ替え')}>
          <PickerField
            label="路線名"
            value={d.train.line}
            placeholder="路線を検索（駅選択で自動判定も可）"
            icon={<TrainFront className="size-4" />}
            onClick={() => onSearch('line')}
            onClear={() => edit((i) => patch(i, 'train', { line: '', company: '' }))}
          />
          {pick('train.from', '出発駅', d.train.from.name, '駅を検索', <MapPin className="size-4" />)}
          {pick('train.to', '到着駅', d.train.to.name, '駅を検索', <MapPin className="size-4" />)}
          <div className="grid grid-cols-2 gap-3">
            <TextField id="train-name" label="列車名 (任意)" value={d.train.name} placeholder="はくたか 570" onChange={(name) => edit((i) => patch(i, 'train', { name }))} />
            <TextField id="vehicle" label="車両型式 (任意)" value={d.train.vehicle} placeholder="E7系" onChange={(vehicle) => edit((i) => patch(i, 'train', { vehicle }))} />
          </div>
        </SectionCard>
      )
    case 'OTHER':
      return (
        <SectionCard title="移動ルート情報" trailing={swap('road', '出発・目的地を入れ替え')}>
          <TextField id="transport-name" label="移動手段・タイトル (任意)" value={d.road.title} placeholder="Road Trip / Ferry" onChange={(title) => edit((i) => patch(i, 'road', { title }))} />
          {pick('road.from', '出発地', d.road.from.name, '場所を検索', <MapPin className="size-4" />)}
          {pick('road.to', '目的地', d.road.to.name, '場所を検索', <MapPin className="size-4" />)}
        </SectionCard>
      )
    case 'SPOT':
      return (
        <SectionCard title="スポットテキスト">
          {SPOT_LABELS.map((label, n) => (
            <TextField key={label} id={`spot${n + 1}`} label={label} value={d.spot.lines[n] ?? ''} placeholder="" onChange={(v) => edit((i) => withSpotLine(i, n, v))} />
          ))}
        </SectionCard>
      )
  }
}

function TextField({ id, label, value, placeholder, onChange }: { id: string; label: string; value: string; placeholder: string; onChange: (value: string) => void }) {
  return (
    <div className="space-y-1.5">
      <Label htmlFor={id}>{label}</Label>
      <Input id={id} value={value} onChange={(e) => onChange(e.target.value)} placeholder={placeholder} />
    </div>
  )
}

function IconInput({ icon, type, label, value, onChange }: { icon: ReactNode; type: 'date' | 'time'; label: string; value: string; onChange: (value: string) => void }) {
  return (
    <div className="relative">
      <span className="pointer-events-none absolute top-1/2 left-2.5 -translate-y-1/2 text-muted-foreground [&>svg]:size-3.5">{icon}</span>
      <Input type={type} aria-label={label} className="pl-8" value={value} onChange={(e) => e.target.value && onChange(e.target.value)} />
    </div>
  )
}

function PickerField({ label, value, placeholder, icon, onClick, onClear }: { label: string; value: string; placeholder: string; icon: ReactNode; onClick: () => void; onClear?: () => void }) {
  return (
    <div className="flex items-center gap-3 rounded-2xl border border-border/70 bg-background/60 px-3 py-3">
      <span className="text-primary">{icon}</span>
      <button type="button" className="min-w-0 flex-1 text-left" onClick={onClick} aria-label={`${label}を選択`}>
        <span className="block text-xs leading-4 font-medium text-muted-foreground">{label}</span>
        <span className={value ? 'block truncate text-sm font-semibold' : 'block truncate text-sm text-muted-foreground'}>{value || placeholder}</span>
      </button>
      {onClear && value && (
        <Button variant="ghost" size="icon-xs" className="rounded-full" onClick={onClear} aria-label={`${label}をクリア`}>
          <X className="size-3.5" />
        </Button>
      )}
      <ChevronRight className="size-4 shrink-0 text-muted-foreground" />
    </div>
  )
}

function SearchDialog({
  spec,
  info,
  onClose,
  onCloseAutoFocus,
  onPick,
}: {
  spec: SearchSpec | null
  info: TransportInfo
  onClose: () => void
  onCloseAutoFocus: (event: Event) => void
  onPick: (update: (info: TransportInfo) => TransportInfo) => void
}) {
  const isMobile = useIsMobile()
  const [query, setQuery] = useState('')
  const [results, setResults] = useState<{ kind: 'loading' } | { kind: 'error' } | { kind: 'done'; options: Option[] }>({ kind: 'loading' })

  useEffect(() => setQuery(''), [spec])

  useEffect(() => {
    if (!spec) return
    let live = true
    setResults({ kind: 'loading' })
    const timer = setTimeout(() => {
      spec.run(query, info).then(
        (options) => {
          if (live) setResults({ kind: 'done', options })
        },
        (err: unknown) => {
          console.error(err)
          if (live) setResults({ kind: 'error' })
        },
      )
    }, query ? 350 : 0)
    return () => {
      live = false
      clearTimeout(timer)
    }
  }, [spec, query, info])

  const trimmed = query.trim()
  const freeText = spec?.freeText
  const submitFreeText = () => {
    if (freeText && trimmed) void freeText(trimmed, info).then((next) => onPick(() => next))
  }

  return (
    <Dialog open={spec != null} onOpenChange={(open) => !open && onClose()}>
      <DialogContent
        className={isMobile ? 'top-auto bottom-0 max-h-[86dvh] w-full max-w-full translate-y-0 rounded-t-[2rem] rounded-b-none p-0' : 'max-w-md rounded-3xl p-0'}
        onCloseAutoFocus={onCloseAutoFocus}
      >
        <DialogHeader className="min-w-0 border-b border-border/60 px-5 py-4">
          <DialogTitle>{spec?.title}</DialogTitle>
          <DialogDescription className="sr-only">候補を検索して選択します</DialogDescription>
          <div className="relative mt-2">
            <Search className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground" />
            <Input
              aria-label="検索語"
              autoFocus
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Enter' && freeText && trimmed) {
                  e.preventDefault()
                  submitFreeText()
                }
              }}
              placeholder="名前・コードで絞り込み"
              className="pr-9 pl-9"
            />
            {query && (
              <button
                type="button"
                className="absolute top-1/2 right-2 flex size-6 -translate-y-1/2 items-center justify-center rounded-full text-muted-foreground hover:bg-muted"
                onClick={() => setQuery('')}
                aria-label="検索語をクリア"
              >
                <X className="size-3.5" />
              </button>
            )}
          </div>
          {freeText && trimmed && (
            <Button variant="ghost" size="sm" className="mt-1 h-8 max-w-full self-end truncate text-xs" title={`「${trimmed}」を直接入力`} onClick={submitFreeText}>
              直接入力
            </Button>
          )}
        </DialogHeader>
        <ScrollArea className="h-[min(60dvh,26rem)]">
          <div className="p-2">
            {results.kind === 'loading' && (
              <div role="status" aria-live="polite" className="flex items-center justify-center gap-2 py-3 text-sm text-muted-foreground">
                <Loader2 className="size-4 animate-spin" /> 検索中…
              </div>
            )}
            {results.kind === 'error' && <p role="alert" className="px-3 py-4 text-center text-sm text-destructive">検索に失敗しました。通信状態を確認して再度お試しください。</p>}
            {results.kind === 'done' &&
              results.options.map((option) => (
                <button key={option.key} type="button" className="flex w-full flex-col rounded-xl px-3 py-2 text-left hover:bg-muted" onClick={() => onPick(option.apply)}>
                  <span className="text-sm font-semibold">{option.title}</span>
                  <span className="text-xs text-muted-foreground">{option.subtitle}</span>
                </button>
              ))}
            {results.kind === 'done' && !results.options.length && (
              <p className="px-3 py-8 text-center text-sm text-muted-foreground">候補が見つかりません。別のキーワードで検索してください。</p>
            )}
          </div>
        </ScrollArea>
      </DialogContent>
    </Dialog>
  )
}

function CoordinateDialog({ open, initial, onOpenChange, onConfirm }: { open: boolean; initial: Coord | null; onOpenChange: (open: boolean) => void; onConfirm: (coord: Coord) => void }) {
  const [lat, setLat] = useState('')
  const [lon, setLon] = useState('')
  const [invalid, setInvalid] = useState(false)

  useEffect(() => {
    if (!open) return
    setLat(initial?.lat.toFixed(6) ?? '')
    setLon(initial?.lon.toFixed(6) ?? '')
    setInvalid(false)
  }, [open, initial])

  function confirm() {
    const parsed = { lat: parseDegrees(lat, 'lat'), lon: parseDegrees(lon, 'lon') }
    if (parsed.lat == null || parsed.lon == null) {
      setInvalid(true)
      return
    }
    onConfirm({ lat: parsed.lat, lon: parsed.lon })
    onOpenChange(false)
  }

  const field = (id: string, label: string, value: string, set: (v: string) => void, placeholder: string) => (
    <div className="space-y-1.5">
      <Label htmlFor={id}>{label}</Label>
      <Input
        id={id}
        aria-invalid={invalid}
        value={value}
        onChange={(e) => {
          set(e.target.value)
          setInvalid(false)
        }}
        placeholder={placeholder}
      />
    </div>
  )

  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="max-h-[min(90dvh,32rem)] overflow-y-auto rounded-[28px] pb-[max(1.25rem,env(safe-area-inset-bottom))]">
        <DialogHeader>
          <DialogTitle>緯度・経度を入力</DialogTitle>
          <DialogDescription>小数の度（例: 35.65858 / 139.74543）または度分秒で入力できます。</DialogDescription>
        </DialogHeader>
        <div className="space-y-3">
          {field('coord-lat', '緯度（-90〜90）', lat, setLat, '35.65858')}
          {field('coord-lon', '経度（-180〜180）', lon, setLon, '139.74543')}
          {invalid && (
            <p role="alert" className="text-xs text-destructive">
              緯度は -90〜90、経度は -180〜180 の範囲で入力してください
            </p>
          )}
          <div className="flex justify-end gap-2 pt-1">
            <Button variant="ghost" onClick={() => onOpenChange(false)}>
              キャンセル
            </Button>
            <Button onClick={confirm}>
              <Check className="size-4" />
              決定
            </Button>
          </div>
        </div>
      </DialogContent>
    </Dialog>
  )
}
