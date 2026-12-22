import { toast } from 'sonner'
import { reverseGeocode } from '@/lib/data'
import { failureReason } from '@/lib/errors'
import { formatLatLon } from '@/lib/geo'
import { idle } from '@/lib/idle'
import { isImageFile, mediaFromFile, thumbnail } from '@/lib/media'
import { videoTakenAt } from '@/lib/video-date'
import { useAppStore } from '@/store/app-store'
import { localDateTime, type Coord } from '@/types'

let latest = 0

interface Capture {
  coord: Coord | null
  takenAt: Date | null
}

const UNKNOWN: Capture = { coord: null, takenAt: null }

/** Capture place and time; empty when the file has none, null when reading them failed. */
async function readCapture(file: File): Promise<Capture | null> {
  try {
    if (!isImageFile(file)) return { coord: null, takenAt: await videoTakenAt(file) }
    const exifr = await import('exifr')
    const gps = await exifr.gps(file)
    const meta = (await exifr.parse(file, { pick: ['DateTimeOriginal'] })) as { DateTimeOriginal?: unknown } | undefined
    const taken = meta?.DateTimeOriginal
    return {
      coord: gps ? { lat: gps.latitude, lon: gps.longitude } : null,
      takenAt: taken instanceof Date && !Number.isNaN(taken.getTime()) ? taken : null,
    }
  } catch (err) {
    // Thrown for formats without EXIF support, such as GIF and BMP.
    if (err instanceof Error && err.message.includes('Unknown file format')) return UNKNOWN
    console.error(err)
    return null
  }
}

export function reportGeocodeFailure(err: unknown) {
  console.error(err)
  toast.info(`地名を取得できませんでした（${failureReason(err)}）。座標で表示します`)
}

/** What the in-app camera knows about a shot it has just taken. */
export interface Shot {
  takenAt: Date
  locate?: (() => Promise<Coord>) | undefined
}

/**
 * Opens a photo or video: date and location come from the file, else from the
 * camera's [shot]; an unknown date stays empty. The place label resolves in the background
 * and is dropped if the user has edited the info or opened other media meanwhile.
 */
export async function openMedia(file: File, shot?: Shot): Promise<void> {
  const token = ++latest
  const [asset, capture] = await Promise.all([mediaFromFile(file), readCapture(file)])
  if (token !== latest) {
    URL.revokeObjectURL(asset.url)
    return
  }
  const { coord, takenAt: recorded } = capture ?? UNKNOWN
  const takenAt = recorded ?? shot?.takenAt
  const { setMedia, info } = useAppStore.getState()
  if (!capture) toast.warning('撮影日時と位置情報を読み取れませんでした')
  else if (!takenAt && info.dateDisplay !== 'NONE') toast.info('撮影日時の記録がないため、日付は表示しません。透かし情報で設定できます')
  const revision = setMedia(asset, {
    photo: { ...info.photo, coord, name: coord ? formatLatLon(coord) : '' },
    ...(takenAt ? localDateTime(takenAt) : { date: '', time: '' }),
  })
  if (asset.type === 'image') {
    const { image } = asset
    image.decode().then(() => idle(() => thumbnail(image)), (err: unknown) => console.error(err))
  }
  // Location lookup and geocoding continue in the background; the media is already shown.
  if (coord) void labelPlace(coord, revision, token)
  else if (shot?.locate) void placeFromDevice(shot.locate, revision, token)
}

async function placeFromDevice(locate: () => Promise<Coord>, revision: number, token: number) {
  try {
    const coord = await locate()
    if (token !== latest) return
    const placed = useAppStore
      .getState()
      .updateInfoIf(revision, (i) => ({ ...i, photo: { ...i.photo, coord, name: formatLatLon(coord) } }))
    if (placed != null) await labelPlace(coord, placed, token)
  } catch (err) {
    console.error(err)
    if (token === latest) toast.info(`撮影地を設定できませんでした。${err instanceof Error ? err.message : ''}`)
  }
}

async function labelPlace(coord: Coord, revision: number, token: number) {
  try {
    const name = await reverseGeocode(coord)
    if (token === latest) useAppStore.getState().updateInfoIf(revision, (i) => ({ ...i, photo: { ...i.photo, name } }))
  } catch (err) {
    if (token === latest) reportGeocodeFailure(err)
  }
}

/** The device position; rejects with a message for the user. */
export function currentPosition(): Promise<Coord> {
  return new Promise((resolve, reject) => {
    if (!navigator.geolocation) {
      reject(new Error('このブラウザは位置情報に対応していません'))
      return
    }
    navigator.geolocation.getCurrentPosition(
      (pos) => resolve({ lat: pos.coords.latitude, lon: pos.coords.longitude }),
      (err) => reject(new Error(GEOLOCATION_ERRORS[err.code] ?? '現在地を取得できませんでした', { cause: err })),
      { timeout: 8000, maximumAge: 120_000 },
    )
  })
}

/** By GeolocationPositionError.code. */
const GEOLOCATION_ERRORS: Record<number, string> = {
  1: '位置情報の利用が許可されていません',
  2: '現在地を特定できませんでした',
  3: '現在地の取得がタイムアウトしました',
}
