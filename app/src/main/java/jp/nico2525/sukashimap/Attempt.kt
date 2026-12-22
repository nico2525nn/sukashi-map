package jp.nico2525.sukashimap

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONException
import java.io.IOException
import java.net.SocketTimeoutException

/** [runCatching] that logs every failure and never swallows coroutine cancellation (timeouts do count as failures). */
inline fun <T> attempt(what: String, block: () -> T): Result<T> = runCatching(block).onFailure {
    if (it is CancellationException && it !is TimeoutCancellationException) throw it
    Log.w("SukashiMap", what, it)
}

class HttpException(val status: Int) : IOException("HTTP $status")

/** Why a lookup failed, in words for the user. */
fun failureReason(error: Throwable): String = when (error) {
    is HttpException -> if (error.status == 429) "アクセスが集中しています" else "サーバーエラー ${error.status}"
    is SocketTimeoutException, is TimeoutCancellationException -> "タイムアウト"
    is JSONException -> "応答の形式が不正です"
    is IOException -> "通信エラー"
    else -> "不明なエラー"
}
