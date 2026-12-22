package com.example.dateapp.planner

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import java.time.*

fun makeRequest(d: Json, submit: Boolean, today: LocalDate = LocalDate.now(china)): Json {
    val day = d.text("day", today.plusDays(1).toString())
    val start = iso(day, d.text("start", "15:00"))
    val end = iso(day, d.text("end", "20:00"))
    val round = d.flag("round")
    val budget = json("currency" to "CNY", "includeTransport" to !d.flag("excludeFares"))
    if (d.flag("unlimited")) budget.addProperty("unlimited", true)
    else if (d.text("budget").isNotBlank()) budget.addProperty("amountFen", fen(d.text("budget")))
    val brief =
        json(
            "city" to "武汉",
            "zone" to "Asia/Shanghai",
            "area" to d.text("area", "江汉路"),
            "partySize" to if (d.flag("solo")) 1 else 2,
            "scope" to if (round) "ROUND_TRIP" else "ACTIVITY_ONLY",
            "departAt" to start,
            "latestArrival" to end,
            "budget" to budget,
            "count" to d.text("count", "2").toInt(),
            "indoor" to d.flag("indoor"),
            "maxWalkMinutesPerLeg" to d.text("walk", "30").toInt(),
            "modes" to if (d.flag("transit")) listOf("WALK", "TRANSIT") else listOf("WALK"),
            "note" to d.text("note"),
            "preferences" to listOfNotNull(d.text("activity").ifBlank { null }),
            "must" to listOfNotNull(d.text("must").ifBlank { null }),
            "exclude" to listOfNotNull(d.text("exclude").ifBlank { null }),
        )
    if (d.flag("memory")) {
        if (!d.has("walk")) brief.remove("maxWalkMinutesPerLeg")
        if (!d.has("count")) brief.remove("count")
        if (!d.has("indoor")) brief.remove("indoor")
        if (!d.has("transit")) brief.remove("modes")
    }
    if (round) for (k in listOf("origin", "returnTo")) brief.add(k, json("placeRef" to d.text(k)))
    if (d.text("meet").isNotBlank()) {
        brief.addProperty("meetNotBefore", iso(day, d.text("meet")))
        brief.addProperty("meetBufferMin", d.text("buffer", "10").toInt())
    }
    if (d.flag("reserved") && d.text("must").isNotEmpty())
        brief.add(
            "locks",
            gson.toJsonTree(
                listOf(
                    json(
                        "kind" to "USER_RESERVED",
                        "placeRef" to d.text("must"),
                        "start" to iso(day, d.text("reserveAt", "17:40")),
                        "durationMin" to d.text("duration", "60").toInt(),
                    )
                )
            ),
        )
    return json(
        "submit" to submit,
        "brief" to brief,
        "permissions" to
            listOf("map", "weather", "web", "model", "memory", "backgroundReview").associateWith {
                d.flag(it)
            },
    )
}

