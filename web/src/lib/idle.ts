/** Runs [fn] when idle with a remaining-time budget; Safari lacks requestIdleCallback, so it gets short timer slices. */
export function idle(fn: (remaining: () => number) => void) {
  if ('requestIdleCallback' in window) {
    requestIdleCallback((deadline) => fn(() => deadline.timeRemaining()))
    return
  }
  setTimeout(() => {
    const end = performance.now() + 8
    fn(() => end - performance.now())
  }, 16)
}
