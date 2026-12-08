import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type PointerEvent } from 'react'
import { Pause, Play, Volume2, VolumeX } from 'lucide-react'
import { Button } from '@/components/ui/button'
import type { MediaElement } from '@/hooks/use-media-element'
import { computeCropRect, drawFramedSource } from '@/lib/export'
import type { MapDatasets } from '@/lib/map-data'
import { createMapLayer, hitTest, renderOverlay, type OverlayLayout, type Rect, type Target } from '@/lib/renderer'
import { cn } from '@/lib/utils'
import { useAppStore } from '@/store/app-store'
import { withPlacement, type Coord2, type CropFrameSettings, type OverlayStyle } from '@/types'

interface PreviewStageProps {
  element: MediaElement | null
  aspect: number
  datasets: MapDatasets
  renderKey: number
  className: string
}

type Drag =
  | { kind: 'move'; target: Target; origin: Coord2; center: Coord2 }
  | { kind: 'resize'; target: Target; center: Coord2; distance: number }
  | { kind: 'pinch'; distance: number; midpoint: Coord2 }

const SCALE_RANGE = [0.5, 2.5] as const
const clamp = (v: number, [min, max]: readonly [number, number]) => Math.min(max, Math.max(min, v))
const distance = (a: Coord2, b: Coord2) => Math.hypot(a.x - b.x, a.y - b.y)
const centerOf = (r: Rect): Coord2 => ({ x: r.x + r.width / 2, y: r.y + r.height / 2 })
const MAP_IDLE_MS = 160

function toggleMuted(video: HTMLVideoElement): boolean {
  video.muted = !video.muted
  return video.muted
}

function drawSelection(ctx: CanvasRenderingContext2D, box: Rect, dpr: number) {
  const pad = 6 * dpr
  ctx.save()
  ctx.strokeStyle = 'rgba(255,255,255,0.9)'
  ctx.lineWidth = 2 * dpr
  ctx.setLineDash([8 * dpr, 6 * dpr])
  ctx.beginPath()
  ctx.roundRect(box.x - pad, box.y - pad, box.width + pad * 2, box.height + pad * 2, 10 * dpr)
  ctx.stroke()
  for (const [r, color] of [[8, '#6b7cff'], [3.5, '#ffffff']] as const) {
    ctx.fillStyle = color
    ctx.beginPath()
    ctx.arc(box.x + box.width, box.y, r * dpr, 0, Math.PI * 2)
    ctx.fill()
  }
  ctx.restore()
}

