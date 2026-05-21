package com.example.dateapp.core.domain

import org.junit.Assert.*
import org.junit.Test

class DecisionNameMatcherTest {

    @Test
    fun `exact match is similar`() {
        assertTrue(DecisionNameMatcher.isSimilarPlaceName("星巴克", "星巴克"))
    }

    @Test
    fun `substring match is similar`() {
        assertTrue(DecisionNameMatcher.isSimilarPlaceName("星巴克咖啡", "星巴克"))
    }

    @Test
    fun `completely different names are not similar`() {
        assertFalse(DecisionNameMatcher.isSimilarPlaceName("星巴克", "麦当劳"))
    }

    @Test
    fun `names with different punctuation are matched`() {
        assertTrue(DecisionNameMatcher.isSimilarPlaceName("星巴克(汉街店)", "星巴克汉街店"))
    }

    @Test
    fun `city prefix is stripped before comparison`() {
        assertTrue(DecisionNameMatcher.isSimilarPlaceName("武汉星巴克", "星巴克"))
    }

    @Test
    fun `province prefix is stripped`() {
        assertTrue(DecisionNameMatcher.isSimilarPlaceName("湖北大厦", "大厦"))
    }

    @Test
    fun `旗舰 suffix is stripped`() {
        assertTrue(DecisionNameMatcher.isSimilarPlaceName("星巴克旗舰店", "星巴克"))
    }

    @Test
    fun `总店 suffix is stripped`() {
        assertTrue(DecisionNameMatcher.isSimilarPlaceName("蔡林记总店", "蔡林记"))
    }

    @Test
    fun `店 suffix is stripped`() {
        assertTrue(DecisionNameMatcher.isSimilarPlaceName("手工店", "手工"))
    }

    @Test
    fun `too short names are never matched`() {
        assertFalse(DecisionNameMatcher.isSimilarPlaceName("店", "大店"))
    }

    @Test
    fun `normalize removes all punctuation and spaces`() {
        val result = DecisionNameMatcher.normalizePlaceName("武汉·星巴克（汉街店）")
        assertEquals("星巴克汉街", result)
    }

    @Test
    fun `normalize lowercases`() {
        val result = DecisionNameMatcher.normalizePlaceName("STARBUCKS")
        assertEquals("starbucks", result)
    }
}
