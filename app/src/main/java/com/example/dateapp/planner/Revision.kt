package com.example.dateapp.planner

import java.time.LocalDate

sealed interface Revision {
    data class Edit(val brief: Brief, val message: String) : Revision

    data class Swap(val stop: Stop) : Revision

    data class Clarify(val question: String) : Revision
}

// Interpret explicit edits locally. A replacement keeps the original brief byte-for-byte.
fun revise(
    plan: Plan,
    original: Brief,
    input: String,
    today: LocalDate = LocalDate.now(china),
): Revision {
    val text = input.trim()
    if (text.isBlank()) return Revision.Clarify("想改哪一站，或者需要什么变化？")
    val replacement = Regex("(?:换|替|改掉|不要|去掉).{0,4}第?([一二三123])站").find(text)
    if (replacement != null) {
        val number =
            "一二三".indexOf(replacement.groupValues[1]).takeIf { it >= 0 }
                ?: (replacement.groupValues[1].toInt() - 1)
        val stop =
            plan.stops.getOrNull(number)
                ?: return Revision.Clarify("行程只有 ${plan.stops.size} 站，想换哪一站？")
        if (replacement.value != text.trimEnd('。', '吧', '！'))
            return Revision.Clarify("换站会保留其余条件，请先单独说「换第几站」。")
        return Revision.Swap(stop)
    }
    var b = original
    val edits = mutableListOf<String>()
    districts
        .firstOrNull { text.contains(it) }
        ?.let {
            b = b.copy(area = it)
            edits += it
        }
    val offset =
        when {
            "后天" in text -> 2
            "明天" in text -> 1
            "今天" in text -> 0
            else -> null
        }
    if (offset != null) {
        b = b.copy(date = today.plusDays(offset.toLong()).toString())
        edits += dayLabel(b.date)
    }
    val amount =
        Regex("""(?:预算|不超过|最多|控制在|￥|¥)\s*(?:改为|改成|到|调到|是|为|降到|减到)?\s*(\d+)|(\d+)\s*(?:元|块)""")
            .find(text)
            ?.groupValues
            ?.drop(1)
            ?.firstOrNull { it.isNotEmpty() }
    if (amount != null || listOf("便宜", "省钱", "更省").any(text::contains)) {
        val cost = if (amount == null) plan.cost * 8 / 10 else amount.toIntOrNull() ?: -1
        if (cost !in 0..5000) return Revision.Clarify("双人总预算需要在 0 到 5000 元之间。")
        b = b.copy(budget = cost)
        edits += "双人 ¥$cost"
    }
    if (listOf("下雨", "室内", "避雨", "怕晒", "别去户外").any(text::contains)) {
        b = b.copy(indoor = true)
        edits += "只选室内"
    } else if ("户外也" in text) {
        b = b.copy(indoor = false)
        edits += "允许户外"
    }
    if (listOf("少走", "不想走", "走不动", "近一点").any(text::contains)) {
        b = b.copy(nearby = true)
        edits += "每段步行 ≤12 分钟"
    }
    val times = Regex("""(\d{1,2})[:：](\d{2})""").findAll(text).toList()
    if (times.any { it.groupValues[2].toInt() > 59 } || times.size > 2)
        return Revision.Clarify("请用 14:00–17:00 这样的时段。")
    val numbers = times.map { it.groupValues[1].toInt() * 60 + it.groupValues[2].toInt() }
    val delta = Regex("""(提前|推迟|延后|晚)(半|一|两|二|[1-6])小时""").find(text)
    if (numbers.isNotEmpty() || delta != null) {
        val shift =
            delta?.let {
                val m =
                    when (val h = it.groupValues[2]) {
                        "半" -> 30
                        "一" -> 60
                        "二",
                        "两" -> 120
                        else -> h.toInt() * 60
                    }
                if (it.groupValues[1] == "提前") -m else m
            } ?: 0
        b =
            when {
                numbers.size == 2 -> b.copy(start = numbers.first(), end = numbers.last())
                numbers.isEmpty() -> b.copy(start = b.start + shift, end = b.end + shift)
                "结束" in text || "最晚" in text -> b.copy(end = numbers.first())
                else -> b.copy(start = numbers.first(), end = numbers.first() + b.end - b.start)
            }
        edits += "${clock(b.start)}–${clock(b.end)}"
    }
    val avoid =
        interests.filter { Regex("(不要|不去|别去|不想|去掉|不喝|排除|不吃).{0,2}$it").containsMatchIn(text) }
    if (avoid.size > 1) return Revision.Clarify("目前可以排除一种活动，最不想去哪个？")
    avoid.firstOrNull()?.let {
        b = b.copy(avoid = it)
        edits += "排除$it"
    }
    val wants = interests.filter { it in text && it !in avoid }
    if (wants.isNotEmpty()) {
        b = b.copy(note = (b.note + "\n" + text).trim().takeLast(240))
        edits += "补充心愿 · ${wants.joinToString("、")}"
    }
    if (edits.isEmpty()) {
        if (b.ai)
            return Revision.Edit(
                b.copy(note = (b.note + "\n" + text).trim().takeLast(240)),
                "补充给模型的心愿 · $text",
            )
        return Revision.Clarify("可以说「换第二站」「预算改成 80 元」或「明天 15:00–18:00」。其他变化请点调整条件。")
    }
    return Revision.Edit(b, edits.joinToString(" · "))
}
