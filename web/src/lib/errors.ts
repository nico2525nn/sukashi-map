export class HttpError extends Error {
  readonly status: number

  constructor(url: string, status: number) {
    super(`${url}: HTTP ${status}`)
    this.name = 'HttpError'
    this.status = status
  }
}

/** Why a request failed, in words for the user. The error itself still has to be logged. */
export function failureReason(err: unknown): string {
  if (err instanceof HttpError) return err.status === 429 ? 'アクセスが集中しています' : `サーバーエラー ${err.status}`
  if (err instanceof DOMException && err.name === 'TimeoutError') return 'タイムアウト'
  if (err instanceof SyntaxError) return '応答の形式が不正です'
  if (err instanceof TypeError) return '通信エラー' // what fetch() rejects with when offline or blocked
  return '不明なエラー'
}
