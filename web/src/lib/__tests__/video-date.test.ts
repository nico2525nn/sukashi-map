import { describe, expect, it } from 'vitest'
import { videoTakenAt } from '@/lib/video-date'

const bytes = (...values: number[]) => new Uint8Array(values)
const u32 = (n: number) => bytes(n >>> 24, (n >>> 16) & 255, (n >>> 8) & 255, n & 255)

function box(type: string, ...parts: Uint8Array[]): Uint8Array {
  const body = parts.flatMap((p) => [...p])
  return bytes(...u32(body.length + 8), ...[...type].map((c) => c.charCodeAt(0)), ...body)
}

const taken = Date.UTC(2026, 2, 4, 5, 6, 7)
const seconds = taken / 1000 + 2_082_844_800
const mvhd = (creation: number) => box('mvhd', u32(0), u32(creation), u32(0))
const file = (...parts: Uint8Array[]) => new Blob(parts.map((p) => p.slice().buffer))

describe('videoTakenAt', () => {
  it('finds the creation time behind the media data', async () => {
    const video = file(box('ftyp', u32(0)), box('mdat', new Uint8Array(500)), box('moov', box('free'), mvhd(seconds)))
    expect((await videoTakenAt(video))?.getTime()).toBe(taken)
  })

  it('reads 64-bit times', async () => {
    const wide = box('mvhd', u32(1 << 24), u32(Math.floor(seconds / 2 ** 32)), u32(seconds % 2 ** 32))
    expect((await videoTakenAt(file(box('ftyp'), box('moov', wide))))?.getTime()).toBe(taken)
  })

  it('reports an unset field, other containers and truncated files as unknown', async () => {
    expect(await videoTakenAt(file(box('ftyp'), box('moov', mvhd(0))))).toBeNull()
    expect(await videoTakenAt(file(bytes(0x1a, 0x45, 0xdf, 0xa3, 1, 2, 3, 4, 5, 6, 7, 8)))).toBeNull()
    expect(await videoTakenAt(file(box('ftyp'), u32(900)))).toBeNull()
  })
})
