package com.booknext.app.voice

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Downloads a large model file across proxy/origin retries.
 *
 * Some domestic GitHub proxies ignore the Range header and return 200 with the
 * full file. In that case we skip the already-saved prefix instead of deleting
 * the partial file and making the user's progress jump back to zero.
 */
internal class ResumableModelFileDownloader(
    private val client: OkHttpClient,
) {
    fun download(
        candidates: List<String>,
        expectedSize: Long,
        target: File,
        displayName: String,
        onProgress: (Long) -> Unit,
    ) {
        var lastError: Throwable? = null
        repeat(2) {
            for (url in candidates) {
                var existing = target.takeIf(File::isFile)?.length() ?: 0L
                if (existing == expectedSize) return
                if (existing > expectedSize) {
                    target.delete()
                    existing = 0L
                }
                try {
                    downloadFromUrl(url, target, existing, onProgress)
                    if (target.length() == expectedSize) return
                    if (target.length() > expectedSize) target.delete()
                    lastError = IOException("下载的 $displayName 文件不完整")
                } catch (e: IOException) {
                    lastError = e
                }
            }
        }
        throw IOException("网络连接失败或超时，请稍后重试", lastError)
    }

    private fun downloadFromUrl(
        url: String,
        target: File,
        existing: Long,
        onProgress: (Long) -> Unit,
    ) {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "BookNext-Reader")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .apply { if (existing > 0) header("Range", "bytes=$existing-") }
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("下载语音模型失败（HTTP ${response.code}）")
            }
            val body = response.body ?: throw IOException("下载语音模型失败：没有返回内容")
            Log.i(
                TAG,
                "host=${request.url.host} code=${response.code} existing=$existing " +
                    "contentRange=${response.header("Content-Range")}",
            )

            val append = existing > 0
            val skipBytes = if (append && response.code == 206) {
                val start = response.header("Content-Range")
                    ?.substringAfter("bytes ", "")
                    ?.substringBefore("-")
                    ?.toLongOrNull()
                if (start != existing) {
                    throw IOException("语音模型续传位置不正确")
                }
                0L
            } else if (append && response.code == 200) {
                existing
            } else {
                0L
            }

            body.byteStream().use { input ->
                if (skipBytes > 0) skipFully(input, skipBytes)
                val output = FileOutputStream(target, append).buffered()
                try {
                    var fileDone = if (append) existing else 0L
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        fileDone += read
                        onProgress(fileDone)
                    }
                } finally {
                    output.close()
                }
            }
        }
    }

    private companion object {
        const val TAG = "VoiceModelDownload"
    }
}

internal fun skipFully(input: InputStream, bytes: Long) {
    var remaining = bytes
    val buffer = ByteArray(64 * 1024)
    while (remaining > 0) {
        val read = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (read < 0) throw IOException("服务器返回的内容比已有下载进度短")
        remaining -= read
    }
}
