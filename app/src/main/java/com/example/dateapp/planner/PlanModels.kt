package com.example.dateapp.planner

import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

val china: ZoneId = ZoneId.of("Asia/Shanghai")
val districts = listOf("江汉路", "楚河汉街", "东湖听涛", "光谷广场")
val interests = listOf("拍照", "散步", "咖啡", "美食", "书店", "看展")

fun clock(minutes: Int) = String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)

fun dayLabel(date: String): String =
    LocalDate.parse(date).format(DateTimeFormatter.ofPattern("M月d日 E", Locale.CHINA))

data class Capabilities(
    val model: Boolean = false,
    val map: Boolean = false,
    val web: Boolean = false,
    val weather: Boolean = false,
) {
    val online
        get() = map || web || weather
}

data class Brief(
    val area: String = districts.first(),
    val date: String = LocalDate.now(china).plusDays(1).toString(),
    val start: Int = 840,
    val end: Int = 1020,
    val budget: Int = 160,
    val me: String = "拍照",
    val partner: String = "咖啡",
    val avoid: String = "",
    val note: String = "",
    val indoor: Boolean = false,
    val nearby: Boolean = false,
    val online: Boolean = false,
    val ai: Boolean = false,
    val web: Boolean = false,
) {
    fun validation(now: ZonedDateTime = ZonedDateTime.now(china)): String? {
        val day = LocalDate.parse(date)
        return when {
            day < now.toLocalDate() ||
                day > now.toLocalDate().plusDays(14) ||
                (day == now.toLocalDate() && start < now.toLocalTime().toSecondOfDay() / 60) ->
                "请选择未来 14 天内还没开始的时间"
            start < 480 || end > 1320 || end - start !in 60..360 -> "请在 08:00 至 22:00 间留出 1–6 小时"
            budget !in 0..5000 -> "请输入 0–5000 元的双人总预算"
            note.length > 240 -> "心愿最多 240 个字"
            else -> null
        }
    }

    fun authorized(caps: Capabilities) =
        copy(online = online && caps.online, web = online && web && caps.web, ai = ai && caps.model)
}

data class CreatePlan(
    val brief: Brief,
    val memory: Boolean,
    val parent: String? = null,
    val replace: String? = null,
    val id: String = UUID.randomUUID().toString(),
)

data class Stop(
    val id: String,
    val name: String,
    val type: String,
    val indoor: Boolean,
    val cost: Int,
    val start: Int,
    val end: Int,
    val walk: Int,
    val measured: Boolean,
    val idea: String,
)

data class Position(val lng: Double, val lat: Double, val estimated: Boolean)

data class Alternative(val area: String, val start: Int, val end: Int, val budget: Int) {
    fun applyTo(b: Brief) = b.copy(area = area, start = start, end = end, budget = budget)

    fun label(b: Brief) =
        when {
            area != b.area -> "改到$area"
            end != b.end -> "延至 ${clock(end)} 结束"
            else -> "预算调到 ¥$budget"
        }
}

data class Source(val title: String, val url: String)

data class Plan(
    val area: String,
    val date: String,
    val cost: Int,
    val budget: Int,
    val stops: List<Stop>,
    val checks: List<String>,
    val tip: String,
    val links: List<Source>,
    val rounds: Int,
    val alternatives: List<Alternative>?,
    val positions: Map<String, Position>?,
)

data class Outing(
    val id: String,
    val phase: String,
    val brief: Brief,
    val plan: Plan?,
    val shared: Boolean,
    val reaction: Int,
    val stage: String?,
) {
    val running
        get() = phase == "queued" || phase == "working"

    val status
        get() =
            when (phase) {
                "queued" -> "已排队，正在等待规划"
                "working" ->
                    when (stage) {
                        "understand" -> "正在理解两个人的心愿"
                        "weather" -> "正在核对天气条件"
                        "propose" -> "正在比较候选路线"
                        "verify" -> "正在核对步行时间和预算"
                        "sources" -> "正在整理地点资料"
                        else -> "正在规划行程"
                    }
                "failed" -> "规划未完成"
                else ->
                    if (plan?.stops.isNullOrEmpty()) "需要调整条件"
                    else "${plan!!.stops.size} 站 · 约 ¥${plan.cost}"
            }
}

data class Invitation(val key: String)

data class SharedPlan(val area: String, val date: String, val cost: Int, val stops: List<Stop>) {
    fun asPlan() = Plan(area, date, cost, cost, stops, emptyList(), "", emptyList(), 0, null, null)
}

fun Plan.summary(): String = buildString {
    appendLine("佳期 · 武汉$area  $date")
    stops.forEachIndexed { index, s ->
        if (index > 0) appendLine("步行约 ${s.walk} 分钟，另留 10 分钟")
        appendLine("${clock(s.start)}–${clock(s.end)}  ${s.name}")
    }
    append("双人约 ¥$cost，营业及预约请提前核实")
}

// No calendar permission. Export a local file using the system document picker.
fun Plan.calendar(id: String, now: Instant = Instant.now()): String {
    val stamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    fun time(m: Int) =
        stamp.format(LocalDate.parse(date).atStartOfDay(china).plusMinutes(m.toLong()))
    fun clean(value: String) =
        value
            .replace("\\", "\\\\")
            .replace("\r", "")
            .replace("\n", "\\n")
            .replace(",", "\\,")
            .replace(";", "\\;")
    return buildString {
        fun line(s: String) {
            var size = 0
            s.codePoints().forEachOrdered { code ->
                val text = String(Character.toChars(code))
                val bytes = text.toByteArray().size
                if (size + bytes > 75) {
                    append("\r\n ")
                    size = 1
                }
                append(text)
                size += bytes
            }
            append("\r\n")
        }
        line("BEGIN:VCALENDAR")
        line("VERSION:2.0")
        line("PRODID:-//Jiaqi//Date Planner//ZH")
        stops.forEachIndexed { index, stop ->
            line("BEGIN:VEVENT")
            line("UID:$id-$index@jiaqi")
            line("DTSTAMP:${stamp.format(now)}")
            line("DTSTART:${time(stop.start)}")
            line("DTEND:${time(stop.end)}")
            line("SUMMARY:佳期 · ${clean(stop.type)}")
            line("LOCATION:武汉 ${clean(stop.name)}")
            line("END:VEVENT")
        }
        line("END:VCALENDAR")
    }
}
