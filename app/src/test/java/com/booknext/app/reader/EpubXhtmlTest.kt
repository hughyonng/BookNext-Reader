package com.booknext.app.reader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class EpubXhtmlTest {
    @Test
    fun repairsSelfClosingHead() {
        assertEquals(
            "<html><head></head><body>正文</body></html>",
            repair("<html><head/><body>正文</body></html>"),
        )
    }

    @Test
    fun repairsCaseWhitespaceAndAttributes() {
        assertEquals(
            "<html><head data-lang=\"zh\"></head><body/></html>",
            repair("<html><HEAD data-lang=\"zh\" /><body/></html>"),
        )
    }

    @Test
    fun leavesNormalHeadAndBodyTextUnchanged() {
        val normal = "<html><head><title>Book</title></head><body>plain</body></html>"
        val text = "<html><head></head><body>&lt;head/&gt;</body></html>"
        assertEquals(normal, repair(normal))
        assertEquals(text, repair(text))
    }

    @Test
    fun preservesUtf8BytesOutsideTheRepairedTag() {
        val prefix = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n".toByteArray()
        val chapter = "<html><head/><body><p>红色资本主义 😀</p></body></html>".toByteArray()
        val bytes = prefix + chapter

        val repaired = EpubXhtml.repair(bytes)
        val suffix = "<html><head></head><body><p>红色资本主义 😀</p></body></html>".toByteArray()

        assertArrayEquals(prefix + suffix, repaired)
    }

    private fun repair(value: String): String =
        EpubXhtml.repair(value.toByteArray()).toString(Charsets.UTF_8)
}
