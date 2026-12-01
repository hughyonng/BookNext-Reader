package com.booknext.app.reader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D6～D7 重新设计（阶段四）：[withBilingualAnchors] 本身没有 JVM 单测（和它的姊妹函数
 * [withEpubCompatibility] 一样——这个项目里没有给 Readium 的 Asset/Container/Resource 搭建过
 * 伪实现，构造一套来测「是否接线正确」风险和收益不成比例）。这里改为直接单测它内部拆出来的
 * 两个纯函数：[resourcePathOf]（字符串处理，不需要真实 Url 对象）和
 * [transformBilingualResourceBytes]（字节层面的编解码，这是 BilingualAnchorWriterTest 没有
 * 覆盖到的一层——那边只测过操作 Kotlin String）。接线本身（withEpubCompatibility 之后接
 * withBilingualAnchors、TransformingContainer 的调用顺序）靠 CI 编译 + 真机验证覆盖。
 */
class BilingualAssetTransformTest {

    @Test
    fun resourcePathStripsFragmentAndQuery() {
        assertEquals("chapter1.xhtml", resourcePathOf("chapter1.xhtml#section2"))
        assertEquals("chapter1.xhtml", resourcePathOf("chapter1.xhtml?v=2"))
        assertEquals("chapter1.xhtml", resourcePathOf("chapter1.xhtml?v=2#section2"))
        assertEquals("chapter1.xhtml", resourcePathOf("chapter1.xhtml"))
    }

    @Test
    fun transformRoundTripsUtf8TextAndInjectsAnchor() {
        val html = "<p>Hello world.</p>"
        val bytes = transformBilingualResourceBytes("c1.xhtml", html.toByteArray(Charsets.UTF_8))
        val result = bytes.toString(Charsets.UTF_8)
        assertTrue(result.contains("data-bn-anchor=\"c1.xhtml#0\""))
        assertTrue(result.contains("Hello world."))
    }

    @Test
    fun transformRoundTripsMultiByteChineseTextWithoutCorruption() {
        // 中文是多字节 UTF-8，往返编解码必须保持字节完全一致（不能像 ISO-8859-1 那样把多字节
        // 字符拆成乱码）——这是这个文件单独测字节层面的核心原因。
        val html = "<p>你好，世界。这是第二句。</p>"
        val bytes = transformBilingualResourceBytes("c1.xhtml", html.toByteArray(Charsets.UTF_8))
        val result = bytes.toString(Charsets.UTF_8)
        assertTrue(result.contains("你好，世界。"))
        assertTrue(result.contains("这是第二句。"))
        assertTrue(result.contains("data-bn-anchor=\"c1.xhtml#0\""))
        // 中文句子也应该拿到句级锚点（纯文本、无行内标签、无实体）
        assertTrue(result.contains("c1.xhtml#0.0"))
        assertTrue(result.contains("c1.xhtml#0.1"))
    }

    @Test
    fun transformFallsBackToOriginalBytesWhenInjectRejectsResourcePath() {
        // resourcePath 本不应该含 '#'（resourcePathOf 已经去掉了），但这里故意违反约束来验证
        // transformBilingualResourceBytes 的异常兜底真的生效，不会让一个异常拖垮整本书的打开。
        val html = "<p>Hello.</p>"
        val original = html.toByteArray(Charsets.UTF_8)
        val result = transformBilingualResourceBytes("c1.xhtml#bad", original)
        assertArrayEquals(original, result)
    }

    @Test
    fun transformIsNoOpForResourceWithNoBlockTags() {
        val html = "plain text fragment with no block tags"
        val original = html.toByteArray(Charsets.UTF_8)
        val result = transformBilingualResourceBytes("c1.xhtml", original)
        assertArrayEquals(original, result)
    }
}
