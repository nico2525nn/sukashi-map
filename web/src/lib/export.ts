import fixWebmDuration from 'fix-webm-duration'
import type { MapDatasets } from '@/lib/map-data'
import { renderOverlay } from '@/lib/renderer'
import type { CropFrameSettings, ExportFormat, OverlayStyle, TransportInfo } from '@/types'

export interface Rect {
  x: number
  y: number
  width: number
  height: number
}

export interface OverlayParams {
  info: TransportInfo
  style: OverlayStyle
  crop: CropFrameSettings
  datasets: MapDatasets
}

const MAX_EXPORT_PIXELS = 16_000_000
const RATIOS: Record<CropFrameSettings['aspectPreset'], number | null> = {
  ORIGINAL: null,
  FREE: null,
  RATIO_4_5: 4 / 5,
  RATIO_9_16: 9 / 16,
  RATIO_2_3: 2 / 3,
  RATIO_1_1: 1,
}

export function effectiveAspect(crop: CropFrameSettings, srcW: number, srcH: number): number {
  if (crop.aspectPreset === 'FREE') return Math.min(2.5, Math.max(0.4, crop.freeAspectRatio))
  const base = RATIOS[crop.aspectPreset] ?? srcW / Math.max(1, srcH)
  const fixed = RATIOS[crop.aspectPreset] != null && crop.isLandscapeOrientation && base !== 1
  return Math.min(3.2, Math.max(0.3, fixed ? 1 / base : base))
}

export function computeCropRect(srcW: number, srcH: number, crop: CropFrameSettings): Rect {
  const aspect = effectiveAspect(crop, srcW, srcH)
  const zoom = Math.min(5, Math.max(1, crop.cropZoom))
  const baseW = srcW / srcH > aspect ? srcH * aspect : srcW
  const width = Math.max(32, baseW / zoom)
  const height = Math.max(32, baseW / aspect / zoom)
  return {
    x: Math.min(Math.max(0, crop.cropCenterX * srcW - width / 2), srcW - width),
    y: Math.min(Math.max(0, crop.cropCenterY * srcH - height / 2), srcH - height),
    width,
    height,
  }
}

/** Draws the cropped source, optionally inside a coloured frame, filling the canvas. */
export function drawFramedSource(
  ctx: CanvasRenderingContext2D,
  source: CanvasImageSource,
  srcW: number,
  srcH: number,
  crop: CropFrameSettings,
) {
  const { width: w, height: h } = ctx.canvas
  const rect = computeCropRect(srcW, srcH, crop)
  const margin = Math.min(0.49, Math.max(0, crop.frameMarginRatio))
  ctx.clearRect(0, 0, w, h)
  if (margin > 0.001) {
    ctx.fillStyle = crop.frameColor
    ctx.fillRect(0, 0, w, h)
  }
  const inset = margin > 0.001 ? margin : 0
  ctx.drawImage(source, rect.x, rect.y, rect.width, rect.height, (w * inset) / 2, (h * inset) / 2, w * (1 - inset), h * (1 - inset))
}

function canvas2d(width: number, height: number): CanvasRenderingContext2D {
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(width))
  canvas.height = Math.max(1, Math.round(height))
  const ctx = canvas.getContext('2d')
  if (!ctx) throw new Error('Canvas 2D context unavailable')
  return ctx
}

function overlayCanvas(width: number, height: number, params: OverlayParams): HTMLCanvasElement {
  const ctx = canvas2d(width, height)
  renderOverlay(ctx, { width: ctx.canvas.width, height: ctx.canvas.height, ...params })
  return ctx.canvas
}

