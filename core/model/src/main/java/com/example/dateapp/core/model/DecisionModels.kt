package com.example.dateapp.core.model

// ── Decision Engine ──

data class DecisionEngineRequest(
    val environment: DecisionEnvironmentSnapshot,
    val targetCategory: String,
    val avoidNames: List<String>,
    val currentCardName: String? = null,
    val hardAvoidNames: List<String> = emptyList(),
    val nearbyMallName: String? = null,
    val useCandidateBatch: Boolean = false,
    val preferenceProfile: RecommendationPreferenceProfile? = null,
    val recommendationTopic: RecommendationTopic? = null
)

data class DecisionEngineResult(
    val recommendation: AiDecisionRecommendation,
    val resolvedPlace: ResolvedPlace,
    val category: String,
    val environment: DecisionEnvironmentSnapshot,
    val weatherProfile: DecisionWeatherProfile,
    val candidateCount: Int,
    val attemptIndex: Int,
    val rankedCandidates: List<DecisionEngineCandidate>,
    val unresolvableNames: List<String> = emptyList()
)

data class DecisionEngineCandidate(
    val recommendation: AiDecisionRecommendation,
    val resolvedPlace: ResolvedPlace,
    val score: Int
)

data class DecisionWeatherProfile(
    val label: String,
    val isRainy: Boolean,
    val isSevere: Boolean,
    val isHot: Boolean,
    val isCold: Boolean,
    val isFoggy: Boolean,
    val isComfortableOutdoor: Boolean,
    val mealProbabilityAdjustment: Double
)

// ── Candidate Scoring ──

data class PersonalizationScoreBreakdown(
    val score: Int,
    val traits: Set<String>,
    val eventCount: Int
)

data class StudentCoupleScoreBreakdown(
    val transitScore: Int,
    val classicScore: Int,
    val surpriseScore: Int,
    val campusScore: Int,
    val budgetScore: Int
) {
    val totalScore: Int
        get() = transitScore + classicScore + surpriseScore + campusScore + budgetScore
}

// ── Recommendation Topics ──

data class RecommendationTopic(
    val id: String,
    val category: String,
    val label: String,
    val promptHint: String,
    val compactHint: String = promptHint,
    val disallowHours: Set<Int> = emptySet(),
    val baseWeight: Int = 10,
    val traits: Set<String> = emptySet(),
    val outdoorSensitive: Boolean = false,
    val classicRomance: Boolean = false,
    val surpriseBox: Boolean = false,
    val campusDepth: Boolean = false
)

data class RecommendationTopicSelection(
    val topic: RecommendationTopic,
    val weight: Int,
    val candidateCount: Int,
    val cooledTopicCount: Int
)

// ── Preference Profile ──

data class RecommendationPreferenceProfile(
    val category: String,
    val likedTraits: List<String>,
    val dislikedTraits: List<String>,
    val traitScores: Map<String, Int>,
    val eventCount: Int,
    val timeSlot: String? = null
) {
    val isEmpty: Boolean
        get() = likedTraits.isEmpty() && dislikedTraits.isEmpty()

    fun scoreText(
        text: String,
        fallbackCategory: String = category
    ): Int {
        if (isEmpty) {
            return 0
        }

        val traits = RecommendationTraitAnalyzer.extractTraits(
            text = text,
            category = fallbackCategory
        )
        if (traits.isEmpty()) {
            return 0
        }

        return traits.sumOf { trait ->
            (traitScores[trait] ?: 0).coerceIn(-6, 6)
        }.coerceIn(-10, 10)
    }

    fun promptHint(): String? {
        if (isEmpty) {
            return null
        }

        val liked = likedTraits
            .take(3)
            .joinToString(" / ") { RecommendationTraitAnalyzer.labelFor(it) }
        val disliked = dislikedTraits
            .take(3)
            .joinToString(" / ") { RecommendationTraitAnalyzer.labelFor(it) }
        val strengthLabel = when {
            eventCount >= 8 -> "Strong preference"
            eventCount >= 4 -> "Clear preference"
            else -> "Soft preference"
        }
        val timeLabel = timeSlot
            ?.let { RecommendationTraitAnalyzer.labelForTimeSlot(it) }
            ?.takeIf { it.isNotBlank() }

        return buildString {
            if (liked.isNotBlank()) {
                if (timeLabel != null) {
                    append(timeLabel)
                    append(' ')
                }
                append(strengthLabel)
                append(": likes ")
                append(liked)
                append(". ")
            }
            if (disliked.isNotBlank()) {
                append("Choose less often ")
                append(disliked)
                append(".")
            }
        }.trim().takeIf { it.isNotBlank() }
    }
}

// ── Trait Analyzer ──

