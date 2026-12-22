import { useEffect, useRef, useState } from 'react'
import { Loader2 } from 'lucide-react'
import { toast } from 'sonner'
import type { MapState } from '@/App'
import { FloatingToolbar, type ExportRequest } from '@/components/editor/floating-toolbar'
import { PreviewStage } from '@/components/editor/preview-stage'
import { RouteChip } from '@/components/editor/route-chip'
import { CropSheet } from '@/components/sheets/crop-sheet'
import { InfoSheet } from '@/components/sheets/info-sheet'
import { StyleSheet } from '@/components/sheets/style-sheet'
import { Button } from '@/components/ui/button'
import { Card } from '@/components/ui/card'
import { Progress } from '@/components/ui/progress'
import { useMediaElement } from '@/hooks/use-media-element'
import { useSheetLayout, type SheetLayout } from '@/hooks/use-media-query'
import { canExportVideo, deliver, effectiveAspect, exportFilename, exportImage, exportVideo, type OverlayParams } from '@/lib/export'
import { loadOverlayFont, overlayText } from '@/lib/fonts'
import { EMPTY_MAP_DATASETS, type MapDatasets } from '@/lib/map-data'
import { disposeVideo, hiddenVideo } from '@/lib/media'
import { cn } from '@/lib/utils'
import { useAppStore } from '@/store/app-store'
import { useUiStore } from '@/store/ui-store'
import type { ExportFormat, MediaAsset } from '@/types'

/** Room the editor leaves for an open side sheet. */
const SHEET_SHIFT: Record<SheetLayout, { content: string; stage: string }> = {
  bottom: { content: '', stage: '' },
  side: { content: 'md:pr-[25rem]', stage: 'md:right-[25rem]' },
  'side-compact': { content: 'pr-[min(20rem,70vw)]', stage: 'right-[min(20rem,70vw)] md:right-[min(20rem,70vw)]' },
}

interface EditorProps {
  media: MediaAsset
  datasets: MapDatasets | null
  mapState: MapState
  renderKey: number
  onRetryMap: () => void
}

async function loadedVideo(url: string): Promise<HTMLVideoElement> {
  const video = hiddenVideo(url)
  await new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('動画の読み込みがタイムアウトしました')), 10_000)
    video.onloadedmetadata = () => {
      clearTimeout(timer)
      resolve()
    }
    video.onerror = () => {
      clearTimeout(timer)
      reject(new Error('動画を読み込めませんでした'))
    }
  }).catch((err: unknown) => {
    disposeVideo(video)
    throw err
  })
  return video
}

/** Renders the composited media and hands it to the share sheet or a download. */
interface ExportJob {
  media: MediaAsset
  request: ExportRequest
  params: OverlayParams
  defaultFormat: ExportFormat
  onProgress: (progress: number) => void
  signal: AbortSignal
}

async function runExport({ media, request, params, defaultFormat, onProgress, signal }: ExportJob): Promise<string> {
  if (media.type === 'video') {
    const video = await loadedVideo(media.url)
    try {
      const result = await exportVideo({ video, ...params, onProgress, signal })
      const status = await deliver(result.blob, exportFilename(result.extension), request.share)
      const audioNote = result.audioCaptureFailed ? '（音声を取得できませんでした）' : ''
      return `${statusMessage(status, result.extension)}${audioNote}`
    } finally {
      disposeVideo(video)
    }
  }
  const format = request.format ?? defaultFormat
  const ext = format === 'PNG_LOSSLESS' ? 'png' : 'jpg'
  const status = await deliver(await exportImage(media.image, format, params), exportFilename(ext), request.share)
  return statusMessage(status, ext)
}

function statusMessage(status: Awaited<ReturnType<typeof deliver>>, ext: string): string {
  switch (status) {
    case 'shared':
      return '共有メニューを開きました'
    case 'cancelled':
      return '共有をキャンセルしました'
    case 'share-failed':
      return `共有できなかったため、${ext.toUpperCase()} を保存しました`
    case 'downloaded':
      return `${ext.toUpperCase()} を保存しました`
  }
}

