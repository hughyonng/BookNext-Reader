package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemQualityPolicyTest {
    private fun item(name: String) = KnowledgeNamedDraft(
        name = name,
        note = "",
        evidence = name,
    )

    @Test
    fun filtersObviousEverydayObjectsAfterMerging() {
        val result = ItemQualityPolicy.filter(
            listOf(
                item("布包"),
                item("煤油"),
                item("斗笠"),
                item("鞋底"),
                item("顶针"),
                item("小纸封"),
                item("红苕汤"),
                item("围红围巾"),
                item("青灵剑"),
            ),
            emptyList(),
        )
        assertEquals(listOf("青灵剑"), result.kept.map { it.name })
        assertEquals(
            setOf("布包", "煤油", "斗笠", "鞋底", "顶针", "小纸封", "红苕汤", "围红围巾"),
            result.filtered.map { it.name }.toSet(),
        )
        val decisions = result.decisions.associateBy { it.item.name }
        assertEquals(ItemClass.WEAPON, decisions.getValue("青灵剑").itemClass)
        assertEquals(ItemClass.CLOTHING, decisions.getValue("围红围巾").itemClass)
        assertEquals(ItemClass.FOOD, decisions.getValue("红苕汤").itemClass)
        assertTrue(decisions.getValue("青灵剑").accepted)
        assertFalse(decisions.getValue("布包").accepted)
        assertEquals(ItemImportance.KEY, decisions.getValue("青灵剑").importance)
        assertEquals(ItemImportance.LOW, decisions.getValue("布包").importance)
    }

    @Test
    fun keepsGenericObjectWhenItIsBoundToAnEvent() {
        val result = ItemQualityPolicy.filter(
            listOf(item("布包")),
            listOf(KnowledgeEvidenceCandidate(quote = "他把布包交给许茂", text = "交出布包")),
        )
        assertEquals(listOf("布包"), result.kept.map { it.name })
        assertTrue(result.filtered.isEmpty())
        assertTrue(result.decisions.single().eventBound)
    }

    @Test
    fun keepsProperNamedDocumentsAndObjects() {
        val result = ItemQualityPolicy.filter(
            listOf(item("《青春之歌》"), item("吴昌全的日记本"), item("黑铁钥匙")),
            emptyList(),
        )
        assertEquals(
            listOf("《青春之歌》", "吴昌全的日记本", "黑铁钥匙"),
            result.kept.map { it.name },
        )
        assertEquals(ItemClass.DOCUMENT, result.decisions.first().itemClass)
    }
}
