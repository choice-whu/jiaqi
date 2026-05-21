package com.example.dateapp.core.domain

import com.example.dateapp.core.model.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class DecisionPlacePolicyTest {

    private val city = WuhanKnowledge()
    private val policy = DecisionPlacePolicy(city)

    private fun place(name: String, dist: Int?, lat: Double = 30.57, lng: Double = 114.35) =
        ResolvedPlace(name, name, lat, lng, dist, if (dist != null) "约${dist}m" else null,
            PlaceConfidence.HIGH, "test", false)

    private fun rec(name: String, kw: String = name, tag: String? = null) =
        AiDecisionRecommendation(name, kw, null, null, tag, null)

    // ── Trip-worthy detection ──

    @Test
    fun `East Lake is trip-worthy`() {
        assertTrue(policy.isTripWorthyPlayDestination(place("东湖绿道", 5000)))
    }

    @Test
    fun `ordinary shop is not trip-worthy`() {
        assertFalse(policy.isTripWorthyPlayDestination(place("普通小店", 500)))
    }

    @Test
    fun `Yellow Crane Tower is trip-worthy`() {
        assertTrue(policy.isTripWorthyPlayDestination(place("黄鹤楼", 8000)))
    }

    // ── Special experience detection ──

    @Test
    fun `DIY workshop is special experience`() {
        assertTrue(policy.isSpecialExperiencePlayDestination(
            rec("陶艺DIY工作室"), place("陶艺DIY", 2000)
        ))
    }

    @Test
    fun `regular park is not special experience`() {
        assertFalse(policy.isSpecialExperiencePlayDestination(
            rec("普通小公园"), place("小公园", 500)
        ))
    }

    // ── Day-only venue detection ──

    @Test
    fun `museum after 4pm is likely closed`() {
        val r = policy.isLikelyClosedDayOnlyVenue(
            "play", rec("博物馆"), place("博物馆", 2000), 18
        )
        assertTrue(r)
    }

    @Test
    fun `museum before 4pm is not flagged`() {
        val r = policy.isLikelyClosedDayOnlyVenue(
            "play", rec("博物馆"), place("博物馆", 2000), 14
        )
        assertFalse(r)
    }

    @Test
    fun `known-open venue is not flagged even after 4pm`() {
        val p = place("博物馆", 2000).copy(isOpenNow = true)
        val r = policy.isLikelyClosedDayOnlyVenue("play", rec("博物馆"), p, 18)
        assertFalse(r)
    }

    @Test
    fun `meal category is never flagged as day-only`() {
        val r = policy.isLikelyClosedDayOnlyVenue("meal", rec("餐厅"), place("餐厅", 500), 18)
        assertFalse(r)
    }

    // ── Distance policies ──

    @Test
    fun `nearby play destination is always allowed`() {
        assertTrue(policy.isFrontPlayDistanceAllowed(rec("小店"), place("小店", 3000)))
    }

    @Test
    fun `far trip-worthy destination is allowed`() {
        assertTrue(policy.isFrontPlayDistanceAllowed(
            rec("黄鹤楼"), place("黄鹤楼", 15000)
        ))
    }

    @Test
    fun `far ordinary destination is not allowed`() {
        assertFalse(policy.isFrontPlayDistanceAllowed(
            rec("普通小店"), place("普通小店", 15000)
        ))
    }

    @Test
    fun `play distance implausible for extreme mismatch`() {
        val r = policy.isPlayDistanceImplausible(
            rec("小店"), place("小店", 30000), describedDistance = 1000
        )
        assertTrue(r)
    }

    @Test
    fun `trip-worthy destination tolerates longer distance`() {
        val r = policy.isPlayDistanceImplausible(
            rec("东湖"), place("东湖", 20000), describedDistance = null
        )
        assertFalse(r)
    }

    // ── Distance constants ──

    @Test
    fun `meal max distance is 4200m`() {
        assertEquals(4_200, DecisionPlacePolicy.MEAL_MAX_DIRECT_DISTANCE_METERS)
    }

    @Test
    fun `play max distance is 8000m`() {
        assertEquals(8_000, DecisionPlacePolicy.PLAY_MAX_DIRECT_DISTANCE_METERS)
    }

    @Test
    fun `trip worthy max distance is 25000m`() {
        assertEquals(25_000, DecisionPlacePolicy.PLAY_TRIP_WORTHY_MAX_DIRECT_DISTANCE_METERS)
    }

    // ── Signal text extraction ──

    @Test
    fun `signal text combines all fields`() {
        val text = policy.recommendationSignalText(
            AiDecisionRecommendation("测试店", "测试关键词", null, "1km", "标签", "介绍")
        )
        assertTrue(text.contains("测试店"))
        assertTrue(text.contains("测试关键词"))
        assertTrue(text.contains("标签"))
    }
}
