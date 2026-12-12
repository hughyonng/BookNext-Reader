package com.booknext.app.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeNamePolicyTest {
    @Test
    fun charTypeIsNormalizedToPerson() {
        assertEquals("PERSON", KnowledgeNamePolicy.normalizeType("CHAR"))
        assertEquals("PERSON", KnowledgeNamePolicy.normalizeType("characters"))
        assertEquals("PLACE", KnowledgeNamePolicy.normalizeType("location"))
        assertEquals("FACTION", KnowledgeNamePolicy.normalizeType("ORG"))
        assertEquals("ITEM", KnowledgeNamePolicy.normalizeType("object"))
    }

    @Test
    fun personNameCanContainCommaAndEnumerationMark() {
        assertEquals(
            listOf("阿蒙，灰雾之上", "伦纳德·米切尔"),
            KnowledgeNamePolicy.splitNames("阿蒙，灰雾之上|伦纳德·米切尔", "PERSON"),
        )
        assertEquals(
            listOf("A/B", "甲、乙"),
            KnowledgeNamePolicy.splitNames("A/B|甲、乙", "CHAR"),
        )
    }

    @Test
    fun nonPersonNamesSplitByAllSupportedSeparators() {
        assertEquals(
            listOf("贝克兰德", "廷根", "凛冬郡"),
            KnowledgeNamePolicy.splitNames("贝克兰德、廷根，凛冬郡", "PLACE"),
        )
    }

    @Test
    fun placeholdersGenericTitlesAndSingletonsAreRejected() {
        assertFalse(KnowledgeNamePolicy.usableEntityName("无"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("未知"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("殿下"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("主教"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("甲"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("我"))
        assertTrue(KnowledgeNamePolicy.usableAlias("我"))
        assertFalse(KnowledgeNamePolicy.usableAlias(" "))
        assertTrue(KnowledgeNamePolicy.usableEntityName("克莱恩"))
        assertTrue(KnowledgeNamePolicy.usableAlias("愚者"))
    }

    @Test
    fun emptyAndDuplicateValuesAreRemoved() {
        assertEquals(
            listOf("廷根", "贝克兰德"),
            KnowledgeNamePolicy.splitNames(" | 廷根；；贝克兰德 | 廷根 ", "PLACE"),
        )
    }

    @Test
    fun localGenericEntityNoiseIsRejectedByType() {
        assertFalse(KnowledgeNamePolicy.usableEntityName("党的", "FACTION"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("控制", "FACTION"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("处死女巫", "FACTION"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("救援", "FACTION"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("希望", "ITEM"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("东西", "ITEM"))
        assertTrue(KnowledgeNamePolicy.usableEntityName("衣服", "ITEM"))
        assertTrue(KnowledgeNamePolicy.usableEntityName("纸条", "ITEM"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("顾主们", "PERSON"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("四王子", "PERSON"))
        assertFalse(KnowledgeNamePolicy.usableEntityName("首席骑士", "PERSON"))
        assertTrue(KnowledgeNamePolicy.usableEntityName("许茂", "PERSON"))
        assertTrue(KnowledgeNamePolicy.usableEntityName("公社党委", "FACTION"))
        assertTrue(KnowledgeNamePolicy.usableEntityName("灰堡王国", "FACTION"))
    }

    @Test
    fun localNamesAreCanonicalizedWithoutLosingRealPersons() {
        assertEquals("郑百如", KnowledgeNamePolicy.canonicalLocalName("郑百百如", "PERSON"))
        assertEquals("金顺玉大娘", KnowledgeNamePolicy.canonicalLocalName("金顺玉玉大娘", "PERSON"))
        assertEquals("许茂", KnowledgeNamePolicy.canonicalLocalName("许茂老汉", "PERSON"))
        assertEquals("许贞", KnowledgeNamePolicy.canonicalLocalName("七姑娘许贞", "PERSON"))
        assertEquals("", KnowledgeNamePolicy.canonicalLocalName("七姑娘", "PERSON"))
    }
}
