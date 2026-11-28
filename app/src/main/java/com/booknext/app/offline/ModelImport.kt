package com.booknext.app.offline

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** 文件夹里找到的一个文件（来自系统文件夹选择器或文件选择器，纯数据，方便单元测试） */
data class FoundFile(val name: String, val size: Long, val uri: String)

/** 一个文件和模型清单对得上吗 */
sealed class FileMatch {
    /** 文件名和大小都对上了（导入时还会算 sha256 确认） */
    data class Exact(val model: ModelSpec) : FileMatch()

    /** 文件名改过，但大小和清单里的某个模型一样：导入时用 sha256 确认是不是它 */
    data class Renamed(val model: ModelSpec) : FileMatch()

    /** 扩展名不对（例如离线翻译里放了 .litertlm） */
    data class WrongFormat(val expected: Set<ModelFormat>) : FileMatch()

    /** 认不出来：[reason] 是给用户看的中文原因 */
    data class Unknown(val reason: String) : FileMatch()
}

/**
 * 「自己下载模型、放进文件夹」导入用的纯逻辑：认文件、算校验码、判断能不能用。
 * 规则（用户 2026-11-26 定）：
 * - 只认对应格式：离线翻译只认 .gguf，本机 AI 按模型清单接受 .litertlm 和 .gguf；
 * - 文件名 + 大小都对上 → 认出是哪个模型；文件名改过但大小对得上 → 也列出来，导入时以 sha256 为准；
 * - sha256 对不上 → 提示「文件不完整或版本不同」，不使用。
 */
object ModelImport {
    /** 系统自带文件管理器能直接放进去的位置（不用 Android/data，Android 11 以后文件管理器基本进不去） */
    const val FOLDER = "Download/BookNext/models"

    fun match(name: String, size: Long, catalog: List<ModelSpec>, format: ModelFormat): FileMatch =
        match(name, size, catalog, setOf(format))

    fun match(name: String, size: Long, catalog: List<ModelSpec>, formats: Set<ModelFormat>): FileMatch {
        val n = name.trim()
        if (formats.none { n.endsWith(it.ext, ignoreCase = true) }) return FileMatch.WrongFormat(formats)
        val usable = catalog.filter { it.format in formats }
        usable.firstOrNull { it.fileName.equals(n, ignoreCase = true) && it.sizeBytes == size }?.let { return FileMatch.Exact(it) }
        usable.firstOrNull { it.fileName.equals(n, ignoreCase = true) }?.let {
            return FileMatch.Unknown(
                "文件名对得上「${it.label}」，但大小不对（${ModelSizes.exactBytes(size)}，应为 ${ModelSizes.exactBytes(it.sizeBytes)}）：" +
                    "可能没下载完整，或者是别的版本"
            )
        }
        val bySize = usable.filter { it.sizeBytes == size }
        if (bySize.size == 1) return FileMatch.Renamed(bySize.first())
        return FileMatch.Unknown("大小和清单里的模型都对不上（${ModelSizes.exactBytes(size)}）：可能没下载完整，或者不是这里支持的模型")
    }

    /** 一个文件夹里所有文件的识别结果（扩展名不对的不列，免得一堆无关文件） */
    fun scan(files: List<FoundFile>, catalog: List<ModelSpec>, format: ModelFormat): List<Pair<FoundFile, FileMatch>> =
        scan(files, catalog, setOf(format))

    fun scan(files: List<FoundFile>, catalog: List<ModelSpec>, formats: Set<ModelFormat>): List<Pair<FoundFile, FileMatch>> =
        files.map { it to match(it.name, it.size, catalog, formats) }.filter { it.second !is FileMatch.WrongFormat }
            .sortedWith(compareBy({ rank(it.second) }, { it.first.name.lowercase() }))

    private fun rank(m: FileMatch) = when (m) {
        is FileMatch.Exact -> 0
        is FileMatch.Renamed -> 1
        is FileMatch.Unknown -> 2
        is FileMatch.WrongFormat -> 3
    }

    /** 扩展名不对时给的说明 */
    fun wrongFormatText(expected: Set<ModelFormat>): String =
        "这里只认 " + expected.joinToString("/") { it.ext } + " 文件"

    fun wrongFormatText(expected: ModelFormat): String = wrongFormatText(setOf(expected))

    /**
     * 导入后的校验：大小和 sha256 都要对上；对上返回 null，对不上返回给用户看的中文原因。
     */
    fun verify(actualSize: Long, actualSha256: String, model: ModelSpec): String? = when {
        actualSize != model.sizeBytes ->
            "文件不完整或版本不同：大小是 ${ModelSizes.exactBytes(actualSize)}，「${model.label}」应为 ${ModelSizes.exactBytes(model.sizeBytes)}。没有使用这个文件"
        !actualSha256.equals(model.sha256, ignoreCase = true) ->
            "文件不完整或版本不同：校验码（sha256）对不上，没有使用这个文件。请重新下载「${model.fileName}」"
        else -> null
    }

    /**
     * 边复制边算 sha256（导入几 GB 的模型只读一遍）。[out] 为 null 时只算不写。
     * [onProgress] 每读一块调一次（已读字节数）；[isActive] 返回 false 时停下并抛 [InterruptedException]。
     * 返回（读了多少字节，sha256 小写十六进制）。
     */
    fun copyAndHash(
        input: InputStream,
        out: OutputStream?,
        onProgress: (Long) -> Unit = {},
        isActive: () -> Boolean = { true },
    ): Pair<Long, String> {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 20)
        var total = 0L
        while (true) {
            if (!isActive()) throw InterruptedException("已取消")
            val n = input.read(buf)
            if (n < 0) break
            if (n == 0) continue
            md.update(buf, 0, n)
            out?.write(buf, 0, n)
            total += n
            onProgress(total)
        }
        return total to hex(md.digest())
    }

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
