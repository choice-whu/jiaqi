package com.example.dateapp.planner

import android.content.*
import android.provider.CalendarContract
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import java.time.*

val labels =
    mapOf(
        "DRAFT" to "待选 / 草稿",
        "PLANNED" to "已采纳",
        "IN_PROGRESS" to "进行中",
        "PARTIAL" to "部分完成",
        "COMPLETED" to "已完成",
        "CANCELLED" to "已取消",
        "ARCHIVED" to "旧版参考",
    )

@Composable
fun Itinerary(vm: PlannerViewModel, p: Page) {
    val o = p.detail
    val j = o.child("job")
    val b = o.child("brief")
    val a = o.child("active")
    val actions = o.words("actions")
    val enabled = !p.busy && !p.offline
    if (o.has("id")) {
        val id = o.text("id")
        val state = o.text("state")
        Panel(blush) {
            Title(b.text("area") + " · " + labels[state])
            Caption(
                b.text("departAt").take(10) +
                    "    " +
                    hh(b.text("departAt")) +
                    " – " +
                    hh(b.text("latestArrival")) +
                    "   ·   " +
                    b.text("partySize", "2") +
                    " 人"
            )
            if (o.flag("needsAttention")) Text("条件发生变化，请重新核实", color = rose)
            if (p.offline)
                Caption("上次同步 " + Instant.ofEpochMilli(p.lastSync).atZone(china).toLocalDateTime())
            if (a.has("planId"))
                Text("执行版本 v" + a.text("version") + "  ·  " + o.list("reminders").size + " 项提醒")
            if ("START" in actions && state == "PLANNED") {
                val today = b.text("departAt").take(10) == LocalDate.now(china).toString()
                MainAction("开始出行", !p.busy && today) { vm.event("START") }
                if (!today) Caption("仅出行当天可开始。")
            }
            if (state == "IN_PROGRESS") Execution(vm, p)
            if (state == "ARCHIVED") {
                Caption(b.text("note"))
                b.list("legacyStops").forEach {
                    Text(hh(it.text("start")) + "  " + it.text("name"))
                }
            }
            when (j.text("state")) {
                "QUEUED",
                "RUNNING" -> {
                    Text("正在规划 · " + p.stage)
                    SmallAction("停止计算", enabled) { vm.change("cancel") }
                }
                "WAITING_INPUT" -> Answer(vm, j.child("result").child("question"))
                "FAILED",
                "STALE",
                "CANCELLED" -> Caption("未生成新方案 · " + j.child("result").text("message", "可重新规划"))
                else -> j.child("result").words("issues").distinct().forEach { Caption(it) }
            }
            j.child("result").words("warnings").distinct().forEach { Caption(it) }
            for (entry in j.child("result").child("evidence").entrySet()) {
                if (entry.value.isJsonArray)
                    for (fact in
                        entry.value.asJsonArray
                            .filter { it.isJsonObject }
                            .map { it.asJsonObject }
                            .filter {
                                it.flag("selected") &&
                                    it.flag("value") &&
                                    it.text("field") in listOf("closed", "closureNotice")
                            }) {
                        val context = LocalContext.current
                        SmallAction("查看闭馆公告 · " + fact.text("appliesFrom")) {
                            val uri = fact.text("sourceRef").toUri()
                            if (uri.scheme == "https")
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                                }
                        }
                    }
            }
            if ("PLAN" in actions && j.text("state") !in listOf("RUNNING", "QUEUED")) {
                if (a.has("planId")) Replan(vm, o, enabled)
                else SmallAction("重新计算", enabled) { vm.replan() }
                SmallAction("用这些条件新建") {
                    val d =
                        json(
                            "area" to b.text("area"),
                            "day" to b.text("departAt").take(10),
                            "start" to hh(b.text("departAt")),
                            "end" to hh(b.text("latestArrival")),
                            "note" to b.text("note"),
                            "solo" to (b.num("partySize") == 1L),
                            "count" to b.text("count", "2"),
                            "budget" to
                                if (b.child("budget").has("amountFen"))
                                    price(b.child("budget").text("amountFen"))
                                else "",
                            "round" to (b.text("scope") == "ROUND_TRIP"),
                            "origin" to b.child("origin").text("placeRef"),
                            "returnTo" to b.child("returnTo").text("placeRef"),
                        )
                    vm.draft(d)
                    vm.tab(0)
                }
            }
        }
        if ("FEEDBACK" in actions && a.has("planId")) {
            Panel {
                Title("这次体验如何？")
                var target by remember { mutableStateOf("") }
                var note by remember { mutableStateOf("") }
                Choices(
                    listOf("全程") + a.list("stops").map { it.text("name") },
                    target.ifBlank { "全程" },
                ) {
                    target = it
                }
                var rememberTag by remember { mutableStateOf(false) }
                if (
                    p.config.child("consents").flag("memory") &&
                        target.isNotBlank() &&
                        target != "全程"
                )
                    Toggle("高分时保存为我的活动偏好", rememberTag) { rememberTag = it }
                Field("可选备注", note) { note = it }
                Choices((1..5).map { "$it 分" }, "") {
                    vm.change(
                        "feedback",
                        json(
                            "remember" to
                                (rememberTag &&
                                    target.isNotBlank() &&
                                    target != "全程" &&
                                    it.take(1).toInt() >= 4),
                            "rating" to it.take(1).toInt(),
                            "note" to note,
                            "stopKey" to
                                a.list("stops")
                                    .find { s -> s.text("name") == target }
                                    ?.text("stopKey"),
                        ),
                    )
                }
                Caption("可跳过 · 已记录 " + o.list("feedback").size + " 条，不会自动写入记忆")
            }
        }
        for ((index, plan) in p.proposals.withIndex()) key(plan.text("planId")) {
            CardPlan(vm, p, plan, false, index)
        }
        if (a.has("planId")) CardPlan(vm, p, a, true, 0)
        Row {
            if ("CANCELLED" in actions && a.has("planId"))
                Danger("取消行程", "仅更新个人行程，商家预约需自行处理。") { vm.event("CANCELLED") }
            Danger("删除记录", "删除后无法恢复。") { vm.delete() }
        }
    }
    Title("全部行程")
    if (p.history.isEmpty()) Caption("还没有行程。回到首页，说说你想去哪儿。")
    for (row in p.history) {
        OutlinedButton(onClick = { vm.open(row.text("id")) }, modifier = Modifier.fillMaxWidth()) {
            Text(
                row.text("departAt", row.child("brief").text("departAt")).take(10) +
                    "   " +
                    row.text("area", row.child("brief").text("area")) +
                    "   " +
                    labels[row.text("state")]
            )
        }
    }
    if (p.cursor != "") SmallAction("更早的记录") { vm.more() }
}

