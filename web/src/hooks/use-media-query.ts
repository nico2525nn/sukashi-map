import { useEffect, useState } from 'react'

export function useMediaQuery(query: string): boolean {
  const [matches, setMatches] = useState(() => window.matchMedia(query).matches)
  useEffect(() => {
    const mql = window.matchMedia(query)
    const onChange = () => setMatches(mql.matches)
    onChange()
    mql.addEventListener('change', onChange)
    return () => mql.removeEventListener('change', onChange)
  }, [query])
  return matches
}

export const useIsMobile = () => useMediaQuery('(max-width: 767px)')

/**
 * Where sheets open: a bottom sheet on phones, a side panel on wider screens,
 * and a narrow side panel on phones in landscape (too short for a bottom sheet).
 */
export type SheetLayout = 'bottom' | 'side' | 'side-compact'

export function useSheetLayout(): SheetLayout {
  const mobile = useIsMobile()
  const shortLandscape = useMediaQuery('(max-height: 520px) and (orientation: landscape)')
  const coarse = useMediaQuery('(pointer: coarse)')
  if (mobile && !shortLandscape) return 'bottom'
  return shortLandscape && coarse ? 'side-compact' : 'side'
}
