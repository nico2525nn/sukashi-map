import type { MediaAsset } from '@/types'

const VIDEO_EXT = /\.(mp4|mov|webm|m4v|avi|mkv)$/i
const IMAGE_EXT = /\.(jpe?g|png|webp|gif|heic|heif|avif|bmp)$/i
const MAX_PIXELS = 40_000_000

export const isVideoFile = (file: File) => file.type.startsWith('video/') || (!file.type && VIDEO_EXT.test(file.name))
export const isImageFile = (file: File) => file.type.startsWith('image/') || (!file.type && IMAGE_EXT.test(file.name))
export const isMediaFile = (file: File) => isVideoFile(file) || isImageFile(file) || VIDEO_EXT.test(file.name) || IMAGE_EXT.test(file.name)

/**
 * Loads [file]. Images are decoded exactly once; the element is shared by the
 * preview, the crop sheet and export. The object URL is revoked on failure and
 * owned by the caller on success.
 */
export async function mediaFromFile(file: File): Promise<MediaAsset> {
  const url = URL.createObjectURL(file)
  const name = file.name || (isVideoFile(file) ? 'movie.mp4' : 'photo.jpg')
  try {
    if (isVideoFile(file)) {
      const [width, height] = await videoSize(url)
      return { type: 'video', url, name, width, height, file }
    }
    // Dimensions are known once the header loads; full decoding continues asynchronously
    // (the preview <img> and later canvas draws share the browser's decoded copy).
    const image = new Image()
    image.decoding = 'async'
    await new Promise<void>((resolve, reject) => {
      image.onload = () => resolve()
      image.onerror = () => reject(new Error('画像を読み込めませんでした'))
      image.src = url
    })
    const [width, height] = [image.naturalWidth, image.naturalHeight]
    if (width * height > MAX_PIXELS) throw new Error('画像が大きすぎます（40MP以下にしてください）')
    return { type: 'image', url, name, width, height, file, image }
  } catch (err) {
    URL.revokeObjectURL(url)
    throw err
  }
}

const thumbnails = new WeakMap<HTMLImageElement, HTMLCanvasElement>()

/** A ≤1024 px copy of [image] for small previews; built once, on first use or in idle time. */
export function thumbnail(image: HTMLImageElement): HTMLCanvasElement {
  const cached = thumbnails.get(image)
  if (cached) return cached
  const shrink = Math.min(1, 1024 / Math.max(image.naturalWidth, image.naturalHeight))
  const canvas = document.createElement('canvas')
  canvas.width = Math.max(1, Math.round(image.naturalWidth * shrink))
  canvas.height = Math.max(1, Math.round(image.naturalHeight * shrink))
  canvas.getContext('2d')?.drawImage(image, 0, 0, canvas.width, canvas.height)
  thumbnails.set(image, canvas)
  return canvas
}

function videoSize(url: string): Promise<[number, number]> {
  return new Promise((resolve, reject) => {
    const video = document.createElement('video')
    video.preload = 'metadata'
    video.onloadedmetadata = () => {
      // An undecodable video track (e.g. HEVC in some browsers) still loads its audio, with a 0×0 picture.
      if (video.videoWidth && video.videoHeight) resolve([video.videoWidth, video.videoHeight])
      else reject(new Error('動画の映像を読み取れませんでした（未対応の形式の可能性があります）'))
    }
    video.onerror = () => reject(new Error('動画を読み込めませんでした'))
    video.src = url
  })
}

/** iOS only reliably plays and draws video elements attached to the document. */
export function hiddenVideo(url: string): HTMLVideoElement {
  const video = Object.assign(document.createElement('video'), { src: url, muted: true, playsInline: true, preload: 'auto' })
  video.setAttribute('aria-hidden', 'true')
  video.style.cssText = 'position:fixed;left:-10000px;width:1px;height:1px;opacity:0'
  document.body.appendChild(video)
  return video
}

export function disposeVideo(video: HTMLVideoElement) {
  video.pause()
  video.removeAttribute('src')
  video.load()
  video.remove()
}
