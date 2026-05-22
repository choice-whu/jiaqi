package com.example.dateapp.core.domain

import com.example.dateapp.core.model.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.ZonedDateTime

class DecisionCandidateScorerTest {

    private val city = WuhanKnowledge()
    private val policy = DecisionPlacePolicy(city)
    private val scorer = DecisionCandidateScorer(policy, city)

    private fun weather(label: String, rainy: Boolean = false, severe: Boolean = false,
                         hot: Boolean = false, cold: Boolean = false, foggy: Boolean = false,
                         outdoor: Boolean = false) =
        DecisionWeatherProfile(label, rainy, severe, hot, cold, foggy, outdoor, 0.0)

    private fun rec(name: String, tag: String? = null, intro: String? = null, dist: String? = null) =
        AiDecisionRecommendation(name, name, null, dist, tag, intro)

    private fun place(name: String, distMeters: Int, lat: Double = 30.57, lng: Double = 114.35) =
        ResolvedPlace(name, name, lat, lng, distMeters, "约${distMeters}m", PlaceConfidence.HIGH, "test", false)

    // ── Time suitability ──

    @Test
    fun `midday restaurant is good fit`() {
        val score = scorer.timeSuitability(rec("老乡鸡"), "meal", 12)
        assertTrue(score >= 2)
    }

    @Test
    fun `breakfast place at midnight is rejected`() {
        val score = scorer.timeSuitability(rec("豆浆包子铺"), "meal", 2)
        assertTrue(score < 0)
    }

    @Test
    fun `sunset viewpoint at dusk gets bonus`() {
        val score = scorer.timeSuitability(rec("日落观景台"), "play", 18)
        assertTrue(score >= 4)
    }

    @Test
    fun `sunset viewpoint in morning is penalized`() {
        val score = scorer.timeSuitability(rec("日落观景台"), "play", 8)
        assertTrue(score < 0)
    }

    @Test
    fun `nightlife venue at evening gets bonus`() {
        val score = scorer.timeSuitability(rec("小酒馆"), "play", 21)
        assertTrue(score >= 3)
    }

    @Test
    fun `museum in evening is slightly penalized`() {
        val score = scorer.timeSuitability(rec("美术馆"), "play", 22)
        assertTrue(score < 0)
    }

    // ── Weather suitability ──

    @Test
    fun `severe weather penalizes outdoor park`() {
        val score = scorer.weatherSuitability(rec("江滩公园"), "play", weather("severe", severe = true))
        assertTrue(score < -3)
    }

    @Test
    fun `indoor arcade scores well in rain`() {
        val score = scorer.weatherSuitability(rec("电玩城"), "play", weather("rainy", rainy = true))
        assertTrue(score >= 2)
    }

    @Test
    fun `comfortable weather boosts outdoor places`() {
        val score = scorer.weatherSuitability(rec("东湖边"), "play", weather("outdoor_friendly", outdoor = true))
        assertTrue(score >= 2)
    }

    @Test
    fun `foggy weather penalizes viewpoints`() {
        val score = scorer.weatherSuitability(rec("城市观景台"), "play", weather("foggy", foggy = true))
        assertTrue(score < 0)
    }

    @Test
    fun `meal category not affected by outdoor weather penalty`() {
        val score = scorer.weatherSuitability(rec("火锅店"), "meal", weather("rainy", rainy = true))
        assertTrue(score >= 0)
    }

    // ── Base score ──

    @Test
    fun `nearby high-confidence meal scores higher`() {
        val near = scorer.buildBaseScore(2, 2, place("小馆子", 500), "meal")
        val far = scorer.buildBaseScore(2, 2, place("远餐厅", 4000), "meal")
        assertTrue(near > far)
    }

    @Test
    fun `meal beyond max distance is heavily penalized`() {
        val near = scorer.buildBaseScore(2, 2, place("近餐厅", 500), "meal")
        val far = scorer.buildBaseScore(2, 2, place("超远餐厅", 5000), "meal")
        assertTrue(far < near)
    }

    @Test
    fun `unresolved place confidence reduces score`() {
        val high = scorer.buildBaseScore(2, 2,
            ResolvedPlace("a", "a", 30.5, 114.3, 1000, "1km", PlaceConfidence.HIGH, "t", false), "meal")
        val low = scorer.buildBaseScore(2, 2,
            ResolvedPlace("b", "b", 30.5, 114.3, 1000, "1km", PlaceConfidence.UNRESOLVED, "t", false), "meal")
        assertTrue(high > low)
    }

