package com.flickpane.sender

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Anonymous Catbox upload. Catbox keeps uploaded files until they are removed, so every
 * screenshot becomes a public permanent link. One attempt only: a timed-out upload may already
 * have created a remote file, so retrying automatically could leave duplicates and slow the
 * bubble down.
 */
class CatboxClient(private val client: OkHttpClient) {

    sealed interface UploadResult {
        data class Success(val url: String) : UploadResult
        data class Failure(val message: String) : UploadResult
    }

    fun upload(jpegBytes: ByteArray, fileName: String): UploadResult {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("reqtype", "fileupload")
            .addFormDataPart(
                "fileToUpload",
                fileName,
                jpegBytes.toRequestBody("image/jpeg".toMediaType())
            )
            .build()

        val request = Request.Builder()
            .url(FlickPaneConfig.CATBOX_ENDPOINT)
            .post(body)
            .build()

        return try {
            client.newCall(request).execute().use { response ->
                val code = response.code
                if (code !in 200..299) {
                    val note = readLimited(response.body, ERROR_NOTE_CAP)
                    return UploadResult.Failure(httpErrorMessage(code, note))
                }
                val text = readLimited(response.body, MAX_RESPONSE_BYTES)
                    ?: return UploadResult.Failure(
                        "Catbox returned an oversized or unreadable response instead of a link. Nothing was sent to the PC."
                    )
                val url = FlickPaneConfig.validateCatboxResponse(text)
                    ?: return UploadResult.Failure(
                        "Catbox returned an unexpected response instead of a direct link. Nothing was sent to the PC."
                    )
                UploadResult.Success(url)
            }
        } catch (e: SocketTimeoutException) {
            UploadResult.Failure("Catbox took too long to answer. Check your connection and tap again.")
        } catch (e: UnknownHostException) {
            UploadResult.Failure("No connection to Catbox. Check your internet and tap again.")
        } catch (e: IOException) {
            UploadResult.Failure("The upload did not reach Catbox. Check your connection and tap again.")
        } catch (e: Exception) {
            UploadResult.Failure("The upload failed unexpectedly. Tap the bubble to try again.")
        }
    }

    /**
     * Reads the body when it fits in [maxBytes]; returns null when it is larger, unreadable, or
     * absent. Reading through Okio lets us enforce the cap before buffering the whole body.
     */
    private fun readLimited(body: ResponseBody?, maxBytes: Int): String? {
        if (body == null) return null
        return try {
            val source = body.source()
            source.request((maxBytes + 1).toLong())
            val buffer = source.buffer
            if (buffer.size > maxBytes.toLong()) return null
            buffer.readString(Charsets.UTF_8)
        } catch (e: IOException) {
            null
        }
    }

    private fun httpErrorMessage(code: Int, note: String?): String {
        return when (code) {
            412 -> "Catbox rejected the upload (HTTP 412: no file part received). Nothing was sent to the PC."
            413 -> "Catbox says the screenshot is too large (HTTP 413). Nothing was sent to the PC."
            403 -> "Catbox refused this network or client (HTTP 403). Switch networks or try again later."
            429 -> "Catbox is rate-limiting this connection (HTTP 429). Wait a moment and tap again."
            in 500..599 -> "Catbox is having trouble (HTTP $code). Wait a moment and tap again."
            else -> {
                val clean = note
                    ?.trim()
                    ?.replace(Regex("\\s+"), " ")
                    ?.take(60)
                    ?.takeIf { it.isNotEmpty() && !it.startsWith("<") }
                if (clean != null) {
                    "Catbox rejected the upload (HTTP $code: $clean). Nothing was sent to the PC."
                } else {
                    "Catbox rejected the upload (HTTP $code). Nothing was sent to the PC."
                }
            }
        }
    }

    private companion object {
        const val MAX_RESPONSE_BYTES = 2048
        const val ERROR_NOTE_CAP = 160
    }
}
