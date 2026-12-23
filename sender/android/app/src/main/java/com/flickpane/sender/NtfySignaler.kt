package com.flickpane.sender

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Publishes the validated Catbox URL to ntfy.sh as a plain-text body with X-Cache: no.
 * Retries up to three attempts total on network errors, 408, 429, and 5xx with 1 s / 2 s backoff
 * (or Retry-After, capped at 5 s). Other 4xx responses fail immediately.
 */
class NtfySignaler(private val client: OkHttpClient) {

    sealed interface SignalResult {
        object Success : SignalResult
        data class Failure(val message: String) : SignalResult
    }

    fun signal(room: String, url: String): SignalResult {
        if (!FlickPaneConfig.isValidRoom(room)) {
            return SignalResult.Failure("The saved room code is not valid.")
        }
        val request = try {
            Request.Builder()
                .url(FlickPaneConfig.publishUrl(room))
                .header(FlickPaneConfig.NTFY_CACHE_CONTROL_HEADER, FlickPaneConfig.NTFY_CACHE_CONTROL_VALUE)
                .post(url.toRequestBody(TEXT_PLAIN))
                .build()
        } catch (e: Exception) {
            return SignalResult.Failure("The link could not be prepared for signaling.")
        }

        var lastProblem = "ntfy.sh did not confirm the signal."
        var attempt = 1
        while (attempt <= FlickPaneConfig.SIGNAL_MAX_ATTEMPTS) {
            try {
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) return SignalResult.Success
                    val code = response.code
                    if (!isRetryable(code)) {
                        return SignalResult.Failure("ntfy.sh answered HTTP $code.")
                    }
                    lastProblem = "ntfy.sh answered HTTP $code."
                    if (attempt < FlickPaneConfig.SIGNAL_MAX_ATTEMPTS) {
                        val waitMs = if (code == 429) {
                            retryAfterMs(response.header("Retry-After"), backoffMs(attempt))
                        } else {
                            backoffMs(attempt)
                        }
                        if (!sleepBeforeRetry(waitMs)) {
                            return SignalResult.Failure("$lastProblem The retry was interrupted.")
                        }
                    }
                }
            } catch (e: IOException) {
                lastProblem = if (e is SocketTimeoutException) {
                    "ntfy.sh timed out."
                } else {
                    "ntfy.sh could not be reached."
                }
                if (attempt < FlickPaneConfig.SIGNAL_MAX_ATTEMPTS) {
                    if (!sleepBeforeRetry(backoffMs(attempt))) {
                        return SignalResult.Failure("$lastProblem The retry was interrupted.")
                    }
                }
            } catch (e: Exception) {
                return SignalResult.Failure("The PC signal failed unexpectedly.")
            }
            attempt += 1
        }
        return SignalResult.Failure(lastProblem)
    }

    private fun isRetryable(code: Int): Boolean =
        code == 408 || code == 429 || code in 500..599

    private fun backoffMs(failedAttempt: Int): Long {
        val index = (failedAttempt - 1).coerceIn(0, FlickPaneConfig.SIGNAL_BACKOFF_MS.lastIndex)
        return FlickPaneConfig.SIGNAL_BACKOFF_MS[index]
    }

    private fun retryAfterMs(header: String?, fallback: Long): Long {
        val seconds = header?.trim()?.toLongOrNull() ?: return fallback
        return (seconds * 1000L).coerceIn(0L, FlickPaneConfig.SIGNAL_RETRY_AFTER_CAP_MS)
    }

    /** Returns true when the sleep completed, false when the uploader thread was interrupted. */
    private fun sleepBeforeRetry(millis: Long): Boolean {
        return try {
            Thread.sleep(millis)
            true
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
    }

    private companion object {
        val TEXT_PLAIN = "text/plain; charset=utf-8".toMediaType()
    }
}
