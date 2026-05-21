package com.example.dateapp.core.model

import java.time.ZoneId
import java.util.Locale

class WuhanKnowledge : CityKnowledge {

    // ── Identity ──
    override val cityName: String = "武汉"
    override val displayName: String = "武汉市"
    override val amapCity: String = "武汉"
    override val timezone: ZoneId = ZoneId.of("Asia/Shanghai")

    // ── University ──
    override val primaryUniversity: String = "武汉大学"
    override val secondaryUniversity: String = "湖北大学"
    override val primaryUniversityShort: String = "武大"
    override val secondaryUniversityShort: String = "湖大"
    override val primaryAreaName: String = "街道口"

    // ── Area classification ──
    private val whuCoreAreas = listOf(
        "街道口", "广埠屯", "珞珈", "珞喻路", "武大", "武汉大学"
    )
    private val hubuCoreAreas = listOf(
        "湖大", "湖北大学", "徐东", "沙湖", "武昌万象城", "群星城", "水岸星城", "团结大道"
    )
    private val cityCoreAreas = listOf(
        "楚河汉街", "汉街", "中南路", "洪山广场", "光谷"
    )
    private val remoteDistricts = listOf(
        "黄陂", "新洲", "蔡甸", "汉南",
        "郊野", "农庄", "度假村", "山庄", "村"
    )
    private val transitKeywords = listOf("地铁", "公交", "车站", "公交站", "BRT", "换乘") +
        whuCoreAreas + hubuCoreAreas + cityCoreAreas +
        listOf("群光", "银泰创意城", "凯德1818", "武汉天地", "光谷广场", "珞喻路", "中南路", "徐东大街")

    override fun isCoreArea(text: String): Boolean {
        return whuCoreAreas.any(text::contains) ||
            hubuCoreAreas.any(text::contains) ||
            cityCoreAreas.any(text::contains)
    }

    override fun coreAreaBonus(text: String): Int {
        return when {
            whuCoreAreas.any(text::contains) -> 5
            hubuCoreAreas.any(text::contains) -> 5
            cityCoreAreas.any(text::contains) -> 3
            else -> 0
        }
    }

    override fun isRemoteDistrict(text: String): Boolean {
        return remoteDistricts.any(text::contains)
    }

    override fun transitKeywords(): List<String> = transitKeywords

    // ── POI quality signals ──
    override fun aiAvoidSignals(): List<String> = listOf(
        "昙华林", "湖北省博物馆", "省博物馆", "湖北省科技馆",
        "东湖", "东湖绿道", "武汉大学万林", "万林艺术博物馆",
        "西西弗书店", "卓尔书店"
    )

    override fun tripWorthySignals(): List<String> = listOf(
        "东湖", "黄鹤楼", "湖北省博物馆", "省博", "美术馆", "博物馆",
        "江滩", "古德寺", "晴川阁", "园博园", "植物园",
        "汉口江滩", "武昌江滩", "汉阳造", "黎黄陂路", "武汉天地",
        "琴台", "归元寺", "昙华林"
    )

    override fun longPlaySignals(): List<String> = listOf(
        "黄鹤楼", "晴川阁", "古德寺", "江汉路", "武汉天地", "光谷",
        "剧场", "livehouse", "演出", "脱口秀", "展览", "美术馆", "艺术馆", "博物馆"
    )

    override fun genericPoiTitles(): Set<String> = setOf(
        "武汉", "武汉市",
        "江岸区", "江汉区", "硚口区", "汉阳区", "武昌区", "青山区",
        "洪山区", "江夏区",
        "光谷", "街道口", "江汉路", "楚河汉街", "武汉天地",
        "汉口里", "广埠屯", "中南路"
    )

    override fun mallKeywords(): List<String> = listOf(
        "万象城", "梦时代", "k11", "凯德", "群光", "银泰", "龙湖天街", "万达"
    )

    // ── Food knowledge ──
    private val specialtySnacks = listOf(
        "锅盔", "馄饨", "羊肉粉", "牛肉粉", "牛肉面",
        "水煎包", "烧鸭", "鱼鲜", "小吃", "热干面", "豆皮"
    )
    private val studentFriendlyChains = listOf(
        "老乡鸡", "尊宝", "袁记", "塔斯汀", "简餐", "小吃",
        "家常", "砂锅", "牛肉粉", "热干面", "披萨", "云饺"
    )
    private val luxuryTraps = listOf(
        "高端", "奢华", "会所", "私宴", "黑珍珠", "人均500", "人均800"
    )

    override fun diningAreaBonus(text: String): Int {
        val normalized = text.lowercase(Locale.ROOT)
        val snackBonus = if (specialtySnacks.any(normalized::contains)) 2 else 0
        return when {
            normalized.contains("huda_mixc") -> 8 + snackBonus
            hubuCoreAreas.any(normalized::contains) -> 4 + snackBonus
            else -> snackBonus
        }
    }

    override fun isSpecialtySnack(text: String): Boolean {
        return specialtySnacks.any(text::contains)
    }

    override fun isStudentFriendlyChain(text: String): Boolean {
        return studentFriendlyChains.any(text::contains)
    }

    override fun isLuxuryTrap(text: String): Boolean {
        return luxuryTraps.any(text::contains)
    }

    // ── Emergency / fallback ──
    override fun emergencyLocation(): LocationCoordinate = LocationCoordinate(
        latitude = 30.5609,
        longitude = 114.3552,
        label = "武大与湖大之间"
    )

    override fun diningCenterLocation(): LocationCoordinate = LocationCoordinate(
        latitude = 30.5760,
        longitude = 114.3435,
        label = "湖北大学-武昌万象城附近"
    )

    // ── Prompt snippets ──
    override fun studentProfileDescription(): String {
        return "WHU & HUBU"
    }
}
