package com.example.dateapp.core.model

import com.example.dateapp.core.model.DecisionWeatherProfile

// ── UI State ──

enum class DecisionSource { LOCAL, AI }

enum class DecisionMode(val category: String, val label: String) {
    MEAL("meal", "餐厅"),
    PLAY("play", "玩乐")
}

data class DecisionCardUiModel(
    val id: String,
    val localWishId: Int? = null,
    val title: String,
    val category: String,
    val locationLabel: String?,
    val routeKeyword: String?,
    val distanceDescription: String?,
    val tag: String?,
    val imageUrl: String?,
    val latitude: Double?,
    val longitude: Double?,
    val source: DecisionSource,
    val sourceLabel: String,
    val momentLabel: String,
    val supportingText: String,
    val contextLine: String? = null
)

data class DecisionUiState(
    val selectedCard: DecisionCardUiModel? = null,
    val availableCount: Int = 0,
    val isAiSearching: Boolean = false,
    val decisionMode: DecisionMode = DecisionMode.PLAY,
    val savedCardIds: Set<String> = emptySet()
)
