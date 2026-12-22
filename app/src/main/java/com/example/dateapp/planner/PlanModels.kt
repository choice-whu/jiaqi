package com.example.dateapp.planner

import com.google.gson.*
import java.math.BigDecimal
import java.time.*
import java.time.temporal.TemporalAdjusters
import java.util.UUID

typealias Json = JsonObject

internal val gson = Gson()

fun json(vararg values: Pair<String, Any?>): Json = gson.toJsonTree(mapOf(*values)).asJsonObject

fun String.parse() = JsonParser.parseString(this).asJsonObject

fun Json.text(k: String, default: String = "") =
    get(k)?.takeIf { it.isJsonPrimitive }?.asString ?: default

fun Json.num(k: String) = text(k).toLongOrNull() ?: 0L

fun Json.flag(k: String) = text(k) == "true"

fun Json.child(k: String) = get(k)?.takeIf { it.isJsonObject }?.asJsonObject ?: Json()

fun Json.list(k: String) =
    get(k)
        ?.takeIf { it.isJsonArray }
        ?.asJsonArray
        ?.filter { it.isJsonObject }
        ?.map { it.asJsonObject }
        .orEmpty()

fun Json.words(k: String) =
    get(k)
        ?.takeIf { it.isJsonArray }
        ?.asJsonArray
        ?.filter { it.isJsonPrimitive }
        ?.map { it.asString }
        .orEmpty()

fun uid() = UUID.randomUUID().toString()

val china: ZoneId = ZoneId.of("Asia/Shanghai")
val districts = listOf("江汉路", "楚河汉街", "东湖听涛", "光谷广场")

fun hh(s: String) = s.substringAfter("T").take(5)

fun fen(s: String): Long =
    BigDecimal(s.trim()).movePointRight(2).longValueExact().also { require(it in 0..1000000000) }

fun price(s: String) =
    s.toLongOrNull()?.let { BigDecimal.valueOf(it, 2).stripTrailingZeros().toPlainString() }
        ?: "待核实"

fun iso(day: String, hour: String) =
    LocalDate.parse(day).atTime(LocalTime.parse(hour)).atZone(china).toOffsetDateTime().toString()

fun dayHint(s: String, today: LocalDate = LocalDate.now(china)): String? {
    if ("后天" in s) return today.plusDays(2).toString()
    if ("明天" in s) return today.plusDays(1).toString()
    if ("今天" in s) return today.toString()
    val day = Regex("(?:星期|周)([一二三四五六日天])").find(s)?.groupValues?.get(1) ?: return null
    return today
        .with(
            TemporalAdjusters.nextOrSame(
                DayOfWeek.of(("一二三四五六日天".indexOf(day) + 1).coerceAtMost(7))
            )
        )
        .toString()
}

data class Position(val lng: Double, val lat: Double, val estimated: Boolean)

data class MarkerStop(val id: String, val name: String, val type: String)

data class MapPlan(val stops: List<MarkerStop>, val positions: Map<String, Position>?)

fun Json.mapPlan() =
    MapPlan(
        list("stops").map { MarkerStop(it.text("stopKey"), it.text("name"), it.text("type")) },
        list("stops")
            .filter { it.text("coordinateSystem") != "WGS84" }
            .associate {
                it.text("stopKey") to
                    Position(
                        it.text("lng").toDoubleOrNull() ?: 0.0,
                        it.text("lat").toDoubleOrNull() ?: 0.0,
                        it.flag("estimated"),
                    )
            },
    )

fun Json.nextStop(): Json? {
    val done =
        list("events")
            .filter { it.text("action") in setOf("LEFT", "SKIPPED") }
            .map { it.text("stopKey") }
    return child("active").list("stops").firstOrNull { it.text("stopKey") !in done }
}

fun Json.arrived(key: String) =
    list("events").any { it.text("stopKey") == key && it.text("action") == "ARRIVED" }
