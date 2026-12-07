import type { MediaAsset } from '@/types'

const VIDEO_EXT = /\.(mp4|mov|webm|m4v|avi|mkv)$/i
const IMAGE_EXT = /\.(jpe?g|png|webp|gif|heic|heif|avif|bmp)$/i
const MAX_PIXELS = 40_000_000

export const isVideoFile = (file: File) => file.type.startsWith('video/') || (!file.type && VIDEO_EXT.test(file.name))
export const isImageFile = (file: File) => file.type.startsWith('image/') || (!file.type && IMAGE_EXT.test(file.name))
export const isMediaFile = (file: File) => isVideoFile(file) || isImageFile(file) || VIDEO_EXT.test(file.name) || IMAGE_EXT.test(file.name)

/** Loads dimensions; the object URL is revoked on failure and owned by the caller on success. */
export async function mediaFromFile(file: File): Promise<MediaAsset> {
  const url = URL.createObjectURL(file)
  const type = isVideoFile(file) ? 'video' : 'image'
  try {
    const [width, height] = type === 'video' ? await videoSize(url) : await imageSize(url)
    if (width * height > MAX_PIXELS) throw new Error('画像が大きすぎます（40MP以下にしてください）')
    return { url, name: file.name || (type === 'video' ? 'movie.mp4' : 'photo.jpg'), type, width, height, file }
  } catch (err) {
    URL.revokeObjectURL(url)
    throw err
  }
}

async function imageSize(url: string): Promise<[number, number]> {
  const img = new Image()
  img.src = url
  await img.decode().catch(() => {
    throw new Error('画像を読み込めませんでした')
  })
  return [img.naturalWidth, img.naturalHeight]
}

function videoSize(url: string): Promise<[number, number]> {
  return new Promise((resolve, reject) => {
    const video = document.createElement('video')
    video.preload = 'metadata'
    video.onloadedmetadata = () => resolve([video.videoWidth, video.videoHeight])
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