@Composable
fun Answer(vm: PlannerViewModel, q: Json) {
    var v by rememberSaveable(q.text("id")) { mutableStateOf("") }
    Text(q.text("message"))
    Choices(q.words("options"), v) { v = it }
    Field("补充条件", v) { v = it }
    MainAction("继续规划", v.isNotBlank()) {
        try {
            val answer: Any =
                when (q.text("field")) {
                    "budget" ->
                        if (v == "不限") json("unlimited" to true) else json("amountFen" to fen(v))
                    "origin",
                    "returnTo" -> json("placeRef" to v)
                    else -> v
                }
            vm.change("answers", json("answer" to answer, "questionId" to q.text("id")))
        } catch (_: Exception) {
            vm.message("请检查输入")
        }
    }
}

@Composable
fun Execution(vm: PlannerViewModel, p: Page) {
    val o = p.detail
    val next = o.nextStop()
    val ctx = LocalContext.current
    if (next != null)
        key(next.text("stopKey")) {
            val k = next.text("stopKey")
            val here = o.arrived(k)
            Text(
                if (here) hh(next.text("latestLeave")) + " 前离开 " + next.text("name")
                else "下一站 · " + next.text("name"),
                fontWeight = FontWeight.Bold,
            )
            if (here) {
                var fee by rememberSaveable { mutableStateOf("") }
                Field("本站实付总额（元）", fee) { fee = it }
                SmallAction("记账或更正", fee.isNotEmpty() && !p.busy) {
                    runCatching { vm.event("EXPENSE", k, fen(fee)) }
                        .onFailure { vm.message("请输入有效金额") }
                }
                MainAction("已离开", !p.busy) { vm.event("LEFT", k) }
            } else {
                MainAction("已到达", !p.busy) { vm.event("ARRIVED", k) }
                Row {
                    SmallAction("导航") { openVenue(ctx, next.text("name")) }
                    SmallAction("跳过本站", !p.busy) { vm.event("SKIPPED", k) }
                }
            }
        }
    else if (o.list("events").none { it.text("action") == "SKIPPED" })
        MainAction("完成行程", !p.busy) { vm.event("COMPLETED") }
    Caption(
        "已记录实付 ¥" +
            price(
                o.list("expenses")
                    .associate { it.text("itemId") to it.num("amountFen") }
                    .values
                    .sum()
                    .toString()
            )
    )
    Danger("部分完成", "结束本次行程并停止后续提醒。") { vm.event("PARTIAL") }
}

