import { lazy, Suspense, useEffect, useMemo, useRef, useState } from 'react'
import { Toaster, toast } from 'sonner'
import { EmptyState } from '@/components/empty-state'
import { TopBar } from '@/components/top-bar'
import { TooltipProvider } from '@/components/ui/tooltip'
import { useMediaQuery } from '@/hooks/use-media-query'
import { loadOverlayFont, overlayText } from '@/lib/fonts'
import { ensureMapDatasetsFor, mapDatasetsReady, type MapDatasets } from '@/lib/map-data'
import { isMediaFile } from '@/lib/media'
import { openMedia } from '@/lib/open-media'
import { useAppStore } from '@/store/app-store'
import { useUiStore } from '@/store/ui-store'
import { mapAnchorPoints, type Coord } from '@/types'

const Editor = lazy(() => import('@/components/editor/editor').then((m) => ({ default: m.Editor })))
const CameraDialog = lazy(() => import('@/components/sheets/camera-dialog').then((m) => ({ default: m.CameraDialog })))
const SettingsSheet = lazy(() => import('@/components/sheets/settings-sheet').then((m) => ({ default: m.SettingsSheet })))

export type MapState = { kind: 'hidden' } | { kind: 'loading' } | { kind: 'error' } | { kind: 'ready' }

function mapStateOf(showMap: boolean, ready: boolean, failed: boolean): MapState {
  if (!showMap) return { kind: 'hidden' }
  if (ready) return { kind: 'ready' }
  return failed ? { kind: 'error' } : { kind: 'loading' }
}

const ACCENTS = {
  light: { primary: 'oklch(0.48 0.1 265)', ring: 'oklch(0.55 0.1 265)' },
  dark: { primary: 'oklch(0.78 0.1 265)', ring: 'oklch(0.7 0.1 265)' },
} as const

/**
 * Starts everything opening media will need (editor code, EXIF parser, map data)
 * as soon as the user shows intent, so it overlaps the file dialog / drag.
 */
function warmUp(points: Coord[]) {
  void import('@/components/editor/editor')
  void import('exifr')
  ensureMapDatasetsFor(points)
    .then((datasets) => import('@/lib/renderer').then(({ prewarmMap }) => prewarmMap(datasets)))
    // Only a head start: the editor requests the same data again and reports failures.
    .catch((err: unknown) => console.error(err))
}

function openFiles(files: FileList) {
  const file = Array.from(files).find(isMediaFile)
  if (!file) {
    toast.error('画像または動画を選択してください')
    return
  }
  openMedia(file).catch((err: unknown) => toast.error(err instanceof Error ? err.message : 'メディアを読み込めませんでした'))
}

export default function App() {
  const media = useAppStore((s) => s.media)
  const info = useAppStore((s) => s.info)
  const font = useAppStore((s) => s.style.font)
  const showMap = useAppStore((s) => s.style.showMap)
  const settings = useAppStore((s) => s.settings)
  const sheet = useUiStore((s) => s.sheet)
  const cameraOpen = useUiStore((s) => s.cameraOpen)
  const setCameraOpen = useUiStore((s) => s.setCameraOpen)
  const systemDark = useMediaQuery('(prefers-color-scheme: dark)')
  const inputRef = useRef<HTMLInputElement>(null)
  const [datasets, setDatasets] = useState<MapDatasets | null>(null)
  const [mapFailed, setMapFailed] = useState(false)
  const [mapAttempt, setMapAttempt] = useState(0)
  const [fontVersion, setFontVersion] = useState(0)
  const [dragging, setDragging] = useState(false)
  const mapPoints = useMemo(() => mapAnchorPoints(info), [info])
  const dark = settings.themeMode === 'DARK' || (settings.themeMode === 'SYSTEM' && systemDark)

  const mapState = mapStateOf(showMap, mapDatasetsReady(mapPoints, datasets), mapFailed)

  useEffect(() => {
    void loadOverlayFont(font, overlayText(info))
      .then(() => setFontVersion((v) => v + 1))
      .catch((err: unknown) => {
        console.error(err)
        toast.warning('フォントを読み込めませんでした。代替フォントで表示します', { id: 'font' })
      })
  }, [font, info])

  useEffect(() => {
    if ((!media && !cameraOpen) || !showMap) return
    let current = true
    setMapFailed(false)
    ensureMapDatasetsFor(mapPoints)
      .then((loaded) => {
        if (current) setDatasets(loaded)
      })
      .catch((err: unknown) => {
        if (!current) return
        console.error(err)
        setMapFailed(true)
        toast.error('地図データの読み込みに失敗しました')
      })
    return () => {
      current = false
    }
  }, [media, cameraOpen, mapAttempt, mapPoints, showMap])

  useEffect(() => {
    const root = document.documentElement
    root.classList.toggle('dark', dark)
    const theme = dark ? 'dark' : 'light'
    const accent = settings.dynamicColor ? ACCENTS[theme] : null
    root.style.setProperty('--primary', accent?.primary ?? '')
    root.style.setProperty('--ring', accent?.ring ?? '')
  }, [dark, settings.dynamicColor])

  const pick = () => {
    warmUp(mapPoints)
    inputRef.current?.click()
  }
  const openCamera = () => {
    warmUp(mapPoints)
    setCameraOpen(true)
  }

  return (
    <TooltipProvider delayDuration={250}>
      <div
        className="flex min-h-dvh flex-col"
        onDragEnter={(e) => {
          e.preventDefault()
          if (!dragging) warmUp(mapPoints)
          setDragging(true)
        }}
        onDragOver={(e) => e.preventDefault()}
        onDragLeave={(e) => {
          if (e.currentTarget === e.target) setDragging(false)
        }}
        onDrop={(e) => {
          e.preventDefault()
          setDragging(false)
          if (e.dataTransfer.files.length) openFiles(e.dataTransfer.files)
        }}
      >
        <input
          ref={inputRef}
          type="file"
          accept="image/*,video/*"
          className="hidden"
          onChange={(e) => {
            if (e.target.files?.length) openFiles(e.target.files)
            e.target.value = ''
          }}
        />
        <TopBar onPick={pick} onCamera={openCamera} />
        <main className="flex min-h-0 flex-1 flex-col pr-[env(safe-area-inset-right)] pl-[env(safe-area-inset-left)]">
          {media ? (
            <Suspense fallback={null}>
              <Editor
                media={media}
                datasets={datasets}
                mapState={mapState}
                renderKey={fontVersion}
                onRetryMap={() => setMapAttempt((v) => v + 1)}
              />
            </Suspense>
          ) : (
            <EmptyState onPick={pick} onCamera={openCamera} />
          )}
        </main>
        {dragging && (
          <div className="pointer-events-none fixed inset-3 z-[60] flex items-center justify-center rounded-3xl border-2 border-dashed border-primary bg-background/85 text-sm font-semibold text-primary backdrop-blur">
            ドロップして読み込む
          </div>
        )}
        <Suspense fallback={null}>
          {cameraOpen && <CameraDialog datasets={datasets} />}
          {sheet === 'settings' && <SettingsSheet />}
        </Suspense>
        <Toaster position="top-center" richColors closeButton theme={dark ? 'dark' : 'light'} containerAriaLabel="通知" />
      </div>
    </TooltipProvider>
  )
}
