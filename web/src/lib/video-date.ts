/** Seconds between the MP4 epoch (1904-01-01 UTC) and the Unix epoch. */
const MP4_EPOCH = 2_082_844_800
const YEAR_1990 = Date.UTC(1990, 0)

interface Box {
  type: string
  /** Where the payload starts and the box ends, as offsets into the file. */
  start: number
  end: number
}

async function readBox(file: Blob, at: number): Promise<Box | null> {
  const head = new DataView(await file.slice(at, at + 16).arrayBuffer())
  if (head.byteLength < 8) return null
  const type = String.fromCharCode(head.getUint8(4), head.getUint8(5), head.getUint8(6), head.getUint8(7))
  const size = head.getUint32(0)
  if (size === 0) return { type, start: at + 8, end: file.size }
  if (size > 1) return size < 8 ? null : { type, start: at + 8, end: at + size }
  if (head.byteLength < 16) return null
  const large = Number(head.getBigUint64(8))
  return large < 16 ? null : { type, start: at + 16, end: at + large }
}

async function findBox(file: Blob, type: string, from: number, to: number): Promise<Box | null> {
  for (let at = from; at < to; ) {
    const box = await readBox(file, at)
    if (!box || box.type === type) return box
    at = box.end
  }
  return null
}

/**
 * The recording time stored in an MP4 / MOV file, reading only box headers.
 * Null for other containers and for files that leave the field unset (the 1904 epoch).
 */
export async function videoTakenAt(file: Blob): Promise<Date | null> {
  const first = await readBox(file, 0)
  if (!first || !['ftyp', 'moov', 'wide', 'mdat', 'free', 'skip'].includes(first.type)) return null
  const moov = await findBox(file, 'moov', 0, file.size)
  const mvhd = moov && (await findBox(file, 'mvhd', moov.start, moov.end))
  if (!mvhd) return null
  const body = new DataView(await file.slice(mvhd.start, mvhd.start + 12).arrayBuffer())
  if (body.byteLength < 12) return null
  const seconds = body.getUint8(0) === 1 ? Number(body.getBigUint64(4)) : body.getUint32(4)
  const ms = (seconds - MP4_EPOCH) * 1000
  return ms >= YEAR_1990 ? new Date(ms) : null
}