@Composable
fun Replan(vm: PlannerViewModel, o: Json, enabled: Boolean) {
    var latest by rememberSaveable { mutableStateOf("") }
    FlowRow {
        SmallAction("迟到 30 分钟", enabled) {
            val b = o.child("brief")
            if (o.text("state") == "IN_PROGRESS") vm.replan(delay = 30)
            else
                vm.replan(
                    json(
                        "meetNotBefore" to
                            OffsetDateTime.parse(b.text("meetNotBefore", b.text("departAt")))
                                .plusMinutes(30)
                                .toString()
                    )
                )
        }
        SmallAction("下雨 · 只选室内", enabled) { vm.replan(json("indoor" to true)) }
        SmallAction("重新核查", enabled) { vm.replan(type = "REVIEW") }
    }
    if (o.text("state") == "IN_PROGRESS" && o.child("permissions").flag("map")) {
        var location by rememberSaveable(o.text("id")) { mutableStateOf("") }
        Field("当前地标或具体分店（本次向地图查询）", location) { if (it.length <= 80) location = it }
        if (location.isNotBlank())
            SmallAction("从当前位置重算剩余路线", enabled) { vm.replan(currentPlace = location) }
    }
    Field("修改最晚结束或到家时间", latest) { latest = it }
    if (latest.isNotBlank())
        SmallAction("试算提前结束", enabled) {
            runCatching {
                    vm.replan(
                        json(
                            "latestArrival" to
                                iso(o.child("brief").text("departAt").take(10), latest)
                        )
                    )
                }
                .onFailure { vm.message("请用 HH:mm") }
        }
    Caption("先比较差异，采纳后才会更换当前安排。")
}

