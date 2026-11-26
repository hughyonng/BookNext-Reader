package com.booknext.app.offline

/**
 * 下载用的纯计算（不碰网络和文件，方便单元测试）：从哪里续传、服务器回应怎么处理、换哪个源、进度。
 */
object DownloadMath {
    /** 已下了 [partLength] 字节：比总大小还大说明文件坏了，从头来；否则从这里接着下 */
    fun resumeOffset(partLength: Long, expectedSize: Long): Long =
        if (partLength < 0 || (expectedSize > 0 && partLength > expectedSize)) 0L else partLength

    /** 续传请求头；从 0 开始时不带 */
    fun rangeHeader(offset: Long): String? = if (offset > 0) "bytes=$offset-" else null

    /** 服务器回应码怎么处理 */
    enum class Reply { APPEND, RESTART, DONE, FAIL }

    /**
     * - 206：服务器认了续传，接着写；
     * - 200：服务器不支持续传（或者本来就从 0 开始），清空后从头写；
     * - 416：请求的范围超出文件，说明已经下完了（交给后面的校验判断真假）；
     * - 其他：这个源不行，换下一个。
     */
    fun classify(code: Int, offset: Long): Reply = when {
        code == 206 -> Reply.APPEND
        code == 200 -> if (offset > 0) Reply.RESTART else Reply.APPEND
        code == 416 && offset > 0 -> Reply.DONE
        else -> Reply.FAIL
    }

    /** 第 [failed] 个源失败后换哪个；都试过了返回 null */
    fun nextSource(count: Int, failed: Int): Int? = (failed + 1).takeIf { it in 0 until count }

    /** 0～1 的进度 */
    fun fraction(done: Long, total: Long): Float = if (total <= 0) 0f else (done.toDouble() / total).coerceIn(0.0, 1.0).toFloat()

    /** 「123 MB / 440 MB」 */
    fun sizeLine(done: Long, total: Long): String = "${done / MB} MB / ${total / MB} MB"

    /** 按最近的速度估算还要多久，例如「约 3 分钟」；速度太小时不显示 */
    fun etaText(remaining: Long, bytesPerSecond: Double): String? {
        if (bytesPerSecond < 1024 || remaining <= 0) return null
        val sec = (remaining / bytesPerSecond).toLong()
        return when {
            sec < 60 -> "不到 1 分钟"
            sec < 3600 -> "约 ${(sec + 59) / 60} 分钟"
            else -> "约 ${sec / 3600} 小时 ${(sec % 3600) / 60} 分钟"
        }
    }

    private const val MB = 1024L * 1024L
}
