package com.booknext.app.voice

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Download-only catalog for the experimental models shown on the voice model
 * page. A model is marked Ready only after its files or archive were verified.
 */
@Singleton
class VoiceModelDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val client: OkHttpClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val base = File(context.filesDir, "local_voice_models")
    private val fileDownloader = ResumableModelFileDownloader(client)
    private val jobs = mutableMapOf<VoiceModelId, Job>()
    private val _states = MutableStateFlow(
        VoiceModelSpecs.all.associate { it.id to readyState(it) },
    )
    val states: StateFlow<Map<VoiceModelId, VoiceModelDownloadState>> = _states

    fun root(id: VoiceModelId): File = File(base, id.key)

    fun isReady(id: VoiceModelId): Boolean =
        VoiceModelSpecs.all.first { it.id == id }.let { readyState(it) is VoiceModelDownloadState.Ready }

    fun download(id: VoiceModelId) {
        if (isReady(id) || jobs[id]?.isActive == true) return
        val spec = VoiceModelSpecs.all.first { it.id == id }
        jobs[id] = scope.launch {
            try {
                val root = root(id).apply { mkdirs() }
                var completed = 0L
                update(id, VoiceModelDownloadState.Downloading(0, spec.totalBytes))
                for (file in spec.files) {
                    val target = File(root, file.path).apply { parentFile?.mkdirs() }
                    if (fileMatches(target, file)) {
                        completed += file.size
                        update(id, VoiceModelDownloadState.Downloading(completed, spec.totalBytes))
                        continue
                    }
                    val part = File(target.parentFile, target.name + ".part")
                    if (part.exists() && part.length() > file.size) part.delete()
                    completed = downloadFile(id, file, part, completed, spec.totalBytes)
                    if (!fileMatches(part, file)) {
                        part.delete()
                        error("下载的 ${file.path} 校验失败")
                    }
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) error("保存 ${file.path} 失败")
                    completed += file.size
                }
                spec.archivePath?.let { archiveName ->
                    val archive = File(root, archiveName)
                    root.listFiles()
                        ?.filter { it != archive && it.name != archiveName + ".part" }
                        ?.forEach { it.deleteRecursively() }
                    TarBz2Extractor.extract(archive, root)
                    archive.delete()
                }
                update(id, readyState(spec))
            } catch (e: Throwable) {
                update(id, VoiceModelDownloadState.Failed(friendlyMessage(e)))
            }
        }
    }

    fun delete(id: VoiceModelId) {
        jobs.remove(id)?.cancel()
        root(id).deleteRecursively()
        update(id, VoiceModelDownloadState.NotDownloaded)
    }

    fun importArchive(id: VoiceModelId, uri: Uri) {
        val spec = VoiceModelSpecs.all.first { it.id == id }
        val archiveName = spec.archivePath ?: error("这个模型不需要压缩包")
        if (jobs[id]?.isActive == true) return
        jobs[id] = scope.launch {
            try {
                val root = root(id).apply { mkdirs() }
                val archive = File(root, archiveName)
                val part = File(root, archiveName + ".part")
                val archiveSpec = spec.files.first { it.path == archiveName }
                if (!fileMatches(archive, archiveSpec)) {
                    part.delete()
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error("无法读取所选压缩包")
                    var copied = 0L
                    input.buffered().use { source ->
                        part.outputStream().buffered().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = source.read(buffer)
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                copied += read
                                update(
                                    id,
                                    VoiceModelDownloadState.Downloading(copied, spec.totalBytes),
                                )
                            }
                        }
                    }
                    if (!fileMatches(part, archiveSpec)) {
                        part.delete()
                        error("所选压缩包大小或 SHA256 校验失败")
                    }
                    archive.delete()
                    if (!part.renameTo(archive)) error("保存压缩包失败")
                }
                root.listFiles()
                    ?.filter { it != archive && it.name != archiveName + ".part" }
                    ?.forEach { it.deleteRecursively() }
                TarBz2Extractor.extract(archive, root)
                archive.delete()
                update(id, readyState(spec))
            } catch (e: Throwable) {
                update(id, VoiceModelDownloadState.Failed(friendlyMessage(e)))
            }
        }
    }

    fun refresh() {
        _states.value = VoiceModelSpecs.all.associate { it.id to readyState(it) }
    }

    private fun downloadFile(
        id: VoiceModelId,
        spec: VoiceModelFile,
        part: File,
        completedBefore: Long,
        total: Long,
    ): Long {
        fileDownloader.download(
            candidates = modelUrlCandidates(spec.url),
            expectedSize = spec.size,
            target = part,
            displayName = spec.path,
        ) { fileDone ->
            update(
                id,
                VoiceModelDownloadState.Downloading(
                    completedBefore + fileDone,
                    total,
                ),
            )
        }
        return completedBefore
    }

    private fun friendlyMessage(error: Throwable): String {
        val message = error.message.orEmpty()
        return when {
            error is IOException || message.contains("timeout", ignoreCase = true) ||
                message.contains("failed to connect", ignoreCase = true) ->
                "网络连接失败或超时，请切换网络后重试"
            message.contains("校验失败") -> message
            message.contains("HTTP ") -> message
            else -> message.ifBlank { "下载语音模型失败" }
        }
    }

    private fun readyState(spec: VoiceModelSpec): VoiceModelDownloadState {
        val root = root(spec.id)
        if (spec.id == VoiceModelId.KOKORO_TTS) {
            val extracted = File(root, "kokoro-int8-multi-lang-v1_1")
            return if (
                File(extracted, "model.int8.onnx").length() == 114_203_914L &&
                File(extracted, "voices.bin").length() > 40_000_000L &&
                File(extracted, "tokens.txt").isFile &&
                File(extracted, "dict").isDirectory &&
                File(extracted, "espeak-ng-data").isDirectory
            ) {
                VoiceModelDownloadState.Ready
            } else {
                VoiceModelDownloadState.NotDownloaded
            }
        }
        return if (spec.files.all { fileMatches(File(root, it.path), it) }) {
            VoiceModelDownloadState.Ready
        } else {
            VoiceModelDownloadState.NotDownloaded
        }
    }

    private fun fileMatches(file: File, spec: VoiceModelFile): Boolean =
        file.isFile && file.length() == spec.size &&
            (spec.sha256 == null || sha256(file) == spec.sha256)

    private fun update(id: VoiceModelId, state: VoiceModelDownloadState) {
        _states.value = _states.value + (id to state)
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
