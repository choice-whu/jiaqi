package com.example.dateapp.backend.services

import com.example.dateapp.backend.config.AppConfig
import com.example.dateapp.core.domain.DecisionCandidateScorer
import com.example.dateapp.core.domain.DecisionNameMatcher
import com.example.dateapp.core.domain.DecisionPlacePolicy
import com.example.dateapp.core.domain.RecommendationTopicProvider
import com.example.dateapp.core.model.*
import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import org.slf4j.LoggerFactory
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.*

class RecommendService(
    private val aiChatService: AiChatService,
    private val amapService: AmapHttpService,
    private val weatherService: WeatherService,
    private val cityKnowledge: CityKnowledge = WuhanKnowledge(),
    private val gson: Gson = Gson()
) {
    private val logger = LoggerFactory.getLogger(RecommendService::class.java)
    private val placePolicy = DecisionPlacePolicy(cityKnowledge)
    private val scorer = DecisionCandidateScorer(placePolicy, cityKnowledge)
    private val topicProvider = RecommendationTopicProvider(cityKnowledge)
    private val jsonParser = JsonParser()

    data class RecommendRequest(
        val category: String,       // "meal" or "play"
        val lat: Double,
        val lng: Double,
        val time: String? = null,   // ISO-8601; defaults to now
        val avoidNames: List<String> = emptyList(),
        val topicId: String? = null
    )

    data class RecommendResponse(
        val card: CardResult?,
        val candidates: List<CardResult>,
        val traceId: String,
        val environment: EnvironmentInfo
    )

    data class CardResult(
        val displayName: String,
        val tag: String?,
        val intro: String?,
        val distanceLabel: String,
        val distanceMeters: Int,
        val lat: Double,
        val lng: Double,
        val source: String
    )

    data class EnvironmentInfo(
        val time: String,
        val weather: String,
        val locationLabel: String
    )

    suspend fun recommend(request: RecommendRequest): RecommendResponse {
        val traceId = generateTraceId()
        val now = request.time?.let { ZonedDateTime.parse(it) }
            ?: ZonedDateTime.now(cityKnowledge.timezone)
        val timeLabel = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

        // 1. Weather
        val weather = weatherService.getCurrentWeather(request.lat, request.lng)
        val envSnapshot = DecisionEnvironmentSnapshot(
            currentTime = now,
            currentTimeLabel = timeLabel,
            weatherCondition = weather.description,
            userLocationLabel = "%.4f,%.4f".format(request.lat, request.lng),
            latitude = request.lat,
            longitude = request.lng,
            locationSource = "gps",
            weatherSource = "open-meteo"
        )

        logger.info("recommend trace={} category={} lat={} lng={} weather={}", traceId, request.category, request.lat, request.lng, weather.description)

        // 2. Pick topic
        val topic = topicProvider.pickTopic(
            category = request.category,
            recentTopicIds = emptyList(),
            hour = now.hour,
            weatherCondition = weather.description,
            preferenceProfile = null
        )

        // 3. Search POIs via AMap HTTP
        val poiCandidates = searchPoiCandidates(
            category = request.category,
            topic = topic,
            lat = request.lat,
            lng = request.lng,
            avoidNames = request.avoidNames
        )

        if (poiCandidates.isEmpty()) {
            logger.warn("recommend trace={} no_pois", traceId)
            return RecommendResponse(
                card = null,
                candidates = emptyList(),
                traceId = traceId,
                environment = EnvironmentInfo(timeLabel, weather.description, "%.4f,%.4f".format(request.lat, request.lng))
            )
        }

        // 4. Score locally with shared domain logic
        val weatherProfile = buildWeatherProfile(weather.description)
        val scoredCandidates = poiCandidates.mapNotNull { poi ->
            val rec = poi.toRecommendation()
            scoreCandidate(rec, poi, request.category, envSnapshot, weatherProfile, request.avoidNames)
        }.sortedByDescending { it.first }

        if (scoredCandidates.isEmpty()) {
            return RecommendResponse(null, emptyList(), traceId, EnvironmentInfo(timeLabel, weather.description, "%.4f,%.4f".format(request.lat, request.lng)))
        }

        // 5. AI choice from top candidates
        val topForAi = scoredCandidates.take(5).map { it.second }
        val aiChoice = if (topForAi.size > 1) {
            chooseWithAi(topForAi, request.category, envSnapshot, topic, request.avoidNames)
        } else null

        // 6. AI polish on selected
        val selectedPoi = aiChoice ?: topForAi.first()
        val polished = polishWithAi(selectedPoi, request.category, envSnapshot, topic)

        val card = CardResult(
            displayName = selectedPoi.displayName,
            tag = polished?.tag ?: selectedPoi.tag,
            intro = polished?.intro ?: selectedPoi.fallbackIntro(request.category),
            distanceLabel = selectedPoi.distanceLabel,
            distanceMeters = selectedPoi.directDistanceMeters,
            lat = selectedPoi.latitude,
            lng = selectedPoi.longitude,
            source = "amap_http"
        )

        val candidateCards = scoredCandidates.take(3).map { (_, poi) ->
            CardResult(poi.displayName, poi.tag, poi.fallbackIntro(request.category), poi.distanceLabel, poi.directDistanceMeters, poi.latitude, poi.longitude, "amap_http")
        }

        logger.info("recommend trace={} selected={} distance={} candidates={}", traceId, card.displayName, card.distanceLabel, scoredCandidates.size)

        return RecommendResponse(card, candidateCards, traceId, EnvironmentInfo(timeLabel, weather.description, "%.4f,%.4f".format(request.lat, request.lng)))
    }

    private suspend fun searchPoiCandidates(
        category: String, topic: RecommendationTopic, lat: Double, lng: Double,
        avoidNames: List<String>
    ): List<DecisionPoiCandidate> {
        val queries = buildPoiQueries(category, topic)
        val radius = if (category == "meal") 4_500 else 18_000
        val allPois = mutableListOf<DecisionPoiCandidate>()

        for (query in queries) {
            val result = amapService.placeTextSearch(
                keywords = query,
                city = cityKnowledge.amapCity,
                offset = 10
            )
            result.pois?.forEach { poi ->
                val name = poi.name?.trim().orEmpty()
                if (name.isBlank() || name.length < 2) return@forEach
                if (isGenericName(name)) return@forEach
                if (cityKnowledge.aiAvoidSignals().any { name.contains(it) }) return@forEach

                val (poiLat, poiLng) = parseLocation(poi.location) ?: return@forEach
                val dist = haversineMeters(requestLat = lat, requestLng = lng, poiLat = poiLat, poiLng = poiLng)
                val maxDist = if (category == "meal") 4_200 else 28_000
                if (dist > maxDist) return@forEach

                allPois.add(DecisionPoiCandidate(
                    displayName = name,
                    routeLabel = "$name · ${poi.address.orEmpty()}",
                    routeKeyword = name,
                    category = category,
                    tag = inferTag(name, poi.type, category),
                    typeDescription = poi.type,
                    address = poi.address,
                    latitude = poiLat, longitude = poiLng,
                    isOpenNow = null, openingHours = null,
                    directDistanceMeters = dist,
                    distanceLabel = formatDistance(dist)
                ))
            }
        }

        return allPois.distinctBy { it.displayName }.take(8)
    }

    private fun scoreCandidate(
        rec: AiDecisionRecommendation, poi: DecisionPoiCandidate,
        category: String, env: DecisionEnvironmentSnapshot,
        weather: DecisionWeatherProfile, avoidNames: List<String>
    ): Pair<Int, DecisionPoiCandidate>? {
        // Skip invalid/repeated names
        val name = rec.name.trim()
        if (name.length < 2) return null
        if (avoidNames.any { DecisionNameMatcher.isSimilarPlaceName(name, it) }) return null

        val timeScore = scorer.timeSuitability(rec, category, env.currentTime.hour)
        if (timeScore < 0) return null

        val weatherScore = scorer.weatherSuitability(rec, category, weather)
        if (weatherScore < -1) return null

        val resolved = ResolvedPlace(
            displayName = poi.routeLabel, routeKeyword = poi.routeKeyword,
            latitude = poi.latitude, longitude = poi.longitude,
            directDistanceMeters = poi.directDistanceMeters, distanceLabel = poi.distanceLabel,
            confidence = PlaceConfidence.HIGH, source = "amap_http",
            isSuspiciousDistanceMismatch = false
        )

        val base = scorer.buildBaseScore(timeScore, weatherScore, resolved, category)
        val personal = scorer.personalizationScore(rec, resolved, category, null, poi.typeDescription)
        val area = scorer.diningAreaPreferenceScore(category, resolved)
        val poiType = scorer.poiTypeReliabilityScore(category, poi)
        val appeal = scorer.dateAppealScore(category, rec, resolved)
        val student = scorer.studentCoupleProfileScore(category, rec, resolved, DecisionEngineRequest(
            environment = env, targetCategory = category, avoidNames = avoidNames
        ))

        val final = base + personal.score + area + poiType + appeal + student.totalScore
        return final to poi
    }

    private suspend fun chooseWithAi(
        candidates: List<DecisionPoiCandidate>, category: String,
        env: DecisionEnvironmentSnapshot, topic: RecommendationTopic,
        avoidNames: List<String>
    ): DecisionPoiCandidate? {
        if (candidates.size <= 1) return null

        val candidateList = candidates.take(5).mapIndexed { i, poi ->
            "$i. name=${poi.displayName}; type=${poi.typeDescription.orEmpty()}; address=${poi.address.orEmpty()}; distance=${poi.distanceLabel}"
        }.joinToString("\n")

        val prompt = """
Task: choose the single best real POI for a ${cityKnowledge.cityName} couple.
Category: ${if (category == "meal") "meal" else "play"}
Time: ${env.currentTimeLabel}
Weather: ${env.weatherCondition}
Topic: ${topic.label}. ${topic.compactHint}
Avoid: ${avoidNames.takeLast(6).joinToString(" | ").ifBlank { "none" }}

Verified AMap candidates:
$candidateList

Rules: Pick one by index. Return JSON: {"index":0,"tag":"","intro":"","reason":""}
tag <= 4 Chinese chars. intro <= 18 Chinese chars. No markdown.
""".trimIndent()

        val json = aiChatService.requestJsonContent(AiChatServiceRequest(
            systemPrompt = "You are Jiaqi's date recommendation brain. Choose from verified AMap POI candidates only. Return JSON: {\"index\":0,\"tag\":\"\",\"intro\":\"\",\"reason\":\"\"}",
            prompt = prompt, maxCompletionTokens = 96, temperature = 0.4
        ))

        val root = jsonParser.parse(json).asJsonObject
        val index = root.get("index")?.asInt ?: return null
        return candidates.getOrNull(index)
    }

    private suspend fun polishWithAi(
        poi: DecisionPoiCandidate, category: String,
        env: DecisionEnvironmentSnapshot, topic: RecommendationTopic
    ): AiDecisionRecommendation? {
        val prompt = """
真实高德 POI 已确定：${poi.displayName}
类型：${poi.typeDescription.orEmpty()}
地址：${poi.address.orEmpty()}
距离：${poi.distanceLabel}
当前：${env.currentTimeLabel}，${env.weatherCondition}
类别：${if (category == "meal") "餐饮" else "玩乐"}
主题：${topic.label}

请写 tag（<=4字）和 intro（10-24字）。返回 JSON：{"tag":"","intro":""}
""".trimIndent()

        return try {
            val json = aiChatService.requestJsonContent(AiChatServiceRequest(
                systemPrompt = "You write concise warm Chinese copy for a real AMap POI. Return JSON: {\"tag\":\"\",\"intro\":\"\"}",
                prompt = prompt, maxCompletionTokens = 70, temperature = 0.32
            ))
            val dto = gson.fromJson(json, AiDecisionRecommendationDto::class.java)
            dto?.let { AiDecisionRecommendation(name = poi.displayName, amapSearchKeyword = poi.routeKeyword, imageUrl = null, distanceDescription = poi.distanceLabel, tag = it.tag, intro = it.intro) }
        } catch (e: Exception) {
            logger.warn("polish failed: ${e.message}")
            null
        }
    }

    // ── Helpers ──

    private fun buildPoiQueries(category: String, topic: RecommendationTopic): List<String> {
        val base = when (topic.id) {
            "craft_workshop" -> listOf("DIY手作", "手工DIY", "手作体验")
            "pottery_diy" -> listOf("陶艺DIY", "陶艺手作")
            "tufting_diy" -> listOf("tufting", "簇绒DIY")
            "silver_fragrance_diy" -> listOf("银饰DIY", "香薰DIY", "调香体验")
            "baking_diy" -> listOf("烘焙DIY", "蛋糕DIY")
            "pet_cafe" -> listOf("猫咖", "狗咖", "撸猫")
            "indoor_sport" -> listOf("射箭馆", "攀岩馆", "保龄球", "室内运动")
            "retro_arcade" -> listOf("电玩城", "街机", "游戏厅")
            "boardgame_escape" -> listOf("桌游", "密室逃脱", "剧本杀")
            "art_exhibition" -> listOf("艺术展", "美术展")
            "small_gallery" -> listOf("画廊", "艺术空间")
            "vintage_photo" -> listOf("写真馆", "自拍馆", "大头贴")
            "vintage_record_shop" -> listOf("唱片店", "黑胶", "中古店")
            "toy_blindbox_shop" -> listOf("潮玩", "盲盒", "玩具店")
            "lifestyle_boutique" -> listOf("买手店", "主理人店", "生活方式店")
            "riverside_walk" -> listOf("江滩", "码头", "江边步道")
            "lakeside_walk" -> listOf("湖边栈道", "绿道", "东湖绿道")
            "small_park_corner" -> listOf("公园", "花园", "口袋公园")
            "foreign_food" -> listOf("泰餐", "越南粉", "东南亚菜", "印度菜")
            "japanese_korean" -> listOf("日料", "寿司", "韩餐", "韩式烤肉")
            "western_brunch" -> listOf("西餐", "brunch", "汉堡", "披萨")
            "hotpot_bbq" -> listOf("火锅", "烤肉", "烧烤")
            "dessert_coffee" -> listOf("咖啡店", "甜品店", "面包店")
            "local_snack" -> listOf("热干面", "豆皮", "汤包", "牛肉粉")
            "late_supper" -> listOf("宵夜", "烧烤", "砂锅")
            "claypot_homecooking" -> listOf("砂锅", "私房菜", "家常菜")
            "student_friendly_chain" -> listOf("老乡鸡", "尊宝比萨", "袁记云饺", "塔斯汀")
            "light_food" -> listOf("轻食", "沙拉", "茶馆")
            "talkshow_small_theater" -> listOf("脱口秀", "小剧场", "喜剧")
            "city_viewpoint" -> listOf("观景台", "城市阳台", "日落观赏")
            "historic_architecture" -> listOf("老租界", "近代建筑", "黎黄陂路")
            "garden_plants" -> listOf("花市", "花卉市场", "植物园")
            "old_street_corner" -> listOf("老街", "里份", "文创小店")
            "public_art" -> listOf("公共艺术", "雕塑", "艺术装置")
            "non_hot_museum" -> listOf("博物馆", "纪念馆", "专题展馆")
            "temple_heritage" -> listOf("寺庙", "古迹", "教堂")
            "bistro_bar" -> listOf("bistro", "小酒馆", "精酿餐吧")
            "snack_street" -> listOf("小吃", "小吃店", "特色小吃")
            else -> if (category == "meal") listOf("餐厅", "美食", "咖啡", "甜品")
                    else listOf("景点", "展览", "手作", "电玩城", "咖啡", "公园")
        }
        return (listOf(topic.label) + base).distinct().filter { it.length >= 2 }
    }

    private fun buildWeatherProfile(desc: String): DecisionWeatherProfile {
        val temp = Regex("(-?\\d+(?:\\.\\d+)?)").find(desc)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        val rainy = desc.contains("雨") || desc.contains("rain", ignoreCase = true)
        val severe = desc.contains("强") || desc.contains("冻") || desc.contains("雷") || desc.contains("雪") || desc.contains("snow", ignoreCase = true)
        val foggy = desc.contains("雾")
        val hot = temp?.let { it >= 30.0 } ?: desc.contains("热")
        val cold = temp?.let { it <= 12.0 } ?: desc.contains("冷")
        val outdoor = !rainy && !severe && !foggy && !hot && !cold && (desc.contains("晴") || desc.contains("多云"))
        val adj = when { severe -> 0.10; rainy || hot || cold -> 0.04; foggy -> 0.02; outdoor -> -0.18; else -> 0.0 }
        return DecisionWeatherProfile(
            label = when { severe -> "severe"; rainy -> "rainy"; hot -> "hot"; cold -> "cold"; foggy -> "foggy"; outdoor -> "outdoor_friendly"; else -> "neutral" },
            isRainy = rainy, isSevere = severe, isHot = hot, isCold = cold, isFoggy = foggy,
            isComfortableOutdoor = outdoor, mealProbabilityAdjustment = adj
        )
    }

    private fun isGenericName(name: String): Boolean {
        val n = name.trim()
        return n.length < 2 || cityKnowledge.genericPoiTitles().any { it == n } ||
            listOf("休息亭", "凉亭", "纪念林", "公厕", "厕所", "洗手间", "停车场", "管理处").any { n.contains(it) }
    }

    private fun inferTag(name: String, type: String?, category: String): String? {
        val text = "${name} ${type.orEmpty()}".lowercase()
        return if (category == "meal") {
            when { text.contains("咖啡") -> "咖啡"; text.contains("甜品") || text.contains("蛋糕") -> "甜品"
                text.contains("火锅") -> "火锅"; text.contains("烤肉") || text.contains("烧烤") -> "烤肉"
                text.contains("日料") || text.contains("寿司") -> "日料"; text.contains("小吃") || text.contains("热干面") -> "小吃"
                text.contains("酒") || text.contains("bistro") -> "小酒馆"; else -> "餐饮" }
        } else {
            when { text.contains("手作") || text.contains("diy") -> "手作"; text.contains("展览") || text.contains("画廊") || text.contains("艺术") -> "展览"
                text.contains("剧场") || text.contains("脱口秀") -> "演出"; text.contains("电玩") || text.contains("街机") -> "电玩"
                text.contains("密室") || text.contains("桌游") -> "互动"; text.contains("公园") || text.contains("江滩") -> "散步"
                text.contains("潮玩") || text.contains("盲盒") -> "潮玩"; else -> "游玩" }
        }
    }

    private fun DecisionPoiCandidate.toRecommendation() = AiDecisionRecommendation(
        name = displayName, amapSearchKeyword = routeKeyword, imageUrl = null,
        distanceDescription = distanceLabel, tag = tag, intro = fallbackIntro(category)
    )

    private fun DecisionPoiCandidate.fallbackIntro(category: String): String? {
        val text = "${displayName} ${tag.orEmpty()} ${typeDescription.orEmpty()}".lowercase()
        fun h(vararg kw: String) = kw.any(text::contains)
        return if (category == "meal") {
            when { h("披萨","pizza") -> "热披萨和小食都很稳。"; h("泰","越南","印度","韩","日料","寿司") -> "异国风味更有新鲜感。"
                h("牛肉粉","米粉","热干面","面馆","粉面") -> "粉面热乎，吃起来顺口。"; h("汤包","锅贴","馄饨","小吃") -> "小吃轻松不重，边聊边吃。"
                h("烤肉","烧烤","火锅","串") -> "烟火气很足，越吃越热闹。"; h("咖啡","甜品","蛋糕","面包") -> "甜口和饮品都有，能慢慢坐。"
                else -> "小馆子烟火气更足。" }
        } else {
            when { h("猫咖","狗咖","宠物","萌宠") -> "小动物很多，气氛软乎。"
                h("diy","手作","烘焙","银饰","陶艺","tufting") -> "一起动手，能带走成品。"
                h("剧场","脱口秀","喜剧","演出") -> "小剧场现场感更近。"
                h("公园","江滩","码头","散步","湖","绿道") -> "水边视野开阔，风也舒服。"
                h("博物馆","美术馆","展览","画廊") -> "展陈安静，细节值得慢看。"
                h("文创","买手","唱片","潮玩","盲盒","玩具") -> "小物件很多，容易有发现。"
                h("电玩城","街机","桌游","密室","剧本") -> "互动感更强，一起玩更有劲。"
                else -> "小地方有自己的气质。" }
        }
    }

    companion object {
        private fun parseLocation(loc: String?): Pair<Double, Double>? {
            val parts = loc?.split(",") ?: return null
            if (parts.size != 2) return null
            val lng = parts[0].toDoubleOrNull() ?: return null
            val lat = parts[1].toDoubleOrNull() ?: return null
            return lat to lng
        }

        private fun haversineMeters(requestLat: Double, requestLng: Double, poiLat: Double, poiLng: Double): Int {
            val dLat = Math.toRadians(poiLat - requestLat)
            val dLng = Math.toRadians(poiLng - requestLng)
            val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(requestLat)) * cos(Math.toRadians(poiLat)) * sin(dLng / 2).pow(2)
            return (2 * atan2(sqrt(a), sqrt(1 - a)) * 6_371_000).roundToInt()
        }

        private fun formatDistance(meters: Int): String =
            if (meters < 1000) "约${(meters + 49) / 50 * 50}米" else "约${"%.1f".format(meters / 1000.0)}公里"

        private fun generateTraceId(): String =
            (1..8).map { "0123456789abcdef"[kotlin.random.Random.nextInt(16)] }.joinToString("")
    }
}
