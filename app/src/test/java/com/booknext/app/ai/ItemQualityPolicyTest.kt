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
    fun keepsGenericObjectWhenItIsTransferredInAPlotAction() {
        val result = ItemQualityPolicy.filter(
            listOf(item("布包")),
            listOf(KnowledgeEvidenceCandidate(quote = "他把布包交给许茂", text = "交出布包")),
        )
        assertEquals(listOf("布包"), result.kept.map { it.name })
        assertTrue(result.filtered.isEmpty())
        assertTrue(result.decisions.single().eventBound)
    }

    @Test
    fun filtersGenericObjectMentionedOnlyInOrdinaryEventLanguage() {
        val result = ItemQualityPolicy.filter(
            listOf(item("小棉袄")),
            listOf(
                KnowledgeEvidenceCandidate(
                    quote = "她把小棉袄放在桌上",
                    text = "她把小棉袄放在桌上",
                ),
            ),
        )
        assertTrue(result.kept.isEmpty())
        assertEquals(listOf("小棉袄"), result.filtered.map { it.name })
        assertFalse(result.decisions.single().eventBound)
    }

    @Test
    fun keepsGenericObjectWhenNoteExplainsKeyPlotRole() {
        val lamp = KnowledgeNamedDraft(
            name = "煤油灯",
            note = "凶手用它纵火，是案件关键证据",
            evidence = "他砸碎煤油灯纵火",
        )
        val result = ItemQualityPolicy.filter(
            listOf(lamp),
            listOf(
                KnowledgeEvidenceCandidate(
                    quote = "他砸碎煤油灯纵火",
                    text = "砸碎煤油灯纵火",
                ),
            ),
        )
        assertEquals(listOf("煤油灯"), result.kept.map { it.name })
        assertTrue(result.decisions.single().eventBound)
    }

    @Test
    fun rejectsPlacesAnimalsAndBuildingsMisclassifiedAsItems() {
        val result = ItemQualityPolicy.filter(
            listOf(
                item("金沙江"),
                item("破屋"),
                item("母鸡"),
            ),
            listOf(
                KnowledgeEvidenceCandidate(
                    quote = "金沙江边的破屋里有母鸡",
                    text = "金沙江边的破屋里有母鸡",
                ),
            ),
        )
        assertTrue(result.kept.isEmpty())
        assertEquals(setOf("金沙江", "破屋", "母鸡"), result.filtered.map { it.name }.toSet())
    }

    @Test
    fun filtersNonGenericEverydayItemsWithoutPlotValue() {
        val result = ItemQualityPolicy.filter(
            listOf(
                item("柴油机"),
                item("分配表"),
                item("农作物标本"),
                item("良种"),
            ),
            emptyList(),
        )
        assertTrue(result.kept.isEmpty())
        assertEquals(
            setOf("柴油机", "分配表", "农作物标本", "良种"),
            result.filtered.map { it.name }.toSet(),
        )
    }

    @Test
    fun photographsAreKeyObjectsOnlyWhenPersonallyAssociated() {
        val result = ItemQualityPolicy.filter(
            listOf(item("相片"), item("姑娘的相片")),
            emptyList(),
        )
        val decisions = result.decisions.associateBy { it.item.name }
        assertEquals(ItemClass.OTHER, decisions.getValue("相片").itemClass)
        assertEquals(ItemClass.KEY_OBJECT, decisions.getValue("姑娘的相片").itemClass)
        assertEquals(listOf("姑娘的相片"), result.kept.map { it.name })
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
