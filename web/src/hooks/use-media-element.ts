import { useEffect, useState } from 'react'
import { disposeVideo, hiddenVideo } from '@/lib/media'
import type { MediaAsset } from '@/types'

export type MediaElement = HTMLImageElement | HTMLVideoElement

export const mediaSize = (el: MediaElement): [number, number] =>
  el instanceof HTMLVideoElement ? [el.videoWidth, el.videoHeight] : [el.naturalWidth, el.naturalHeight]

/** Drawable for [media]: the decoded image, or a playing, looping <video> (null while loading). */
export function useMediaElement(media: MediaAsset): { element: MediaElement | null; error: string | null } {
  const [video, setVideo] = useState<HTMLVideoElement | null>(null)
  const [error, setError] = useState<string | null>(null)
  const url = media.type === 'video' ? media.url : null

  useEffect(() => {
    setVideo(null)
    setError(null)
    if (!url) return
    const el = hiddenVideo(url)
    el.loop = true
    el.onerror = () => setError('動画を読み込めませんでした')
    el.addEventListener(
      'loadeddata',
      () => {
        setVideo(el)
        // Autoplay may be refused; the first frame shows and the play button still works.
        el.play().catch(() => undefined)
      },
      { once: true },
    )
    return () => disposeVideo(el)
  }, [url])

  return { element: media.type === 'image' ? media.image : video, error }
}
