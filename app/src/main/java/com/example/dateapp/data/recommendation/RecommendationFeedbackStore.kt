package com.example.dateapp.data.recommendation
import com.example.dateapp.core.model.CityKnowledge
import com.example.dateapp.core.model.RecommendationTraitAnalyzer

import com.example.dateapp.core.model.RecommendationPreferenceProfile
import android.content.Context
import com.example.dateapp.ui.decision.NameTrackerStore
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class RecommendationFeedbackStore(
    context: Context,
    private val cityKnowledge: com.example.dateapp.core.model.CityKnowledge
) : NameTrackerStore {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    override fun dislikedNames(): List<String> {
        return readList(KEY_DISLIKED_NAMES)
            .filter { it.isNotBlank() }
            .takeLast(MAX_DISLIKED_NAMES)
    }

    override fun recentRecommendedNames(): List<String> {
        val cutoff = System.currentTimeMillis() - RECENT_RECOMMENDATION_COOLDOWN_MS
        val recentEvents = readList(KEY_RECENT_RECOMMENDATIONS)
            .mapNotNull(::parseTitleEvent)
            .filter { event -> event.timestamp >= cutoff }

        if (recentEvents.size != readList(KEY_RECENT_RECOMMENDATIONS).size) {
            prefs.edit()
                .putString(
                    KEY_RECENT_RECOMMENDATIONS,
                    recentEvents
                        .map { "${it.timestamp}|${it.title}" }
                        .joinToString(LIST_SEPARATOR)
                )
                .apply()
        }

        return recentEvents
            .map { it.title }
            .takeLast(MAX_RECENT_RECOMMENDATIONS)
    }

    fun recentCategoryDislikeCount(category: String): Int {
        val normalizedCategory = category.normalizeCategory()
        val cutoff = System.currentTimeMillis() - CATEGORY_MEMORY_MS
        return readList(KEY_CATEGORY_EVENTS)
            .mapNotNull(::parseCategoryEvent)
            .count { event ->
                event.category == normalizedCategory && event.timestamp >= cutoff
            }
    }

    fun preferenceProfile(
        category: String,
        hour: Int? = null
    ): RecommendationPreferenceProfile {
        val normalizedCategory = category.normalizeCategory()
        val targetTimeSlot = hour?.let(RecommendationTraitAnalyzer::timeSlotForHour)
        val cutoff = System.currentTimeMillis() - PREFERENCE_MEMORY_MS
        val events = readList(KEY_PREFERENCE_EVENTS)
            .mapNotNull(::parsePreferenceEvent)
            .filter { event ->
                event.category == normalizedCategory &&
                    event.timestamp >= cutoff
            }

        val traitScores = mutableMapOf<String, Int>()
        events.forEach { event ->
            val actionWeight = when (event.action) {
                ACTION_SAVE -> 5
                ACTION_NAVIGATE -> 6
                ACTION_EXTERNAL_SEARCH -> 3
                ACTION_NOT_INTERESTED -> -6
                else -> 0
            }
            if (actionWeight == 0) {
                return@forEach
            }

            val recencyMultiplier = recencyMultiplier(
                ageMillis = System.currentTimeMillis() - event.timestamp
            )
            val timeMultiplier = targetTimeSlot
                ?.let { timeSlotMultiplier(it, event.timestamp) }
                ?: 1.0
            val weightedAction = (actionWeight * recencyMultiplier * timeMultiplier)
                .roundToInt()
                .coerceIn(-9, 9)
            if (weightedAction == 0) {
                return@forEach
            }

            RecommendationTraitAnalyzer.extractTraits(
                text = listOf(event.title, event.tag).joinToString(" "),
                category = event.category
            ).forEach { trait ->
                traitScores[trait] = (traitScores[trait] ?: 0) + weightedAction
            }
        }

        val likedTraits = traitScores
            .filterValues { it >= POSITIVE_TRAIT_THRESHOLD }
            .entries
            .sortedByDescending { it.value }
            .map { it.key }
        val dislikedTraits = traitScores
            .filterValues { it <= NEGATIVE_TRAIT_THRESHOLD }
            .entries
            .sortedBy { it.value }
            .map { it.key }

        return RecommendationPreferenceProfile(
            category = normalizedCategory,
            likedTraits = likedTraits,
            dislikedTraits = dislikedTraits,
            traitScores = traitScores,
            eventCount = events.size,
            timeSlot = targetTimeSlot
        )
    }

    fun recordNotInterested(
        title: String,
        category: String,
        tag: String? = null
    ) {
        val cleanTitle = title.cleanFeedbackText()
        if (cleanTitle.isBlank()) {
            return
        }

        val normalizedCategory = category.normalizeCategory()
        val names = (readList(KEY_DISLIKED_NAMES)
            .filterNot { it.equals(cleanTitle, ignoreCase = true) } + cleanTitle)
            .takeLast(MAX_DISLIKED_NAMES)

        val cutoff = System.currentTimeMillis() - CATEGORY_MEMORY_MS
        val categoryEvents = (readList(KEY_CATEGORY_EVENTS)
            .mapNotNull(::parseCategoryEvent)
            .filter { it.timestamp >= cutoff }
            .map { "${it.timestamp}|${it.category}" } +
            "${System.currentTimeMillis()}|$normalizedCategory")
            .takeLast(MAX_CATEGORY_EVENTS)

        prefs.edit()
            .putString(KEY_DISLIKED_NAMES, names.joinToString(LIST_SEPARATOR))
            .putString(KEY_CATEGORY_EVENTS, categoryEvents.joinToString(LIST_SEPARATOR))
            .apply()

        recordPreferenceEvent(
            title = cleanTitle,
            category = normalizedCategory,
            tag = tag,
            action = ACTION_NOT_INTERESTED
        )
    }

    private fun recencyMultiplier(ageMillis: Long): Double {
        val ageDays = (ageMillis / DAY_MILLIS.toDouble()).coerceAtLeast(0.0)
        return when {
            ageDays <= 1.0 -> 1.25
            ageDays <= 3.0 -> 1.15
            ageDays <= 7.0 -> 1.0
            ageDays <= 14.0 -> 0.85
            ageDays <= 30.0 -> 0.7
            else -> 0.55
        }
    }

    private fun timeSlotMultiplier(
        targetTimeSlot: String,
        eventTimestamp: Long
    ): Double {
        val eventTimeSlot = eventTimeSlot(eventTimestamp)
        val distance = abs(
            TIME_SLOT_ORDER.indexOf(targetTimeSlot) - TIME_SLOT_ORDER.indexOf(eventTimeSlot)
        )
        return when {
            eventTimeSlot == targetTimeSlot -> 1.35
            distance == 1 -> 0.85
            else -> 0.55
        }
    }

    private fun eventTimeSlot(timestamp: Long): String {
        val hour = Instant
            .ofEpochMilli(timestamp)
            .atZone(appZoneId)
            .hour
        return RecommendationTraitAnalyzer.timeSlotForHour(hour)
    }

    fun recordPositiveFeedback(
        title: String,
        category: String,
        tag: String?,
        action: String
    ) {
        val normalizedAction = when (action) {
            ACTION_SAVE, ACTION_NAVIGATE, ACTION_EXTERNAL_SEARCH -> action
            else -> return
        }
        recordPreferenceEvent(
            title = title,
            category = category.normalizeCategory(),
            tag = tag,
            action = normalizedAction
        )
    }

    override fun recordRecommended(title: String) {
        val cleanTitle = title.cleanFeedbackText()
        if (cleanTitle.isBlank()) {
            return
        }

        val cutoff = System.currentTimeMillis() - RECENT_RECOMMENDATION_COOLDOWN_MS
        val recentEvents = (readList(KEY_RECENT_RECOMMENDATIONS)
            .mapNotNull(::parseTitleEvent)
            .filter { event ->
                event.timestamp >= cutoff &&
                    !event.title.equals(cleanTitle, ignoreCase = true)
            }
            .map { "${it.timestamp}|${it.title}" } +
            "${System.currentTimeMillis()}|$cleanTitle")
            .takeLast(MAX_RECENT_RECOMMENDATIONS)

        prefs.edit()
            .putString(KEY_RECENT_RECOMMENDATIONS, recentEvents.joinToString(LIST_SEPARATOR))
            .apply()
    }

    private fun readList(key: String): List<String> {
        return prefs.getString(key, null)
            ?.split(LIST_SEPARATOR)
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
    }

    private fun recordPreferenceEvent(
        title: String,
        category: String,
        tag: String?,
        action: String
    ) {
        val cleanTitle = title.cleanFeedbackText()
        if (cleanTitle.isBlank()) {
            return
        }

        val timestamp = System.currentTimeMillis()
        val cutoff = timestamp - PREFERENCE_MEMORY_MS
        val keptEvents = readList(KEY_PREFERENCE_EVENTS)
            .mapNotNull(::parsePreferenceEvent)
            .filter { it.timestamp >= cutoff }
            .map(::serializePreferenceEvent)

        val newEvent = serializePreferenceEvent(
            PreferenceEvent(
                timestamp = timestamp,
                category = category.normalizeCategory(),
                action = action,
                title = cleanTitle,
                tag = tag?.cleanFeedbackText().orEmpty()
            )
        )

        prefs.edit()
            .putString(
                KEY_PREFERENCE_EVENTS,
                (keptEvents + newEvent)
                    .takeLast(MAX_PREFERENCE_EVENTS)
                    .joinToString(LIST_SEPARATOR)
            )
            .apply()
    }

    private fun parseCategoryEvent(raw: String): CategoryEvent? {
        val parts = raw.split("|")
        if (parts.size != 2) {
            return null
        }

        val timestamp = parts[0].toLongOrNull() ?: return null
        return CategoryEvent(
            timestamp = timestamp,
            category = parts[1].normalizeCategory()
        )
    }

    private fun parseTitleEvent(raw: String): TitleEvent? {
        val separatorIndex = raw.indexOf('|')
        if (separatorIndex <= 0 || separatorIndex >= raw.lastIndex) {
            return null
        }

        val timestamp = raw.substring(0, separatorIndex).toLongOrNull() ?: return null
        val title = raw.substring(separatorIndex + 1).cleanFeedbackText()
        if (title.isBlank()) {
            return null
        }

        return TitleEvent(
            timestamp = timestamp,
            title = title
        )
    }

    private fun parsePreferenceEvent(raw: String): PreferenceEvent? {
        val parts = raw.split("|", limit = 5)
        if (parts.size != 5) {
            return null
        }

        return PreferenceEvent(
            timestamp = parts[0].toLongOrNull() ?: return null,
            category = parts[1].normalizeCategory(),
            action = parts[2].trim(),
            title = parts[3].decodePreferenceField().cleanFeedbackText(),
            tag = parts[4].decodePreferenceField().cleanFeedbackText()
        )
    }

    private fun serializePreferenceEvent(event: PreferenceEvent): String {
        return listOf(
            event.timestamp.toString(),
            event.category.normalizeCategory(),
            event.action,
            event.title.encodePreferenceField(),
            event.tag.encodePreferenceField()
        ).joinToString("|")
    }

    private fun String.cleanFeedbackText(): String {
        return trim()
            .replace('\n', ' ')
            .replace('\r', ' ')
            .take(MAX_TITLE_LENGTH)
    }

    private fun String.normalizeCategory(): String {
        return when (trim().lowercase()) {
            "meal" -> "meal"
            "play" -> "play"
            else -> "play"
        }
    }

    private data class CategoryEvent(
        val timestamp: Long,
        val category: String
    )

    private data class TitleEvent(
        val timestamp: Long,
        val title: String
    )

    private data class PreferenceEvent(
        val timestamp: Long,
        val category: String,
        val action: String,
        val title: String,
        val tag: String
    )

    private fun String.encodePreferenceField(): String {
        return cleanFeedbackText()
            .replace("|", " ")
    }

    private fun String.decodePreferenceField(): String = this

    companion object {
        const val PREFS_NAME = "recommendation_feedback"
        const val KEY_DISLIKED_NAMES = "disliked_names"
        const val KEY_CATEGORY_EVENTS = "category_events"
        const val KEY_RECENT_RECOMMENDATIONS = "recent_recommendations"
        const val KEY_PREFERENCE_EVENTS = "preference_events"
        const val LIST_SEPARATOR = "\n"
        const val MAX_DISLIKED_NAMES = 48
        const val MAX_CATEGORY_EVENTS = 80
        const val MAX_RECENT_RECOMMENDATIONS = 36
        const val MAX_PREFERENCE_EVENTS = 160
        const val MAX_TITLE_LENGTH = 80
        const val CATEGORY_MEMORY_MS = 14L * 24L * 60L * 60L * 1000L
        const val PREFERENCE_MEMORY_MS = 30L * 24L * 60L * 60L * 1000L
        const val RECENT_RECOMMENDATION_COOLDOWN_MS = 2L * 60L * 60L * 1000L
        const val ACTION_SAVE = "save"
        const val ACTION_NAVIGATE = "navigate"
        const val ACTION_EXTERNAL_SEARCH = "external_search"
        const val ACTION_NOT_INTERESTED = "not_interested"
        private const val DAY_MILLIS = 24L * 60L * 60L * 1000L
        private const val POSITIVE_TRAIT_THRESHOLD = 4
        private const val NEGATIVE_TRAIT_THRESHOLD = -4
        private val TIME_SLOT_ORDER = listOf("morning", "midday", "afternoon", "evening", "late_night")
    }

    private val appZoneId = cityKnowledge.timezone
}
