import { FONTS, type FontKey, type TransportInfo } from '@/types'

/** Japanese fonts ship as unicode-range subsets; only their @font-face CSS is lazy. */
const subsetCss: Partial<Record<FontKey, () => Promise<unknown>>> = {
  'kaisei-tokumin': () => import('../generated/font-faces-kaisei-tokumin.css'),
  'noto-sans-jp': () => import('../generated/font-faces-noto-sans-jp.css'),
  'noto-serif-jp': () => import('../generated/font-faces-noto-serif-jp.css'),
}

/** All text that may be drawn into the watermark, so the needed subsets load. */
export function overlayText(info: TransportInfo): string {
  const { flight, train, road, spot, photo } = info
  return [
    flight.airline, flight.number, flight.registration, flight.from.code, flight.from.name, flight.to.code, flight.to.name,
    train.line, train.name, train.vehicle, train.from.name, train.to.name,
    road.title, road.from.name, road.to.name,
    ...spot.lines, photo.name, info.date, info.time,
  ].join(' ')
}

export async function loadOverlayFont(font: FontKey, text: string): Promise<void> {
  await subsetCss[font]?.()
  await document.fonts.load(`700 40px ${FONTS[font].family}`, text)
}
