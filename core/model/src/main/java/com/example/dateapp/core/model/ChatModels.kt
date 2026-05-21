package com.example.dateapp.core.model

import com.google.gson.annotations.SerializedName

// ── AI Chat API ──

data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val temperature: Double = 0.08,
    @SerializedName("presence_penalty")
    val presencePenalty: Double? = null,
    @SerializedName("max_tokens")
    val maxTokens: Int? = null,
    @SerializedName("max_completion_tokens")
    val maxCompletionTokens: Int? = null,
    @SerializedName("reasoning_effort")
    val reasoningEffort: String? = null,
    @SerializedName("response_format")
    val responseFormat: ChatResponseFormat? = null,
    val thinking: ChatThinkingConfig? = null,
    val stream: Boolean = false
)

data class ChatResponseFormat(val type: String)

data class ChatThinkingConfig(val type: String)

data class ChatMessage(val role: String, val content: String)

data class ChatResponse(
    val id: String? = null,
    val choices: List<ChatChoice> = emptyList()
)

data class ChatChoice(
    val index: Int? = null,
    val message: ChatMessage? = null,
    @SerializedName("finish_reason")
    val finishReason: String? = null
)

// ── Wish Parsing ──

data class ParsedWish(
    val title: String,
    val category: String,
    val locationKeyword: String?
)

data class ParsedWishDto(
    val title: String? = null,
    val category: String? = null,
    @SerializedName("location_keyword")
    val locationKeyword: String? = null
)

// ── AI Decision Recommendation ──

data class AiDecisionRecommendation(
    val name: String,
    val amapSearchKeyword: String?,
    val imageUrl: String?,
    val distanceDescription: String?,
    val tag: String?,
    val intro: String?
)

data class AiDecisionRecommendationDto(
    val name: String? = null,
    @SerializedName("display_name")
    val displayName: String? = null,
    @SerializedName("amap_search_keyword")
    val amapSearchKeyword: String? = null,
    @SerializedName("image_url")
    val imageUrl: String? = null,
    @SerializedName("distance_desc")
    val distanceDescription: String? = null,
    val tag: String? = null,
    val intro: String? = null
)

data class AiDecisionRecommendationsDto(
    val candidates: List<AiDecisionRecommendationDto>? = null
)

// ── AI internal types ──

data class AiPoiChoice(
    val index: Int,
    val tag: String?,
    val intro: String?,
    val reason: String?
)
