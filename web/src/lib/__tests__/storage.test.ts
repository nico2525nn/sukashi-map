import { afterEach, describe, expect, it, vi } from 'vitest'

afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  vi.resetModules()
})

describe('persisted state', () => {
  it('keeps a copy of stored state it cannot read instead of overwriting it', async () => {
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
    const items = new Map([['sukashi-map-web', '{"state":{"presets":[']])
    const localStorage = {
      getItem: (key: string) => items.get(key) ?? null,
      setItem: (key: string, value: string) => void items.set(key, value),
      removeItem: (key: string) => void items.delete(key),
    }
    vi.stubGlobal('localStorage', localStorage)
    vi.stubGlobal('window', { localStorage })
    const { useAppStore } = await import('@/store/app-store')
    useAppStore.getState().updateSettings({ themeMode: 'DARK' })
    expect(items.get('sukashi-map-web')).toContain('DARK')
    expect(items.get('sukashi-map-web-unreadable')).toBe('{"state":{"presets":[')
  })
})
