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
        assertEquals(ItemImportance.NORMAL, result.decisions.single().importance)
        assertTrue(result.decisions.single().reason.contains("阶段性重要物品"))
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

    @Test
    fun keepsGenericObjectWhenNoteExplainsConcretePlotFunction() {
        val items = listOf(
            KnowledgeNamedDraft(
                name = "麻绳",
                note = "将红衣男孩双手双脚捆住并挂在树枝上的绳子",
                evidence = "麻绳",
            ),
            KnowledgeNamedDraft(
                name = "竹筒",
                note = "张哈子将其切开并用于替张牧制作手臂关节",
                evidence = "竹筒",
            ),
            KnowledgeNamedDraft(
                name = "视频",
                note = "监控室发来的录像，揭示洛小阳身后跟着小男孩和赵佳棠",
                evidence = "视频",
            ),
        )
        val result = ItemQualityPolicy.filter(items, emptyList())
        assertEquals(setOf("麻绳", "竹筒", "视频"), result.kept.map { it.name }.toSet())
        assertTrue(result.decisions.all { it.accepted && it.importance == ItemImportance.KEY })
    }

    @Test
    fun keepsItemWhenNoteExplainsRitualRoleWithoutProperName() {
        val items = listOf(
            KnowledgeNamedDraft(
                name = "红线",
                note = "作用类似奈河桥，用于拦住身体而非魂魄",
                evidence = "红线",
            ),
            KnowledgeNamedDraft(
                name = "铜钱",
                note = "围成蒲扇图形并放在蜡烛周围，是煽风点火术的组成部分",
                evidence = "铜钱",
            ),
        )
        val result = ItemQualityPolicy.filter(items, emptyList())
        assertEquals(setOf("红线", "铜钱"), result.kept.map { it.name }.toSet())
    }

    @Test
    fun filtersGenericWeaponsUnlessTheyParticipateInAKeyAction() {
        val result = ItemQualityPolicy.filter(
            listOf(
                KnowledgeNamedDraft("长剑", "乔峰夺过以护阿朱", "乔峰夺过长剑"),
                KnowledgeNamedDraft("铁拐杖", "瑞婆婆用来格开短刀", "铁拐杖格开短刀"),
                KnowledgeNamedDraft("青灵剑", "林风的本命武器", "青灵剑"),
            ),
            emptyList(),
        )
        assertEquals(listOf("青灵剑"), result.kept.map { it.name })
    }

    @Test
    fun filtersContainersAndTechniqueNamesEvenWhenDescribedAsUsed() {
        val result = ItemQualityPolicy.filter(
            listOf(
                KnowledgeNamedDraft("大碗", "乔峰用来与群雄饮酒", "大碗"),
                KnowledgeNamedDraft("瓷瓶", "司空玄用来盛放解药", "瓷瓶"),
                KnowledgeNamedDraft("太祖长拳", "乔峰使用的拳法", "太祖长拳"),
                KnowledgeNamedDraft("时辰八字", "金盒中的关键线索", "时辰八字"),
            ),
            emptyList(),
        )
        assertTrue(result.kept.isEmpty())
    }

    @Test
    fun keepsExplicitPlotPropsFromTianlong() {
        val result = ItemQualityPolicy.filter(
            listOf(
                item("英雄帖"),
                item("乔峰拜上"),
                item("石壁遗文拓片"),
                item("金钿小盒"),
                item("解药"),
            ),
            emptyList(),
        )
        assertEquals(
            setOf("英雄帖", "乔峰拜上", "石壁遗文拓片", "金钿小盒", "解药"),
            result.kept.map { it.name }.toSet(),
        )
    }
}
