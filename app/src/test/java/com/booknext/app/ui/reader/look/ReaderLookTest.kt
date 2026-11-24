package com.booknext.app.ui.reader.look

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderLookTest {

    @Test fun allThemesMeetAaaContrast() {
        for (t in ReadThemes.ALL) {
            val c = ReadThemes.contrast(t.bg, t.fg)
            assertTrue("${t.name} 对比度 $c 不到 7:1", c >= 7.0)
        }
    }

    @Test fun followTheme() {
        assertEquals("white", ReadThemes.resolve("follow", false).id)
        assertEquals("ink", ReadThemes.resolve("follow", true).id)
        assertEquals("white", ReadThemes.resolve("unknown", true).id)
    }

    @Test fun sceneRestoresOriginal() {
        val base = Look(theme = "celadon", fontSize = 19)
        val night = Scenes.toggle(base, Scenes.NIGHT, true)
        assertEquals("ink", night.theme)
        assertEquals(listOf("night"), night.scenes)
        val off = Scenes.toggle(night, Scenes.NIGHT, false)
        assertEquals("celadon", off.theme)
        assertTrue(off.scenes.isEmpty())
        assertTrue(off.saved.isEmpty())
    }

    @Test fun stackedScenesRestoreInAnyOrder() {
        val base = Look(theme = "white", fontSize = 18)
        val a = Scenes.toggle(Scenes.toggle(base, Scenes.EYE, true), Scenes.NIGHT, true)
        assertEquals("ink", a.theme)
        // 先关先开的护眼：主题仍是夜读的；再关夜读 → 回到最早的素白
        val b = Scenes.toggle(a, Scenes.EYE, false)
        assertEquals("ink", b.theme)
        assertEquals("white", Scenes.toggle(b, Scenes.NIGHT, false).theme)
        // 先关后开的夜读 → 回到护眼
        val c = Scenes.toggle(a, Scenes.NIGHT, false)
        assertEquals("paper", c.theme)
        assertEquals("white", Scenes.toggle(c, Scenes.EYE, false).theme)
    }

    @Test fun bigAndEinkTouchOnlyTheirFields() {
        val base = Look(theme = "paper", fontSize = 17, pageAnim = "cover")
        val big = Scenes.toggle(base.copy(bigLevel = 2), Scenes.BIG, true)
        assertEquals(30, big.fontSize)
        assertEquals("paper", big.theme)
        val eink = Scenes.toggle(big, Scenes.EINK, true)
        assertEquals("none", eink.pageAnim)
        assertTrue(eink.boldText)
        val back = Scenes.toggle(Scenes.toggle(eink, Scenes.BIG, false), Scenes.EINK, false)
        assertEquals(17, back.fontSize)
        assertEquals("cover", back.pageAnim)
        assertEquals("paper", back.theme)
        assertFalse(back.boldText)
    }

    @Test fun nightWindowAcrossMidnight() {
        assertTrue(Scenes.inNightWindow(23 * 60, 22 * 60, 7 * 60))
        assertTrue(Scenes.inNightWindow(3 * 60, 22 * 60, 7 * 60))
        assertFalse(Scenes.inNightWindow(12 * 60, 22 * 60, 7 * 60))
        assertTrue(Scenes.inNightWindow(13 * 60, 12 * 60, 14 * 60))
    }
}
