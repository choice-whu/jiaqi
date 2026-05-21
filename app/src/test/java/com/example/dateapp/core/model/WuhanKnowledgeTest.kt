package com.example.dateapp.core.model

import org.junit.Assert.*
import org.junit.Test

class WuhanKnowledgeTest {

    private val wuhan = WuhanKnowledge()

    @Test
    fun identity() {
        assertEquals("武汉", wuhan.cityName)
        assertEquals("武汉市", wuhan.displayName)
        assertEquals("Asia/Shanghai", wuhan.timezone.id)
    }

    @Test
    fun universities() {
        assertEquals("武汉大学", wuhan.primaryUniversity)
        assertEquals("湖北大学", wuhan.secondaryUniversity)
        assertEquals("武大", wuhan.primaryUniversityShort)
        assertEquals("湖大", wuhan.secondaryUniversityShort)
        assertEquals("街道口", wuhan.primaryAreaName)
    }

    @Test
    fun coreAreaDetection() {
        assertTrue(wuhan.isCoreArea("街道口一家店"))
        assertTrue(wuhan.isCoreArea("徐东大街"))
        assertFalse(wuhan.isCoreArea("北京王府井"))
    }

    @Test
    fun coreAreaBonus() {
        assertEquals(5, wuhan.coreAreaBonus("街道口"))
        assertEquals(5, wuhan.coreAreaBonus("徐东"))
        assertEquals(3, wuhan.coreAreaBonus("光谷"))
        assertEquals(0, wuhan.coreAreaBonus("北京"))
    }

    @Test
    fun remoteDistrict() {
        assertTrue(wuhan.isRemoteDistrict("黄陂某景区"))
        assertFalse(wuhan.isRemoteDistrict("街道口"))
    }

    @Test
    fun aiAvoidSignals_nonEmpty() {
        assertTrue(wuhan.aiAvoidSignals().isNotEmpty())
    }

    @Test
    fun tripWorthySignals_containsKeyLandmarks() {
        assertTrue(wuhan.tripWorthySignals().any { it == "东湖" })
        assertTrue(wuhan.tripWorthySignals().any { it == "黄鹤楼" })
    }

    @Test
    fun transitKeywords_containsMetroAndBus() {
        assertTrue(wuhan.transitKeywords().any { it == "地铁" })
        assertTrue(wuhan.transitKeywords().any { it == "公交" })
    }

    @Test
    fun foodKnowledge() {
        assertTrue(wuhan.isSpecialtySnack("热干面"))
        assertTrue(wuhan.isStudentFriendlyChain("老乡鸡"))
        assertTrue(wuhan.isLuxuryTrap("黑珍珠"))
        assertFalse(wuhan.isSpecialtySnack("意大利面"))
    }

    @Test
    fun mallKeywords_nonEmpty() {
        assertTrue(wuhan.mallKeywords().isNotEmpty())
    }

    @Test
    fun genericPoiTitles_nonEmpty() {
        assertTrue(wuhan.genericPoiTitles().isNotEmpty())
    }

    @Test
    fun emergencyLocation_valid() {
        val loc = wuhan.emergencyLocation()
        assertTrue(loc.latitude in 30.0..31.0)
        assertTrue(loc.longitude in 114.0..115.0)
        assertNotNull(loc.label)
    }

    @Test
    fun diningCenterLocation_valid() {
        val loc = wuhan.diningCenterLocation()
        assertTrue(loc.latitude in 30.0..31.0)
        assertTrue(loc.longitude in 114.0..115.0)
    }

    @Test
    fun diningAreaBonus() {
        assertTrue(wuhan.diningAreaBonus("huda_mixc 热干面") >= 8)
        assertTrue(wuhan.diningAreaBonus("武昌万象城") >= 4)
        assertEquals(0, wuhan.diningAreaBonus("北京某地"))
    }

    @Test
    fun studentProfileDescription() {
        assertEquals("WHU & HUBU", wuhan.studentProfileDescription())
    }
}