export function Editor({ media, datasets, mapState, renderKey, onRetryMap }: EditorProps) {
  const info = useAppStore((s) => s.info)
  const style = useAppStore((s) => s.style)
  const crop = useAppStore((s) => s.crop)
  const exportFormat = useAppStore((s) => s.settings.exportFormat)
  const resetLayout = useAppStore((s) => s.resetLayout)
  const openSheet = useUiStore((s) => s.openSheet)
  const sheet = useUiStore((s) => s.sheet)
  const layout = useSheetLayout()
  const shift = sheet ? SHEET_SHIFT[layout] : SHEET_SHIFT.bottom
  const compactSide = sheet != null && layout === 'side-compact'
  const compactSheetOpen = layout === 'bottom' && (sheet === 'style' || sheet === 'crop')
  const { element, error } = useMediaElement(media)
  const [progress, setProgress] = useState<number | null>(null)
  const abortRef = useRef<AbortController | null>(null)
  const isVideo = media.type === 'video'
  const mapDatasets = datasets ?? EMPTY_MAP_DATASETS

  useEffect(() => {
    if (error) toast.error(error)
  }, [error])

  async function onExport(request: ExportRequest) {
    if (mapState.kind === 'loading' || mapState.kind === 'error') {
      toast.info(mapState.kind === 'error' ? '地図データを読み込めませんでした。再試行してください' : '地図データを準備中です')
      return
    }
    if (isVideo && !canExportVideo()) {
      toast.error('このブラウザは動画の書き出しに対応していません')
      return
    }
    const controller = new AbortController()
    abortRef.current = controller
    setProgress(0)
    try {
      await loadOverlayFont(style.font, overlayText(info)).catch((err: unknown) => {
        console.error(err)
        toast.warning('フォントを読み込めなかったため、代替フォントで書き出します')
      })
      const params = { info, style, crop, datasets: mapDatasets }
      toast.success(await runExport({ media, request, params, defaultFormat: exportFormat, onProgress: setProgress, signal: controller.signal }))
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError') {
        toast.info('書き出しをキャンセルしました')
      } else {
        console.error(err)
        toast.error(err instanceof Error ? err.message : '書き出しに失敗しました')
      }
    } finally {
      abortRef.current = null
      setProgress(null)
    }
  }

  return (
    <div className={cn('flex min-h-0 flex-1 flex-col', compactSide ? 'pb-0' : 'pb-24')}>
      <RouteChip info={info} onClick={() => openSheet('info')} className={shift.content} />
      <MapStatusChip state={mapState} onRetry={onRetryMap} />
      <div
        className={cn(
          'relative flex min-h-0 flex-1 items-center justify-center px-3 pb-2 sm:px-6',
          shift.content,
          compactSheetOpen && 'max-md:max-h-[calc(50dvh-8.5rem)]',
        )}
      >
        <PreviewStage
          key={media.url}
          element={element}
          aspect={effectiveAspect(crop, media.width, media.height)}
          datasets={mapDatasets}
          renderKey={renderKey}
          className={shift.stage}
        />
      </div>
      {!compactSheetOpen && (
        <div className={cn('hidden flex-col items-center gap-2 px-6 pb-4 text-center [@media(min-height:520px)]:flex', shift.content)}>
          <p className="text-xs leading-5 text-muted-foreground">テキスト・地図をドラッグ / 右上のハンドルでサイズ変更</p>
          <p className="text-xs leading-5 text-muted-foreground">
            元画像 {media.width} × {media.height}
          </p>
        </div>
      )}
      {!compactSide && (
        <FloatingToolbar
          isVideo={isVideo}
          disabled={progress != null || mapState.kind === 'loading' || mapState.kind === 'error'}
          className={shift.content}
          onOpen={openSheet}
          onExport={(request) => void onExport(request)}
          onResetLayout={resetLayout}
        />
      )}
      <InfoSheet />
      <StyleSheet />
      <CropSheet />
      {progress != null && <ExportProgress isVideo={isVideo} progress={progress} onCancel={() => abortRef.current?.abort()} />}
    </div>
  )
}

function MapStatusChip({ state, onRetry }: { state: MapState; onRetry: () => void }) {
  if (state.kind !== 'loading' && state.kind !== 'error') return null
  return (
    <div className="mx-auto mt-1 flex items-center gap-2 rounded-full border border-border/70 bg-card/80 px-3 py-1 text-xs text-muted-foreground">
      {state.kind === 'error' ? '地図データを読み込めませんでした' : '地図データを準備中…'}
      {state.kind === 'error' && (
        <Button variant="ghost" size="sm" className="rounded-full px-3" onClick={onRetry}>
          再試行
        </Button>
      )}
    </div>
  )
}

function ExportProgress({ isVideo, progress, onCancel }: { isVideo: boolean; progress: number; onCancel: () => void }) {
  return (
    <div role="status" aria-live="polite" aria-busy="true" className="fixed inset-0 z-[70] flex items-center justify-center bg-background/70 backdrop-blur-sm">
      <Card className="w-[min(20rem,calc(100vw-2rem))] items-center gap-4 rounded-3xl border-0 p-6 shadow-2xl">
        <Loader2 className="size-10 animate-spin text-primary" />
        <div className="w-full space-y-2 text-center">
          <p className="text-sm font-semibold">{isVideo ? '動画を書き出し中…' : '画像を保存中…'}</p>
          {isVideo && <Progress value={progress * 100} />}
          <p className="text-xs leading-5 text-muted-foreground">このままタブを閉じずにお待ちください。タブを切り替えると動画が乱れる場合があります。</p>
          {isVideo && (
            <Button variant="outline" size="sm" className="rounded-full" onClick={onCancel}>
              キャンセル
            </Button>
          )}
        </div>
      </Card>
    </div>
  )
}