export async function exportImage(source: HTMLImageElement, format: ExportFormat, params: OverlayParams): Promise<Blob> {
  const crop = computeCropRect(source.naturalWidth, source.naturalHeight, params.crop)
  const scale = Math.min(1, Math.sqrt(MAX_EXPORT_PIXELS / (crop.width * crop.height)))
  const ctx = canvas2d(crop.width * scale, crop.height * scale)
  ctx.imageSmoothingQuality = 'high'
  if (format === 'JPEG_95') {
    // JPEG has no alpha.
    ctx.fillStyle = '#ffffff'
    ctx.fillRect(0, 0, ctx.canvas.width, ctx.canvas.height)
  }
  drawFramedSource(ctx, source, source.naturalWidth, source.naturalHeight, params.crop)
  ctx.drawImage(overlayCanvas(ctx.canvas.width, ctx.canvas.height, params), 0, 0)
  const blob = await new Promise<Blob | null>((resolve) =>
    ctx.canvas.toBlob(resolve, format === 'PNG_LOSSLESS' ? 'image/png' : 'image/jpeg', 0.95),
  )
  if (!blob) throw new Error('画像を書き出せませんでした')
  return blob
}

const p = (v: number) => String(v).padStart(2, '0')

export function exportFilename(ext: string, now = new Date()): string {
  return `SukashiMap_${now.getFullYear()}${p(now.getMonth() + 1)}${p(now.getDate())}_${p(now.getHours())}${p(now.getMinutes())}${p(now.getSeconds())}.${ext}`
}

export function downloadBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob)
  const a = Object.assign(document.createElement('a'), { href: url, download: filename, rel: 'noopener' })
  document.body.appendChild(a)
  a.click()
  a.remove()
  setTimeout(() => URL.revokeObjectURL(url), 10_000)
}

export type Delivery = 'shared' | 'downloaded' | 'cancelled' | 'share-failed'

/** Opens the share sheet when files can be shared, otherwise (or when sharing fails) downloads. */
export async function deliver(blob: Blob, filename: string, share: boolean): Promise<Delivery> {
  const file = new File([blob], filename, { type: blob.type })
  if (share && navigator.canShare?.({ files: [file] })) {
    try {
      await navigator.share({ files: [file], title: 'Sukashi Map' })
      return 'shared'
    } catch (err) {
      if (err instanceof DOMException && err.name === 'AbortError') return 'cancelled'
      console.error(err)
      downloadBlob(blob, filename)
      return 'share-failed'
    }
  }
  downloadBlob(blob, filename)
  return 'downloaded'
}

export function canExportVideo(): boolean {
  return typeof MediaRecorder !== 'undefined' && typeof HTMLCanvasElement.prototype.captureStream === 'function'
}

const VIDEO_MIMES = [
  'video/mp4;codecs=avc1.42E01E,mp4a.40.2',
  'video/mp4;codecs=avc1.42E01E',
  'video/mp4',
  'video/webm;codecs=vp9,opus',
  'video/webm;codecs=vp8,opus',
  'video/webm',
]

export interface VideoExportOptions extends OverlayParams {
  video: HTMLVideoElement
  onProgress?: (progress: number) => void
  signal?: AbortSignal
}

export interface VideoExportResult {
  blob: Blob
  extension: 'webm' | 'mp4'
  hasAudio: boolean
  audioCaptureFailed: boolean
}

type CapturableVideo = HTMLVideoElement & { captureStream?: () => MediaStream; mozCaptureStream?: () => MediaStream }

/**
 * Plays the video once in real time and records the composited canvas.
 * Every wait (play, playback, stop, WebM fix) races cancellation, a timeout
 * and recorder errors, so export can never hang.
 */