    // ── Dining area preference ──

    @Test
    fun `hubu core area gets dining bonus`() {
        val score = scorer.diningAreaPreferenceScore("meal", place("武昌万象城", 500))
        assertTrue(score >= 4)
    }

    @Test
    fun `unknown area gets no dining bonus`() {
        val score = scorer.diningAreaPreferenceScore("meal", place("北京某餐厅", 500))
        assertEquals(0, score)
    }

    @Test
    fun `play category gets no dining area bonus`() {
        val score = scorer.diningAreaPreferenceScore("play", place("武昌万象城", 500))
        assertEquals(0, score)
    }

    // ── Date appeal ──

    @Test
    fun `DIY workshop has high date appeal`() {
        val score = scorer.dateAppealScore("play", rec("陶艺DIY工作室"), place("陶艺DIY", 2000))
        assertTrue(score > 0)
    }

    @Test
    fun `generic street has lower date appeal`() {
        val score = scorer.dateAppealScore("play", rec("某步行街"), place("步行街", 2000))
        assertTrue(score <= 0)
    }

    @Test
    fun `meal category has no date appeal score`() {
        val score = scorer.dateAppealScore("meal", rec("餐厅"), place("餐厅", 500))
        assertEquals(0, score)
    }

    @Test
    fun `far non-tripworthy place is penalized`() {
        val near = scorer.dateAppealScore("play", rec("普通小店"), place("小店", 2000))
        val far = scorer.dateAppealScore("play", rec("普通小店"), place("小店", 8000))
        assertTrue(far < near)
    }

    // ── Student couple profile ──

    @Test
    fun `nearby transit-friendly place scores high`() {
        val score = scorer.studentCoupleProfileScore("play", rec("街道口小店"),
            place("街道口某店", 1500), DecisionEngineRequest(
                DecisionEnvironmentSnapshot(ZonedDateTime.now(), "", "", "", 30.5, 114.3, "", ""),
                "play", emptyList()
            ))
        assertTrue(score.totalScore > 0)
    }

    @Test
    fun `remote district without transit is heavily penalized`() {
        val score = scorer.studentCoupleProfileScore("play", rec("黄陂某景区"),
            place("黄陂景区", 12000), DecisionEngineRequest(
                DecisionEnvironmentSnapshot(ZonedDateTime.now(), "", "", "", 30.5, 114.3, "", ""),
                "play", emptyList()
            ))
        assertTrue(score.totalScore < -5)
    }

    @Test
    fun `luxury trap gets negative budget score`() {
        val score = scorer.studentCoupleProfileScore("meal", rec("黑珍珠私宴"),
            place("高端餐厅", 1000), DecisionEngineRequest(
                DecisionEnvironmentSnapshot(ZonedDateTime.now(), "", "", "", 30.5, 114.3, "", ""),
                "meal", emptyList()
            ))
        assertTrue(score.budgetScore < 0)
    }

    @Test
    fun `student friendly chain gets positive budget score`() {
        val score = scorer.studentCoupleProfileScore("meal", rec("老乡鸡"),
            place("老乡鸡", 500), DecisionEngineRequest(
                DecisionEnvironmentSnapshot(ZonedDateTime.now(), "", "", "", 30.5, 114.3, "", ""),
                "meal", emptyList()
            ))
        assertTrue(score.budgetScore >= 0)
    }

    // ── POI type reliability ──

    @Test
    fun `fast food has lower reliability score`() {
        val poi = DecisionPoiCandidate("快餐店", "快餐店", "快餐店", "meal", null, "快餐", null, 30.5, 114.3, 500, "500m", null, null)
        val score = scorer.poiTypeReliabilityScore("meal", poi)
        assertTrue(score < 0)
    }

    @Test
    fun `foreign restaurant has higher reliability`() {
        val poi = DecisionPoiCandidate("外国餐厅", "外国餐厅", "外国餐厅", "meal", null, "外国餐厅", null, 30.5, 114.3, 500, "500m", null, null)
        val score = scorer.poiTypeReliabilityScore("meal", poi)
        assertTrue(score >= 0)
    }
}