@Composable
fun PlanForm(vm: PlannerViewModel, p: Page) {
    val d = p.draft
    val today = LocalDate.now(china)
    fun set(k: String, v: Any) {
        vm.draft(d.deepCopy().apply { add(k, gson.toJsonTree(v)) })
    }
    var more by rememberSaveable { mutableStateOf(false) }
    val day = d.text("day", today.plusDays(1).toString())
    val note = d.text("note")
    fun send(submit: Boolean) {
        try {
            vm.create(makeRequest(d, submit))
        } catch (_: Exception) {
            vm.message("请检查日期、24 小时时间及金额，金额最多两位小数")
        }
    }
    Panel {
        Title("想怎么度过这一天？")
        Field("例如 周六去江汉路喝咖啡、拍照", note) { if (it.length <= 300) set("note", it) }
        val hint = dayHint(note)
        val area = districts.find { it in note }
        if (hint != null || area != null)
            SmallAction("应用识别结果  " + listOfNotNull(hint, area).joinToString(" · ")) {
                vm.draft(
                    d.deepCopy().apply {
                        hint?.let { addProperty("day", it) }
                        area?.let { addProperty("area", it) }
                    }
                )
            }
        Choices(districts, d.text("area", "江汉路")) { set("area", it) }
        val ctx = LocalContext.current
        OutlinedButton(
            onClick = {
                val date = LocalDate.parse(day)
                android.app
                    .DatePickerDialog(
                        ctx,
                        { _, y, m, t -> set("day", LocalDate.of(y, m + 1, t).toString()) },
                        date.year,
                        date.monthValue - 1,
                        date.dayOfMonth,
                    )
                    .apply {
                        datePicker.minDate = today.atStartOfDay(china).toInstant().toEpochMilli()
                        datePicker.maxDate =
                            today
                                .plusDays(14)
                                .atTime(23, 59)
                                .atZone(china)
                                .toInstant()
                                .toEpochMilli()
                    }
                    .show()
            }
        ) {
            Text(day + "  ·  选择日期")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Field("出发", d.text("start", "15:00"), Modifier.weight(1f)) { set("start", it) }
            Field(
                if (d.flag("round")) "最晚到家" else "最晚结束",
                d.text("end", "20:00"),
                Modifier.weight(1f),
            ) {
                set("end", it)
            }
        }
        Choices(listOf("两人", "一人"), if (d.flag("solo")) "一人" else "两人") { set("solo", it == "一人") }
        if (!d.flag("unlimited")) Field("总预算（元）· 留空后续补充", d.text("budget")) { set("budget", it) }
        Toggle("不限预算", d.flag("unlimited")) { set("unlimited", it) }
        Toggle("计算往返", d.flag("round")) { set("round", it) }
        if (d.flag("round")) {
            Field("本人出发地 · 武汉具体地点", d.text("origin")) { set("origin", it) }
            Field("返程终点", d.text("returnTo")) { set("returnTo", it) }
        } else Caption("只安排集合后的活动，不含往返时间和费用。")
        Caption("优先安排的活动（可选）")
        Choices(listOf("咖啡", "书店", "美食", "散步", "拍照", "看展"), d.text("activity")) {
            set("activity", if (d.text("activity") == it) "" else it)
        }
        if (d.text("must") != "")
            SmallAction("必去 · " + d.text("mustName") + "   移除") { set("must", "") }
        if (d.text("exclude") != "")
            SmallAction("排除 · " + d.text("excludeName") + "   移除") { set("exclude", "") }
        SmallAction(if (more) "收起条件" else "更多条件 · 站数、交通、预约与联网") { more = !more }
        if (more) {
            Choices((1..6).map { "$it 站" }, d.text("count", "2") + " 站") {
                set("count", it.take(1))
            }
            Toggle("只选室内", d.flag("indoor")) { set("indoor", it) }
            Toggle("允许公交（需核实班次）", d.flag("transit")) { set("transit", it) }
            Toggle("预算不含交通", d.flag("excludeFares")) { set("excludeFares", it) }
            Field("单段步行上限（分钟）", d.text("walk", "30")) { set("walk", it) }
            Field("最早集合时刻 · 可空", d.text("meet")) { set("meet", it) }
            if (d.text("meet") != "")
                Field("集合缓冲（分钟）", d.text("buffer", "10")) { set("buffer", it) }
            if (d.text("must") != "") {
                Toggle("必去地点已预约", d.flag("reserved")) { set("reserved", it) }
                if (d.flag("reserved")) {
                    Field("预约时刻", d.text("reserveAt", "17:40")) { set("reserveAt", it) }
                    Field("停留分钟", d.text("duration", "60")) { set("duration", it) }
                }
            } else Caption("可在发现页选择必去地点，再填写预约时刻。")
            for ((k, label) in
                mapOf(
                    "model" to "DeepSeek 选择工具（必需）",
                    "weather" to "武汉天气",
                    "map" to "高德地点及路线（含起终点，必需）",
                    "web" to "Brave 搜索商家及官网核查（必需）",
                    "memory" to "使用我的偏好",
                    "backgroundReview" to "出发前后台复核",
                )) {
                val enabled =
                    if (k in setOf("backgroundReview", "memory")) p.config.child("consents").flag(k)
                    else
                        p.config.child("providers").flag(k) &&
                            p.config.child("consents").text(k, "true") == "true"
                if (enabled) Toggle(label, d.flag(k)) { set(k, it) }
                else Caption("$label · 未开通或未授权")
            }
        }
        val required = listOf("map", "model", "web")
        val missing = required.filterNot { p.config.child("providers").flag(it) }
        val denied = required.any { p.config.child("consents").text(it, "true") != "true" }
        val authorized = required.all { d.flag(it) }
        if (missing.isNotEmpty()) {
            val names = mapOf("map" to "高德", "model" to "DeepSeek", "web" to "Brave")
            Caption("暂不能生成行程，服务未配置：" + missing.joinToString("、") { names.getValue(it) })
        } else if (denied) Caption("请先在授权与偏好中允许地图、模型和网页查询")
        else if (!authorized) Caption("请在更多条件中授权本次使用高德、DeepSeek 和 Brave")
        if (d.flag("memory")) {
            val fields = mapOf("defaultBudget" to "budget","defaultWalk" to "walk","defaultIndoor" to "indoor","defaultModes" to "transit","defaultCount" to "count")
            p.preferences.forEach { pref ->
                val k = fields[pref.text("tag")]
                if (k != null && (if (k == "budget") !d.flag("unlimited") && d.text(k).isBlank() else !d.has(k))) {
                    Caption("使用常用条件 · " + pref.text("content") + "（本次填写优先）")
                    SmallAction("本次不用 · " + pref.text("content")) {
                        when (k) {
                            "budget" -> set("unlimited", true)
                            "walk" -> set("walk", "30")
                            "count" -> set("count", "2")
                            else -> set(k, false)
                        }
                    }
                }
            }
        }
        MainAction("生成行程", !p.busy && !p.offline && missing.isEmpty() && !denied && authorized) { send(true) }
        SmallAction("保存为云端草稿", !p.busy && !p.offline) { send(false) }
    }
}
