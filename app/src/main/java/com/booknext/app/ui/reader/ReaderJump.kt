package com.booknext.app.ui.reader

/**
 * 从「笔记」页点一条 PDF 笔记打开书时，要跳到的原版页码（从 0 开始）。
 * 阅读页打开这本书时取走一次；打开的是别的书就不取，留给下一次。
 */
object ReaderJump {
    private var pending: Pair<String, Int>? = null

    @Synchronized
    fun set(bookId: String, page: Int) {
        if (bookId.isBlank()) return
        pending = bookId to page.coerceAtLeast(0)
    }

    /** 取走这本书要跳的页；没有或者是别的书返回 null */
    @Synchronized
    fun take(bookId: String): Int? {
        val p = pending ?: return null
        if (p.first != bookId) return null
        pending = null
        return p.second
    }

    @Synchronized
    fun clear() { pending = null }
}
