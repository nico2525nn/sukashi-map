import { reverseGeocode } from '@/lib/data'
import { formatLatLon } from '@/lib/geo'
import { idle } from '@/lib/idle'
import { isImageFile, mediaFromFile, thumbnail } from '@/lib/media'
import { useAppStore } from '@/store/app-store'
import { localDateTime, type Coord } from '@/types'

let latest = 0

async function readExif(file: File): Promise<{ coord: Coord | null; takenAt: Date | null }> {
  if (!isImageFile(file)) return { coord: null, takenAt: null }
  const exifr = await import('exifr')
  const gps = await exifr.gps(file).catch(() => null)
  const meta = (await exifr.parse(file, { pick: ['DateTimeOriginal'] }).catch(() => null)) as { DateTimeOriginal?: unknown } | null
  const taken = meta?.DateTimeOriginal
  return {
    coord: gps ? { lat: gps.latitude, lon: gps.longitude } : null,
    takenAt: taken instanceof Date && !Number.isNaN(taken.getTime()) ? taken : null,
  }
}

/**
 * Opens a photo or video: date and location come from EXIF, else from [locate]
 * (the camera's geolocation). The place label resolves in the background and is
 * dropped if the user has edited the info or opened other media meanwhile.
 */
export async function openMedia(file: File, locate?: () => Promise<Coord | null>): Promise<void> {
  const token = ++latest
  const [asset, exif] = await Promise.all([mediaFromFile(file), readExif(file)])
  if (token !== latest) {
    URL.revokeObjectURL(asset.url)
    return
  }
  const { setMedia, info } = useAppStore.getState()
  const coord = exif.coord
  const revision = setMedia(asset, {
    photo: { ...info.photo, coord, name: coord ? formatLatLon(coord) : '' },
    ...localDateTime(exif.takenAt ?? new Date()),
  })
  if (asset.type === 'image') {
    const { image } = asset
    image.decode().then(() => idle(() => thumbnail(image)), () => undefined)
  }
  // Location lookup and geocoding continue in the background; the media is already shown.
  void (async () => {
    const located = coord ?? (await locate?.().catch(() => null)) ?? null
    if (!located || token !== latest) return
    const { updateInfoIf } = useAppStore.getState()
    const placed = coord
      ? revision
      : updateInfoIf(revision, (i) => ({ ...i, photo: { ...i.photo, coord: located, name: formatLatLon(located) } }))
    if (placed == null) return
    const label = await reverseGeocode(located)
    if (token === latest) updateInfoIf(placed, (i) => ({ ...i, photo: { ...i.photo, name: label } }))
  })()
}

export function currentPosition(): Promise<Coord | null> {
  return new Promise((resolve) => {
    if (!navigator.geolocation) {
      resolve(null)
      return
    }
    navigator.geolocation.getCurrentPosition(
      (pos) => resolve({ lat: pos.coords.latitude, lon: pos.coords.longitude }),
      () => resolve(null),
      { timeout: 8000, maximumAge: 120_000 },
    )
  })
}