@Composable
fun CardPlan(vm: PlannerViewModel, p: Page, plan: Json, active: Boolean, index: Int) {
    val ctx = LocalContext.current
    val ready = plan.text("validation") == "PASS"
    val enabled = !p.busy && !p.offline
    val o = p.detail
    var expand by rememberSaveable(plan.text("planId")) { mutableStateOf(active || index == 0) }
    Panel {
        Title(
            (if (active) "当前安排" else if (index == 0) "优先查看" else "备选 " + index) +
                "  ·  v" +
                plan.text("version")
        )
        Text(
            plan.list("stops").joinToString(" → ") { it.text("name") },
            color = rose,
            fontWeight = FontWeight.Bold,
        )
        val round = plan.text("scope") == "ROUND_TRIP"
        val cost = plan.child("costFen")
        Caption(
            (if (round) "往返" else "仅活动 · 未计往返") +
                (when {
                    cost.text("upper").isEmpty() && cost.num("lower") == 0L -> "   费用待核实"
                    cost.text("upper").isEmpty() -> "   已知费用至少 ¥" + price(cost.text("lower"))
                    cost.text("upper") != cost.text("lower") -> "   预计 ¥" + price(cost.text("lower")) + " 至 " + price(cost.text("upper"))
                    else -> "   预计 ¥" + price(cost.text("lower"))
                }) +
                (if (!plan.flag("includeTransport")) "（不含交通）" else "") +
                "   步行约 " +
                plan.text("walkMinutes", "待查") +
                " 分钟"
        )
        Text(
            if (ready)
                (if (plan.flag("verifiedByOwner")) "本人已核实 · " else "系统已核验 · ") +
                    hh(plan.text("finishAt")) +
                    (if (round) " 预计到家" else " 预计结束")
            else "待核实 · 不保证准点或总价",
            color = rose,
        )
        Caption(plan.text("weather") + " · 核验 " + plan.text("observedAt").take(16))
        if (plan.words("matched").isNotEmpty())
            Caption("满足 " + plan.words("matched").joinToString())
        if (plan.words("unmatched").isNotEmpty())
            Caption("未匹配 " + plan.words("unmatched").joinToString())
        plan.words("memoryDefaults").forEach { Caption("使用常用条件 · $it") }
        plan.words("impacts").distinct().forEach { Caption(it) }
        plan.words("avoidApplied").forEach { type ->
            Caption(
                "个人偏好 · 尽量避开$type" +
                    if (plan.list("stops").any { it.text("type") == type }) "（未满足）" else "（已满足）"
            )
        }
        plan.list("memoryMatches").forEach {
            Caption(
                (if (it.text("source") == "OWNER") "个人偏好" else "已同意记住的评价") +
                    " · " +
                    it.text("type") +
                    " · " +
                    it.text("agreedAt").take(10) +
                    if (it.text("retrieval") == "BGE") " · 语义匹配" else " · 标签匹配"
            )
        }
        if (!active) plan.words("diff").forEach { Caption(it) }
        SmallAction(if (expand) "收起详情" else "查看时间轴和依据") { expand = !expand }
        if (expand) {
            plan.words("unknowns").distinct().forEach { Caption(it) }
            plan.list("trace").forEach {
                val tool =
                    mapOf(
                        "verifyFact" to "复核原文",
                        "webSearch" to "检索场馆",
                        "searchPlaces" to "查找分店",
                        "weather" to "查询天气",
                        "solve" to "行程校验",
                        "optimize" to "调整排序",
                    )[it.text("tool")] ?: it.text("tool")
                val result =
                    mapOf(
                        "CONFLICT" to "来源冲突",
                        "UNKNOWN" to "待核实",
                        "VERIFIED" to "已核实",
                        "CLOSURE" to "闭馆",
                        "PARTIAL" to "部分信息",
                        "UNAVAILABLE" to "查询失败",
                        "RAIN" to "有降雨风险",
                        "NO_RAIN_SIGNAL" to "未提示降雨风险",
                        "PASS" to "通过",
                        "APPLIED" to "已应用",
                    )[it.text("observation")] ?: it.text("observation")
                Caption(
                    "第 " +
                        it.text("round") +
                        " 轮 · " +
                        (if (it.text("actor") == "MODEL") "模型选择 " else "") +
                        tool +
                        " · " +
                        result
                )
            }
            RouteMap(plan.mapPlan())
            Caption("连线仅表示先后顺序，实际路线以现场为准。")
            fun legText(l: Json) =
                when (l.text("mode")) {
                    "WALK" -> "步行"
                    "TRANSIT" -> "公交"
                    else -> "路线未知"
                } +
                    " " +
                    (if (l.num("seconds") > 0) "约 " + (l.num("seconds") + 59) / 60 + " 分钟"
                    else "待查") +
                    " · " +
                    l.text("source")
            for (s in plan.list("stops")) {
                val k = s.text("stopKey")
                plan.list("legs").find { it.text("to") == k }?.let { Caption(legText(it)) }
                HorizontalDivider()
                Text(
                    hh(s.text("start")) + " – " + hh(s.text("end")) + "   " + s.text("name"),
                    fontWeight = FontWeight.Bold,
                )
                Caption(s.text("address") + " · " + s.text("source"))
                if (s.flag("skipped")) Caption("已跳过 · 不计后续交通起点")
                for (fact in s.list("evidence")) {
                    val field = fact.text("field")
                    val label =
                        mapOf(
                            "open" to "开放",
                            "close" to "闭馆时间",
                            "lastEntry" to "停止入馆",
                            "ticketFen" to "每人票价",
                            "closureNotice" to "闭馆公告",
                            "closed" to "闭馆",
                            "reservation" to "需预约",
                        )[field] ?: field
                    val value =
                        when (field) {
                            "ticketFen" -> "¥" + price(fact.text("value"))
                            "closed",
                            "closureNotice",
                            "reservation" -> if (fact.flag("value")) "是" else "否"
                            else ->
                                "%02d:%02d".format(fact.num("value") / 60, fact.num("value") % 60)
                        }
                    val status =
                        when {
                            fact.flag("conflict") -> "来源冲突，须本人确认"
                            fact.text("sourceType") == "BRAVE_LOCAL" -> "Brave 门店记录，实际营业待查"
                            fact.text("confidence") == "DATED" -> fact.text("appliesFrom")
                            else -> "常规信息，日期待查"
                        }
                    SmallAction("$label $value · $status ↗") {
                        val uri = fact.text("sourceRef").toUri()
                        if (uri.scheme == "https")
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    }
                }
                Caption(
                    "¥" +
                        price(s.text("costFen")) +
                        "   最晚离开 " +
                        (if (s.text("latestLeave").isEmpty()) "待查" else hh(s.text("latestLeave"))) +
                        "   " +
                        when (s.text("lock")) {
                            "PLACE" -> "地点已锁"
                            "TIME" -> "时间已锁"
                            "USER_RESERVED" -> "本人已预约"
                            else -> ""
                        }
                )
                if (
                    active &&
                        !s.flag("skipped") &&
                        o.text("state") in setOf("PLANNED", "IN_PROGRESS")
                ) {
                    var fee by rememberSaveable(k, plan.text("planId")) { mutableStateOf("") }
                    Field("预付总额或本次退款（元）", fee) { fee = it }
                    FlowRow {
                        for ((kind, label) in mapOf("PREPAID" to "记录预付总额", "REFUND" to "记录本次退款")) {
                            SmallAction(label, enabled && fee.isNotBlank()) {
                                runCatching {
                                        val amount = fen(fee)
                                        if (kind == "REFUND")
                                            require(
                                                amount <=
                                                    (o.list("expenses")
                                                        .lastOrNull { it.text("itemId") == k }
                                                        ?.num("amountFen") ?: 0L)
                                            )
                                        vm.event("EXPENSE", k, amount, kind)
                                        fee = ""
                                    }
                                    .onFailure { vm.message("请输入有效金额") }
                            }
                        }
                    }
                    Caption("预付为该项累计实付，退款从已付中扣除。")
                }
                FlowRow {
                    if (s.text("coordinateSystem") == "WGS84") {
                        if (s.text("mapDataAt").isNotBlank())
                            Caption("地图数据时间 " + s.text("mapDataAt"))
                        SmallAction("查看 OSM 标记") {
                            val id = s.text("poiId")
                            if (id.matches(Regex("OSM:(node|way|relation):[0-9]+"))) {
                                val uri =
                                    ("https://www.openstreetmap.org/" +
                                            id.removePrefix("OSM:").replace(':', '/'))
                                        .toUri()
                                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                            }
                        }
                    } else SmallAction("地图") { openVenue(ctx, s.text("name")) }
                    SmallAction("复制地点") {
                        ctx.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(
                                ClipData.newPlainText(
                                    "地点",
                                    s.text("name") + " " + s.text("address"),
                                )
                            )
                    }
                    if (
                        active &&
                            "PLAN" in o.words("actions") &&
                            o.list("events").none { it.text("stopKey") == k }
                    ) {
                        if (s.text("lock") == "NONE") {
                            SmallAction("换一站", enabled) { vm.replan(target = k) }
                            Danger("已确认关门", "立即停用当前版本和提醒，保留实际记录，重新寻找替代站点。") {
                                vm.replan(target = k, closed = true)
                            }
                        } else
                            Danger("申请解锁", "只修改本次规划约束。商家预约保持原样。") {
                                vm.replan(
                                    json(
                                        "locks" to
                                            o.child("brief").list("locks").filter {
                                                it.text("placeRef") != k
                                            }
                                    ),
                                    unlock = true,
                                )
                            }
                        for ((kind, label) in
                            mapOf("PLACE" to "锁地点", "TIME" to "锁时间", "USER_RESERVED" to "我已预约")) {
                            SmallAction(label, enabled) {
                                val lock = json("kind" to kind, "placeRef" to k)
                                if (kind != "PLACE") {
                                    lock.addProperty("start", s.text("start"))
                                    lock.addProperty(
                                        "durationMin",
                                        Duration.between(
                                                OffsetDateTime.parse(s.text("start")),
                                                OffsetDateTime.parse(s.text("end")),
                                            )
                                            .toMinutes(),
                                    )
                                }
                                vm.replan(
                                    json(
                                        "locks" to
                                            (o.child("brief").list("locks").filter {
                                                it.text("placeRef") != k
                                            } + lock)
                                    )
                                )
                            }
                        }
                    }
                }
            }
            plan
                .list("legs")
                .find { it.text("to") == "returnTo" }
                ?.let { Caption("返程 · " + legText(it)) }
            plan
                .list("tools")
                .distinctBy { it.text("provider") to it.text("status") }
                .forEach {
                    Caption(
                        it.text("provider") + " · " + it.text("status") + " " + it.text("errorCode")
                    )
                }
            for (link in plan.list("links")) SmallAction("检索线索 · " + link.text("title")) {
                val url = link.text("url").toUri()
                if (url.scheme == "https")
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, url)) }
            }
            if (active) {
                Caption("导出的日历不会自动更新，改期后请手动修改。")
                SmallAction("导出到日历") {
                    runCatching {
                            ctx.startActivity(
                                Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                                    .putExtra(
                                        CalendarContract.Events.TITLE,
                                        "佳期 · " + o.child("brief").text("area"),
                                    )
                                    .putExtra(
                                        CalendarContract.EXTRA_EVENT_BEGIN_TIME,
                                        OffsetDateTime.parse(plan.text("departAt"))
                                            .toInstant()
                                            .toEpochMilli(),
                                    )
                                    .putExtra(
                                        CalendarContract.EXTRA_EVENT_END_TIME,
                                        OffsetDateTime.parse(plan.text("finishAt"))
                                            .toInstant()
                                            .toEpochMilli(),
                                    )
                            )
                        }
                        .onFailure { vm.message("没有可用日历应用") }
                }
            } else if (ready) {
                Caption("采纳仅更新个人计划，不会代订或付款。")
                MainAction("采纳这个版本", enabled) {
                    vm.change("adopt", json("planId" to plan.text("planId")))
                }
            } else Attest(vm, plan, enabled)
        }
    }
}

