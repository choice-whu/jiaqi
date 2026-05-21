package com.example.dateapp.core.model

import java.time.ZoneId

/**
 * Abstraction over city-specific knowledge: geography, transit,
 * food culture, POI quality signals, and emergency fallback data.
 *
 * Implementations are pure data — no Android dependencies.
 */
interface CityKnowledge {
    // ── Identity ──
    val cityName: String         // "武汉"
    val displayName: String      // "武汉市"
    val amapCity: String         // "武汉"
    val timezone: ZoneId         // Asia/Shanghai

    // ── University / campus ──
    val primaryUniversity: String       // "武汉大学"
    val secondaryUniversity: String     // "湖北大学"
    val primaryUniversityShort: String  // "武大"
    val secondaryUniversityShort: String // "湖大"
    val primaryAreaName: String          // "街道口"

    // ── Area classification ──
    fun isCoreArea(text: String): Boolean
    fun coreAreaBonus(text: String): Int
    fun isRemoteDistrict(text: String): Boolean
    fun transitKeywords(): List<String>

    // ── POI quality signals ──
    fun aiAvoidSignals(): List<String>
    fun tripWorthySignals(): List<String>
    fun longPlaySignals(): List<String>
    fun genericPoiTitles(): Set<String>
    fun mallKeywords(): List<String>

    // ── Food knowledge ──
    fun diningAreaBonus(text: String): Int
    fun isSpecialtySnack(text: String): Boolean
    fun isStudentFriendlyChain(text: String): Boolean
    fun isLuxuryTrap(text: String): Boolean

    // ── Emergency / fallback ──
    fun emergencyLocation(): LocationCoordinate
    fun diningCenterLocation(): LocationCoordinate

    // ── Prompt snippets ──
    fun studentProfileDescription(): String
}
