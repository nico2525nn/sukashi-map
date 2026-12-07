import { useEffect, useState } from 'react'
import { disposeVideo, hiddenVideo } from '@/lib/media'
import type { MediaAsset } from '@/types'

export type MediaElement = HTMLImageElement | HTMLVideoElement

/** Decoded <img> or playing, looping <video> for [media]; null while loading. */
export function useMediaElement(media: MediaAsset): { element: MediaElement | null; error: string | null } {
  const [element, setElement] = useState<MediaElement | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    setElement(null)
    setError(null)
    if (media.type === 'image') {
      const img = new Image()
      img.src = media.url
      let live = true
      img.decode().then(
        () => live && setElement(img),
        () => live && setError('画像を読み込めませんでした'),
      )
      return () => {
        live = false
      }
    }
    const video = hiddenVideo(media.url)
    video.loop = true
    video.onerror = () => setError('動画を読み込めませんでした')
    video.addEventListener(
      'loadeddata',
      () => {
        setElement(video)
        void video.play().catch(() => undefined)
      },
      { once: true },
    )
    return () => disposeVideo(video)
  }, [media])

  return { element, error }
}