export async function exportVideo({ video, onProgress, signal, ...params }: VideoExportOptions): Promise<VideoExportResult> {
  if (!video.videoWidth || !video.videoHeight) throw new Error('動画のサイズを取得できませんでした')
  const crop = computeCropRect(video.videoWidth, video.videoHeight, params.crop)
  const ctx = canvas2d(crop.width, crop.height)
  const overlay = overlayCanvas(ctx.canvas.width, ctx.canvas.height, params)
  const stream = ctx.canvas.captureStream(30)
  const mime = VIDEO_MIMES.find((m) => MediaRecorder.isTypeSupported(m)) ?? 'video/webm'
  const recorder = new MediaRecorder(stream, { mimeType: mime, videoBitsPerSecond: 8_000_000 })
  const chunks: Blob[] = []
  const cleanup: (() => void)[] = [() => stream.getTracks().forEach((track) => track.stop()), () => video.pause()]

  const failure = new Promise<never>((_, reject) => {
    recorder.onerror = (event) => {
      const detail = (event as Event & { error?: Error }).error?.message
      reject(new Error(detail ? `動画の書き出しに失敗しました: ${detail}` : '動画の書き出しに失敗しました'))
    }
    const seconds = Number.isFinite(video.duration) ? video.duration : 30
    const timer = setTimeout(() => reject(new Error('動画の書き出しがタイムアウトしました')), Math.max(15_000, seconds * 2_000 + 10_000))
    cleanup.push(() => clearTimeout(timer))
    if (signal?.aborted) reject(new DOMException('Aborted', 'AbortError'))
    const onAbort = () => reject(new DOMException('Aborted', 'AbortError'))
    signal?.addEventListener('abort', onAbort, { once: true })
    cleanup.push(() => signal?.removeEventListener('abort', onAbort))
  })
  failure.catch(() => undefined)
  const guard = <T>(promise: Promise<T>) => Promise.race([promise, failure])

  const source = video as CapturableVideo
  const capture = source.captureStream ?? source.mozCaptureStream
  let audioCaptureFailed = !capture
  const addAudio = () => {
    try {
      for (const track of capture?.call(video).getAudioTracks() ?? []) {
        if (!stream.getAudioTracks().some((t) => t.id === track.id)) stream.addTrack(track)
      }
    } catch (err) {
      console.error(err)
      audioCaptureFailed = true
    }
  }

  let raf = 0
  cleanup.push(() => cancelAnimationFrame(raf))
  const draw = () => {
    drawFramedSource(ctx, video, video.videoWidth, video.videoHeight, params.crop)
    ctx.drawImage(overlay, 0, 0)
    if (video.duration > 0) onProgress?.(Math.min(1, video.currentTime / video.duration))
    if (!video.ended) raf = requestAnimationFrame(draw)
  }

  try {
    addAudio()
    const stopped = new Promise<Blob>((resolve) => {
      recorder.ondataavailable = (e) => {
        if (e.data.size) chunks.push(e.data)
      }
      recorder.onstop = () => resolve(new Blob(chunks, { type: recorder.mimeType || mime }))
    })
    const ended = new Promise<void>((resolve, reject) => {
      video.addEventListener('ended', () => resolve())
      video.addEventListener('error', () => reject(new Error('動画の再生に失敗しました')))
    })
    if (video.currentTime > 0.02) {
      video.currentTime = 0
      await guard(new Promise((resolve) => video.addEventListener('seeked', resolve)))
    }
    const startedAt = performance.now()
    recorder.start(250)
    await guard(video.play())
    // captureStream may expose audio tracks only after playback starts.
    addAudio()
    draw()
    await guard(ended)
    draw()
    recorder.stop()
    const blob = await guard(stopped)
    if (blob.size === 0) throw new Error('動画データが空です')
    const isWebm = (recorder.mimeType || mime).includes('webm')
    const durationMs = video.duration > 0 ? video.duration * 1000 : performance.now() - startedAt
    const unfixed = (err: unknown) => {
      console.error(err) // Still playable, only the duration header is missing.
      return blob
    }
    const fixed = isWebm ? await guard(fixWebmDuration(blob, durationMs, { logger: false }).catch(unfixed)) : blob
    onProgress?.(1)
    return { blob: fixed, extension: isWebm ? 'webm' : 'mp4', hasAudio: stream.getAudioTracks().length > 0, audioCaptureFailed }
  } finally {
    try {
      if (recorder.state !== 'inactive') recorder.stop()
    } catch {
      // An errored recorder may refuse to stop; the original error is already surfacing.
    }
    cleanup.forEach((fn) => fn())
  }
}
