package com.booknext.app.util.zh

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ZhConvertTest {

    private val loader = Zh.Loader { name ->
        // 单元测试在 app/ 目录下运行，直接读打包进 App 的同一份词库
        val f = listOf(File("src/main/assets/opencc/$name"), File("app/src/main/assets/opencc/$name")).first { it.exists() }
        f.inputStream()
    }

    @Test fun simpToTradOneToMany() {
        val c = loader.converter(ZhMode.TO_TRAD)!!
        assertEquals("頭髮", c.convert("头发"))
        assertEquals("發展", c.convert("发展"))
        assertEquals("以後", c.convert("以后"))
        assertEquals("皇后", c.convert("皇后"))
        assertEquals("乾杯", c.convert("干杯"))
        assertEquals("幹部", c.convert("干部"))
        assertEquals("乾淨", c.convert("干净"))
        assertEquals("圖書館", c.convert("图书馆"))
    }

    @Test fun taiwanPhrases() {
        assertEquals("軟體", loader.converter(ZhMode.TO_TW, phrases = true)!!.convert("软件"))
        assertEquals("記憶體", loader.converter(ZhMode.TO_TW, phrases = true)!!.convert("内存"))
        assertEquals("軟件", loader.converter(ZhMode.TO_TW, phrases = false)!!.convert("软件"))
    }

    @Test fun tradToSimp() {
        val c = loader.converter(ZhMode.TO_SIMP)!!
        assertEquals("头发与图书馆", c.convert("頭髮與圖書館"))
        assertEquals("ABC 123", c.convert("ABC 123"))
    }

    @Test fun markupKeepsTagsAndAttributes() {
        val c = loader.converter(ZhMode.TO_SIMP)!!
        val x = """<p class="書" id="圖1" title="頭髮"><a href="#發">頭髮</a><!-- 圖書 --><style>.圖{}</style>圖書</p>"""
        val y = Zh.convertMarkup(x, c)
        assertEquals("""<p class="書" id="圖1" title="頭髮"><a href="#發">头发</a><!-- 圖書 --><style>.圖{}</style>图书</p>""", y)
    }

    @Test fun searchVariants() {
        val v = loader.variants("图书馆")
        assertTrue("圖書館" in v)
        assertTrue("图书馆" in v)
    }

    @Test fun traditionalRatio() {
        assertTrue(loader.traditionalRatio("這是一本繁體書，我們來測試轉換的準確度與簡體顯示的效果。".repeat(3)) > 0.2f)
        assertTrue(loader.traditionalRatio("这是一本简体书，我们来测试转换的准确度与繁体显示的效果。".repeat(3)) < 0.05f)
    }
}