object RecommendationTraitAnalyzer {
    fun extractTraits(
        text: String,
        category: String
    ): Set<String> {
        val normalizedText = text.lowercase(java.util.Locale.ROOT)
        val traits = linkedSetOf<String>()

        fun hasAny(vararg keywords: String): Boolean = keywords.any(normalizedText::contains)
        fun addIf(trait: String, vararg keywords: String) {
            if (hasAny(*keywords)) {
                traits += trait
            }
        }

        if (category.normalizeCategoryForTraits() == "meal") {
            addIf("hotpot", "火锅", "寿喜锅", "锅物", "海底捞")
            addIf("bbq", "烧烤", "烤肉", "烤串", "烤鱼")
            addIf("coffee", "咖啡", "coffee", "m stand", "星巴克")
            addIf("dessert", "甜品", "蛋糕", "面包", "烘焙", "冰淇淋", "奶茶", "茶饮")
            addIf("student_chain", "老乡鸡", "尊宝", "尊宝比萨", "袁记", "袁记云饺", "塔斯汀", "乡村基")
            addIf("noodle", "面", "粉", "拉面", "热干面", "蔡林记")
            addIf("western", "西餐", "牛排", "披萨", "意面", "brunch", "汉堡")
            addIf("japanese", "日料", "寿司", "拉面", "居酒屋", "一风堂")
            addIf("bar", "酒吧", "小酒馆", "清吧", "bistro")
            addIf("mall", "商场", "广场", "mall", "恒隆", "群光", "万象城", "武商")
            addIf("breakfast", "早餐", "早茶", "豆浆", "包子")
        } else {
            addIf("bookstore", "书店", "书城", "书屋", "西西弗", "卓尔", "德芭")
            addIf("cafe", "咖啡", "coffee", "m stand", "甜品", "奶茶", "茶饮", "下午茶")
            addIf("pet_cafe", "猫咖", "狗咖", "宠物咖", "萌宠", "柯基", "柴犬", "异宠", "兔兔", "荷兰猪")
            addIf("arcade", "电玩", "游戏厅", "汤姆熊", "arcade", "vr", "街机", "主机游戏", "保龄球", "台球", "射箭", "攀岩", "滑冰")
            addIf("boardgame", "密室", "桌游", "剧本杀", "血染钟楼", "推理馆", "逃脱", "沉浸式剧场")
            addIf("craft", "手作", "陶艺", "工坊", "香薰", "diy", "创意工坊", "tufting", "银饰")
            addIf("photo_studio", "写真", "自拍", "大头贴", "拍立得", "胶片", "照相馆", "摄影馆")
            addIf("small_shop", "小店", "买手", "主理人", "生活方式", "潮玩", "盲盒", "玩具", "唱片", "黑胶", "中古", "文创")
            addIf("mall", "商场", "购物中心", "广场", "mall", "恒隆", "群光", "万象城", "武商", "武汉天地")
            addIf("museum", "博物馆", "博物院", "纪念馆")
            addIf("gallery", "美术馆", "艺术中心", "画廊", "展览", "艺术馆")
            addIf("park", "公园", "绿道", "园博园", "植物园")
            addIf("riverside", "江滩", "江边", "湖边", "东湖", "汉口江滩")
            addIf("historic", "寺", "黄鹤楼", "古德寺", "晴川阁", "巴公房子", "历史", "老街")
            addIf("live", "livehouse", "剧场", "剧院", "演出", "电影", "影院")
            addIf("market", "市集", "集市", "夜市", "街区", "步行街")
        }

        if ("pet_cafe" in traits) {
            traits.remove("cafe")
            traits.remove("small_shop")
        }
        if ("photo_studio" in traits) {
            traits.remove("small_shop")
        }
        if ("student_chain" in traits) {
            traits.remove("western")
            traits.remove("noodle")
        }

        return traits
    }

    fun labelFor(trait: String): String {
        return when (trait) {
            "hotpot" -> "火锅/锅物"
            "bbq" -> "烧烤/烤肉"
            "coffee" -> "咖啡"
            "dessert" -> "甜品/茶饮"
            "student_chain" -> "学生友好连锁"
            "noodle" -> "面食小吃"
            "western" -> "西餐/Brunch"
            "japanese" -> "日料"
            "bar" -> "小酒馆"
            "mall" -> "商场内具体去处"
            "breakfast" -> "早餐"
            "bookstore" -> "书店"
            "cafe" -> "咖啡甜品"
            "pet_cafe" -> "猫咖狗咖"
            "arcade" -> "电玩互动"
            "boardgame" -> "桌游密室"
            "craft" -> "手作工坊"
            "photo_studio" -> "写真自拍"
            "small_shop" -> "主理人小店"
            "museum" -> "博物馆"
            "gallery" -> "展览/美术馆"
            "park" -> "公园绿道"
            "riverside" -> "江滩湖边"
            "historic" -> "历史地标"
            "live" -> "演出影院"
            "market" -> "市集街区"
            else -> trait
        }
    }

    fun timeSlotForHour(hour: Int): String {
        return when (hour.coerceIn(0, 23)) {
            in 5..10 -> "morning"
            in 11..13 -> "midday"
            in 14..17 -> "afternoon"
            in 18..22 -> "evening"
            else -> "late_night"
        }
    }

    fun labelForTimeSlot(timeSlot: String): String {
        return when (timeSlot) {
            "morning" -> "Morning"
            "midday" -> "Lunch-time"
            "afternoon" -> "Afternoon"
            "evening" -> "Evening"
            "late_night" -> "Late-night"
            else -> ""
        }
    }

    private fun String.normalizeCategoryForTraits(): String {
        return when (trim().lowercase(java.util.Locale.ROOT)) {
            "meal" -> "meal"
            "play" -> "play"
            else -> "play"
        }
    }
}