@Composable
fun Attest(vm: PlannerViewModel, plan: Json, enabled: Boolean) {
    var values by rememberSaveable { mutableStateOf("") }
    val data = if (values.isEmpty()) Json() else values.parse()
    fun set(k: String, v: String) {
        values = data.deepCopy().apply { addProperty(k, v) }.toString()
    }
    var confirmed by rememberSaveable { mutableStateOf(false) }
    Title("本人核实")
    Caption("请先自行核对具体门店、营业、入场及预约条件。按全员合计填写，免费填 0。")
    for (s in plan.list("stops").filterNot { it.flag("skipped") || it.flag("completed") }) {
        val k = s.text("stopKey")
        if (s.flag("estimated") && s.text("lock") == "NONE" && !s.flag("ownerLocation")) {
            Field("具体店名或入口（可选）", data.text("n$k")) { set("n$k", it) }
            if (data.text("n$k").isNotBlank())
                Field("已核实的实际地址", data.text("a$k")) { set("a$k", it) }
        }
        Field(s.text("name") + "（元）", data.text(k)) { set(k, it) }
    }
    plan
        .list("legs")
        .filterNot { it.flag("past") }
        .forEachIndexed { i, l ->
            Text(
                when {
                    l.text("from") == "origin" -> "去程"
                    l.text("to") == "returnTo" -> "返程"
                    else -> "转场 " + (i + 1)
                }
            )
            Choices(
                listOf("步行", "公交"),
                data.text("mode$i", if (l.text("mode") == "TRANSIT") "公交" else "步行"),
            ) {
                set("mode$i", it)
            }
            Field("含等待及缓冲的总分钟", data.text("m$i")) { set("m$i", it) }
            if (data.text("mode$i", if (l.text("mode") == "TRANSIT") "公交" else "步行") == "公交") {
                Field("其中步行分钟", data.text("w$i")) { set("w$i", it) }
                Field("全员车费（元）", data.text("f$i")) { set("f$i", it) }
            }
        }
    Toggle("已核对地点、时段、费用、班次与入场条件", confirmed) { confirmed = it }
    MainAction("按核实结果重算", confirmed && enabled) {
        try {
            val costs =
                plan
                    .list("stops")
                    .filterNot { it.flag("skipped") || it.flag("completed") }
                    .associate {
                        val k = it.text("stopKey")
                        k to fen(data.text(k))
                    }
            val legs =
                plan
                    .list("legs")
                    .filterNot { it.flag("past") }
                    .mapIndexed { i, l ->
                        val transit =
                            data.text("mode$i", if (l.text("mode") == "TRANSIT") "公交" else "步行") ==
                                "公交"
                        json(
                            "mode" to if (transit) "TRANSIT" else "WALK",
                            "minutes" to data.text("m$i").toInt(),
                            "walk" to data.text("w$i", "0").toInt(),
                            "fareFen" to fen(data.text("f$i", "0")),
                        )
                    }
            val locations =
                plan
                    .list("stops")
                    .map { it.text("stopKey") }
                    .filter { data.text("n$it").isNotBlank() }
                    .associateWith {
                        json("name" to data.text("n$it"), "address" to data.text("a$it"))
                    }
            vm.change(
                "verify",
                json(
                    "locations" to locations,
                    "planId" to plan.text("planId"),
                    "confirmed" to true,
                    "costs" to costs,
                    "legs" to legs,
                ),
            )
        } catch (_: Exception) {
            vm.message("请填完核实金额及交通分钟")
        }
    }
}