export function PreviewStage({ element, aspect, datasets, renderKey, className }: PreviewStageProps) {
  const info = useAppStore((s) => s.info)
  const style = useAppStore((s) => s.style)
  const crop = useAppStore((s) => s.crop)
  const updateStyle = useAppStore((s) => s.updateStyle)
  const slotRef = useRef<HTMLDivElement>(null)
  const bgRef = useRef<HTMLCanvasElement>(null)
  const overlayRef = useRef<HTMLCanvasElement>(null)
  const layoutRef = useRef<OverlayLayout | null>(null)
  const mapLayer = useRef(createMapLayer())
  const dragRef = useRef<{ drag: Drag; base: OverlayStyle; pointers: Map<number, Coord2> } | null>(null)
  const [slot, setSlot] = useState<{ w: number; h: number } | null>(null)
  const [active, setActive] = useState<Target | null>(null)
  const [dragStyle, setDragStyle] = useState<OverlayStyle | null>(null)
  const [playing, setPlaying] = useState(true)
  const [muted, setMuted] = useState(true)
  const [idleTick, setIdleTick] = useState(0)
  const lastChange = useRef(-Infinity)
  const effective = dragStyle ?? style
  const video = element instanceof HTMLVideoElement ? element : null

  const stageW = slot ? Math.max(1, Math.min(slot.w, slot.h * aspect)) : 1
  const stageH = Math.max(1, stageW / aspect)
  const dpr = Math.max(1, Math.min(2, window.devicePixelRatio || 1, Math.sqrt(12_000_000 / (stageW * stageH))))
  const canvasW = Math.max(1, Math.round(stageW * dpr))
  const canvasH = Math.max(1, Math.round(stageH * dpr))

  useLayoutEffect(() => {
    const el = slotRef.current
    if (!el) return
    // Measure synchronously so the first paint already has the real size;
    // the observer only tracks later resizes.
    const measure = () => {
      const r = el.getBoundingClientRect()
      const next = { w: Math.max(1, r.width), h: Math.max(1, r.height) }
      setSlot((prev) => (prev?.w === next.w && prev.h === next.h ? prev : next))
    }
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(el)
    return () => observer.disconnect()
  }, [])

  useEffect(() => {
    if (!video) return
    const sync = () => setPlaying(!video.paused && !video.ended)
    for (const name of ['play', 'pause', 'ended'] as const) video.addEventListener(name, sync)
    return () => {
      for (const name of ['play', 'pause', 'ended'] as const) video.removeEventListener(name, sync)
    }
  }, [video])

  // Video frames are copied into a canvas; photos are a CSS-cropped <img> (see FramedImage),
  // which the browser decodes and rasterizes off the main thread.
  useEffect(() => {
    const canvas = bgRef.current
    const ctx = canvas?.getContext('2d')
    if (!canvas || !ctx || !video || !slot) return
    canvas.width = canvasW
    canvas.height = canvasH
    const draw = () => drawFramedSource(ctx, video, video.videoWidth, video.videoHeight, crop)
    draw()
    let raf = 0
    const loop = () => {
      if (!video.paused) draw()
      raf = requestAnimationFrame(loop)
    }
    loop()
    return () => cancelAnimationFrame(raf)
  }, [video, canvasW, canvasH, crop, slot])

  // While the style is dragged or slid, or the stage resizes (a sheet opening), the map
  // renders at reduced resolution; once it settles, at full. The first render is settled.
  const mounted = useRef(false)
  useLayoutEffect(() => {
    if (!mounted.current) {
      // The first measured render is already settled.
      mounted.current = canvasW > 1
      return
    }
    lastChange.current = performance.now()
    const timer = window.setTimeout(() => setIdleTick((v) => v + 1), MAP_IDLE_MS)
    return () => window.clearTimeout(timer)
  }, [effective, canvasW, canvasH])

  useLayoutEffect(() => {
    const canvas = overlayRef.current
    const ctx = canvas?.getContext('2d')
    if (!canvas || !ctx || !slot) return
    canvas.width = canvasW
    canvas.height = canvasH
    const longest = Math.max(canvasW, canvasH)
    const settled = performance.now() - lastChange.current >= MAP_IDLE_MS
    const rasterScale = Math.min(1, (settled ? 1200 : 650) / longest)
    const layout = renderOverlay(ctx, { width: canvasW, height: canvasH, info, style: effective, datasets }, mapLayer.current, rasterScale)
    layoutRef.current = layout
    const box = active ? layout[active] : null
    if (box) drawSelection(ctx, box, dpr)
  }, [canvasW, canvasH, info, effective, datasets, active, dpr, renderKey, idleTick, slot])

  const toCanvas = (e: { clientX: number; clientY: number }): Coord2 => {
    const rect = overlayRef.current?.getBoundingClientRect()
    if (!rect) return { x: 0, y: 0 }
    return { x: ((e.clientX - rect.left) / rect.width) * canvasW, y: ((e.clientY - rect.top) / rect.height) * canvasH }
  }

  /** Free centre of a target, falling back to where its corner placement put it. */
  const freeCenter = (s: OverlayStyle, target: Target): Coord2 | null => {
    const box = layoutRef.current?.[target]
    if (s[target].free) return s[target].free
    return box ? { x: centerOf(box).x / canvasW, y: centerOf(box).y / canvasH } : null
  }

  function onPointerDown(e: PointerEvent<HTMLCanvasElement>) {
    e.currentTarget.setPointerCapture(e.pointerId)
    const point = { x: e.clientX, y: e.clientY }
    const current = dragRef.current
    if (current) {
      current.pointers.set(e.pointerId, point)
      const [a, b] = [...current.pointers.values()]
      if (a && b) {
        current.drag = { kind: 'pinch', distance: distance(a, b), midpoint: { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 } }
        current.base = dragStyle ?? style
        setActive('map')
      }
      return
    }
    const layout = layoutRef.current
    if (!layout) return
    const p = toCanvas(e)
    const handle = (['text', 'map'] as const).find((t) => {
      const box = layout[t]
      return box && distance(p, { x: box.x + box.width, y: box.y }) <= 28 * dpr
    })
    const handleBox = handle ? layout[handle] : null
    const target = handle ?? hitTest(layout, p.x, p.y)
    if (!target) {
      setActive(null)
      return
    }
    const center = freeCenter(style, target)
    const drag: Drag | null =
      handle && handleBox
        ? { kind: 'resize', target: handle, center: centerOf(handleBox), distance: Math.max(20 * dpr, distance(p, centerOf(handleBox))) }
        : center && { kind: 'move', target, origin: point, center }
    if (!drag) return
    dragRef.current = { drag, base: style, pointers: new Map([[e.pointerId, point]]) }
    setActive(target)
    setDragStyle(style)
  }

  function onPointerMove(e: PointerEvent<HTMLCanvasElement>) {
    const state = dragRef.current
    if (!state || !state.pointers.has(e.pointerId)) return
    state.pointers.set(e.pointerId, { x: e.clientX, y: e.clientY })
    const { drag, base } = state
    switch (drag.kind) {
      case 'move': {
        const rect = e.currentTarget.getBoundingClientRect()
        const free = {
          x: clamp(drag.center.x + (e.clientX - drag.origin.x) / rect.width, [0.06, 0.94]),
          y: clamp(drag.center.y + (e.clientY - drag.origin.y) / rect.height, [0.06, 0.94]),
        }
        setDragStyle(withPlacement(base, drag.target, { free }))
        return
      }
      case 'resize': {
        const ratio = Math.max(1, distance(toCanvas(e), drag.center)) / drag.distance
        setDragStyle(withPlacement(base, drag.target, { scale: clamp(base[drag.target].scale * ratio, SCALE_RANGE) }))
        return
      }
      case 'pinch': {
        const [a, b] = [...state.pointers.values()]
        const box = layoutRef.current?.map
        if (!a || !b || !box) return
        const mid = { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 }
        setDragStyle({
          ...base,
          zoom: clamp(base.zoom * (distance(a, b) / Math.max(1, drag.distance)), [0.5, 5]),
          pan: {
            x: clamp(base.pan.x + ((mid.x - drag.midpoint.x) * dpr) / box.width, [-1.5, 1.5]),
            y: clamp(base.pan.y - ((mid.y - drag.midpoint.y) * dpr) / box.height, [-1.5, 1.5]),
          },
        })
        return
      }
    }
  }

  function endDrag(e: PointerEvent<HTMLCanvasElement>) {
    const state = dragRef.current
    if (!state) return
    state.pointers.delete(e.pointerId)
    if (state.pointers.size) return
    if (dragStyle) updateStyle(dragStyle)
    dragRef.current = null
    setDragStyle(null)
    setActive(null)
  }

  useEffect(() => {
    const canvas = overlayRef.current
    if (!canvas) return
    const onWheel = (event: WheelEvent) => {
      const box = layoutRef.current?.map
      const p = toCanvas(event)
      if (!box || p.x < box.x || p.x > box.x + box.width || p.y < box.y || p.y > box.y + box.height) return
      event.preventDefault()
      const { zoom } = useAppStore.getState().style
      updateStyle({ zoom: clamp(zoom * Math.exp(-event.deltaY * 0.0015), [0.5, 5]) })
    }
    canvas.addEventListener('wheel', onWheel, { passive: false })
    return () => canvas.removeEventListener('wheel', onWheel)
  })

  function onKeyDown(e: KeyboardEvent<HTMLCanvasElement>) {
    const target = active ?? 'text'
    const step = e.shiftKey ? 0.02 : 0.006
    const moves: Partial<Record<string, Coord2>> = {
      ArrowLeft: { x: -step, y: 0 },
      ArrowRight: { x: step, y: 0 },
      ArrowUp: { x: 0, y: -step },
      ArrowDown: { x: 0, y: step },
    }
    const resize: Partial<Record<string, number>> = { '+': 0.05, '=': 0.05, '-': -0.05 }
    const move = moves[e.key]
    const grow = resize[e.key]
    const center = freeCenter(style, target)
    if (move && center) {
      const free = { x: clamp(center.x + move.x, [0.06, 0.94]), y: clamp(center.y + move.y, [0.06, 0.94]) }
      updateStyle(withPlacement(style, target, { free }))
    } else if (grow) {
      updateStyle(withPlacement(style, target, { scale: clamp(style[target].scale + grow, SCALE_RANGE) }))
    } else {
      return
    }
    e.preventDefault()
  }

  return (
    <div ref={slotRef} data-testid="stage-slot" className={cn('absolute inset-4 flex items-center justify-center sm:inset-6', className)}>
      <div
        className="checkerboard relative overflow-hidden rounded-[2rem] bg-muted shadow-2xl ring-1 shadow-primary/10 ring-border/70 select-none"
        style={{ width: stageW, height: stageH }}
      >
        {element instanceof HTMLImageElement ? (
          <FramedImage image={element} crop={crop} width={stageW} height={stageH} />
        ) : (
          <canvas ref={bgRef} className="absolute inset-0 size-full" aria-hidden />
        )}
        <canvas
          ref={overlayRef}
          className="absolute inset-0 size-full touch-none focus-visible:ring-2 focus-visible:ring-primary/70 focus-visible:ring-offset-2 focus-visible:ring-offset-background focus-visible:outline-none"
          onPointerDown={onPointerDown}
          onPointerMove={onPointerMove}
          onPointerUp={endDrag}
          onPointerCancel={endDrag}
          aria-label="透かしプレビュー。ドラッグでテキストと地図を移動できます。矢印キーで移動、+/-で拡大縮小できます。"
          tabIndex={0}
          onFocus={() => setActive((current) => current ?? 'text')}
          onKeyDown={onKeyDown}
        />
        {video && (
          <div className="absolute top-3 right-3 z-20 flex gap-2">
            <Button
              variant="secondary"
              size="icon"
              className="rounded-full bg-background/80 backdrop-blur"
              onClick={() => (video.paused ? void video.play().catch(() => setPlaying(false)) : video.pause())}
              aria-label={playing ? '一時停止' : '再生'}
            >
              {playing ? <Pause className="size-4" /> : <Play className="size-4" />}
            </Button>
            <Button
              variant="secondary"
              size="icon"
              className="rounded-full bg-background/80 backdrop-blur"
              onClick={() => setMuted(toggleMuted(video))}
              aria-label={muted ? 'ミュート解除' : 'ミュート'}
            >
              {muted ? <VolumeX className="size-4" /> : <Volume2 className="size-4" />}
            </Button>
          </div>
        )}
        {!element && (
          <div className="absolute inset-0 flex items-center justify-center bg-muted/60 text-sm text-muted-foreground">メディアを読み込み中…</div>
        )}
      </div>
    </div>
  )
}

/** The cropped photo inside its optional frame, positioned with CSS instead of canvas draws. */
function FramedImage({ image, crop, width, height }: { image: HTMLImageElement; crop: CropFrameSettings; width: number; height: number }) {
  const rect = computeCropRect(image.naturalWidth, image.naturalHeight, crop)
  const margin = Math.min(0.49, Math.max(0, crop.frameMarginRatio))
  const inset = margin > 0.001 ? margin : 0
  const innerW = width * (1 - inset)
  const innerH = height * (1 - inset)
  const scaleX = innerW / rect.width
  const scaleY = innerH / rect.height
  return (
    <div className="absolute inset-0" style={{ background: inset ? crop.frameColor : undefined }} aria-hidden>
      <div className="absolute overflow-hidden" style={{ left: (width - innerW) / 2, top: (height - innerH) / 2, width: innerW, height: innerH }}>
        <img
          src={image.src}
          alt=""
          draggable={false}
          className="absolute max-w-none"
          style={{ left: -rect.x * scaleX, top: -rect.y * scaleY, width: image.naturalWidth * scaleX, height: image.naturalHeight * scaleY }}
        />
      </div>
    </div>
  )
}
