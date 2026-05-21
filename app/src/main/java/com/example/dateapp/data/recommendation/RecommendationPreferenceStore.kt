package com.example.dateapp.data.recommendation

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "recommendation_prefs")

/**
 * DataStore-backed preference store (migration target).
 * Currently parallel to [RecommendationFeedbackStore]; will replace it once verified.
 */
class RecommendationPreferenceStore(context: Context) {

    private val dataStore = context.applicationContext.dataStore

    companion object Keys {
        val KEY_DISLIKED_NAMES = stringPreferencesKey("disliked_names")
        val KEY_RECENT_RECOMMENDATIONS = stringPreferencesKey("recent_recommendations")
        val KEY_PREFERENCE_EVENTS = stringPreferencesKey("preference_events")
        val KEY_CATEGORY_EVENTS = stringPreferencesKey("category_events")
        val KEY_EVENT_COUNT_MEAL = intPreferencesKey("event_count_meal")
        val KEY_EVENT_COUNT_PLAY = intPreferencesKey("event_count_play")
        val KEY_LAST_CLEANUP_MS = longPreferencesKey("last_cleanup_ms")
    }

    val dislikedNames: Flow<List<String>> = dataStore.data.map { prefs ->
        prefs[Keys.KEY_DISLIKED_NAMES]
            ?.split("\n")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
    }

    val recentRecommendations: Flow<List<String>> = dataStore.data.map { prefs ->
        prefs[Keys.KEY_RECENT_RECOMMENDATIONS]
            ?.split("\n")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
    }

    val preferenceEvents: Flow<List<String>> = dataStore.data.map { prefs ->
        prefs[Keys.KEY_PREFERENCE_EVENTS]
            ?.split("\n")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
    }
}
