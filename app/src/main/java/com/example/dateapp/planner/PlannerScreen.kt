package com.example.dateapp.planner

import android.content.*
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.*

val rose = Color(0xFF963B4A)
val ink = Color(0xFF332D30)
val blush = Color(0xFFFBE9E6)
val cardShape = RoundedCornerShape(22.dp)

@Composable
fun Caption(s: String) {
    Text(s, color = Color(0xFF6B6061), fontSize = 14.sp, lineHeight = 21.sp)
}

@Composable
fun Title(s: String) {
    Text(s, fontSize = 21.sp, fontWeight = FontWeight.Bold, color = ink)
}

@Composable
fun SmallAction(s: String, enabled: Boolean = true, click: () -> Unit) {
    TextButton(onClick = click, enabled = enabled) { Text(s) }
}

@Composable
fun MainAction(s: String, enabled: Boolean = true, click: () -> Unit) {
    Button(
        onClick = click,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = RoundedCornerShape(16.dp),
    ) {
        Text(s, fontSize = 16.sp)
    }
}

@Composable
fun Confirm(title: String, body: String, ok: String, dismiss: () -> Unit, yes: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(
                onClick = {
                    dismiss()
                    yes()
                }
            ) {
                Text(ok)
            }
        },
        dismissButton = { SmallAction("返回", true, dismiss) },
    )
}

@Composable
fun Danger(label: String, body: String, yes: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    SmallAction(label) { asking = true }
    if (asking) Confirm(label, body, "确认", { asking = false }, yes)
}

@Composable
fun Panel(tint: Color = Color.White, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(tint, cardShape).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
fun Field(
    label: String,
    v: String,
    mod: Modifier = Modifier.fillMaxWidth(),
    onValue: (String) -> Unit,
) {
    OutlinedTextField(
        v,
        onValue,
        mod,
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp),
    )
}

@Composable
fun Toggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { change(!checked) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked, change)
    }
}

@Composable
fun Choices(labels: List<String>, value: String, pick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        labels.forEach { label -> FilterChip(label == value, { pick(label) }, { Text(label) }) }
    }
}

@Composable
fun PlannerScreen(vm: PlannerViewModel) {
    val page by vm.ui.collectAsStateWithLifecycle()
    val tabs = listOf("首页", "发现", "行程", "我的")
    val icons =
        listOf(
            Icons.Outlined.Home,
            Icons.Outlined.Explore,
            Icons.Outlined.DateRange,
            Icons.Outlined.Person,
        )
    val o = page.detail
    BackHandler(enabled = page.tab != 0) { vm.tab(0) }
    MaterialTheme(
        colorScheme =
            lightColorScheme(
                primary = rose,
                onPrimary = Color.White,
                secondaryContainer = blush,
                onSecondaryContainer = rose,
                background = Color(0xFFFAF6F1),
                onBackground = ink,
                surface = Color.White,
            )
    ) {
        Scaffold(
            bottomBar = {
                NavigationBar(containerColor = Color.White) {
                    tabs.forEachIndexed { i, t ->
                        NavigationBarItem(
                            page.tab == i,
                            { vm.tab(i) },
                            { Icon(icons[i], null) },
                            label = { Text(t) },
                        )
                    }
                }
            }
        ) { padding ->
            Column(Modifier.padding(padding).imePadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (page.tab == 0) "佳期" else tabs[page.tab],
                        Modifier.weight(1f),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(if (page.offline) "离线" else "武汉", color = rose)
                    IconButton(onClick = vm::resume, enabled = !page.busy) {
                        Icon(Icons.Outlined.Refresh, "刷新")
                    }
                }
                if (page.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = rose)
                if (page.message.isNotBlank())
                    Text(
                        page.message,
                        Modifier.fillMaxWidth()
                            .background(blush)
                            .clickable { vm.message("") }
                            .padding(12.dp),
                        color = rose,
                    )
                if (page.pending > 0)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("  ${page.pending} 条记录待同步")
                        Danger("放弃待传", "将清空本设备当前账号的全部待传事件。") { vm.forgetPending() }
                    }
                key(page.tab, o.text("id"), page.config.text("ownerId")) {
                    val scroll = rememberScrollState()
                    LaunchedEffect(
                        page.proposals.firstOrNull()?.text("planId"),
                        o.text("activePlanId"),
                    ) {
                        if (page.tab == 2) scroll.scrollTo(0)
                    }
                    Column(
                        Modifier.fillMaxSize()
                            .verticalScroll(scroll)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        when (page.tab) {
                            0 -> {
                                if (
                                    o.text("state") in listOf("PLANNED", "IN_PROGRESS") ||
                                        o.child("job").text("state") in
                                            listOf(
                                                "QUEUED",
                                                "RUNNING",
                                                "WAITING_INPUT",
                                                "SUCCEEDED",
                                            ) && o.text("state") == "DRAFT"
                                ) {
                                    Panel(blush) {
                                        val s = o.nextStop()
                                        Title(
                                            s?.let {
                                                if (o.arrived(it.text("stopKey")))
                                                    hh(it.text("latestLeave")) +
                                                        " 前离开 " +
                                                        it.text("name")
                                                else "下一站 · " + it.text("name")
                                            } ?: "继续上次规划"
                                        )
                                        if (o.flag("needsAttention")) Text("安排需要重新核对", color = rose)
                                        Caption(
                                            o.child("brief").text("departAt").take(10) +
                                                "   " +
                                                o.child("brief").text("area")
                                        )
                                        MainAction("查看行程") { vm.tab(2) }
                                    }
                                }
                                PlanForm(vm, page)
                            }
                            1 -> Discover(vm, page)
                            2 -> Itinerary(vm, page)
                            3 -> Profile(vm, page)
                        }
                        Spacer(Modifier.height(30.dp))
                    }
                }
            }
        }
    }
}

@Composable
fun Profile(vm: PlannerViewModel, p: Page) {
    var email by rememberSaveable { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var bind by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val export =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json")
        ) {
            it?.let(vm::export)
        }
    val permission =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            vm.alerts(it)
        }
    Panel {
        Title(p.config.text("email", "游客模式"))
        Caption("游客凭证只在本机保存。退出或丢失后无法找回。个人账号可通过邮箱恢复。")
        if (p.config.flag("mail")) {
            Field("邮箱", email) { email = it }
            SmallAction("发送验证码") { vm.account("auth/challenges", json("email" to email)) }
            if (p.challenge.isNotEmpty()) {
                Field("验证码", code) { code = it }
                Toggle("将本机游客行程导入账号", bind) { bind = it }
                MainAction("登录或重新验证") {
                    vm.account(
                        "auth/verify",
                        json("challengeId" to p.challenge, "code" to code, "bindGuest" to bind),
                    )
                }
            }
        } else Caption("当前服务未开通邮件登录")
        Danger("退出当前设备", "本机会清除账号缓存和未上传事件。游客退出后不能找回。") { vm.account("session") }
    }
    Panel {
        Title("行程提醒")
        Toggle("本机通知", p.notify) {
            if (it && android.os.Build.VERSION.SDK_INT >= 33)
                permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            else vm.alerts(it)
        }
        Caption("依赖系统后台调度，可能延迟。离线时按上次同步的计划提醒。")
        Title("授权与偏好")
        val consent = p.config.child("consents")
        for ((k, v) in
            mapOf(
                "memory" to "使用个人偏好",
                "backgroundReview" to "允许后台复核",
                "map" to "允许地图查询",
                "weather" to "允许天气查询",
                "web" to "允许网页检索",
                "model" to "允许模型选择查询工具",
            )) {
            Toggle(
                v,
                if (consent.has(k)) consent.flag(k) else k !in listOf("memory", "backgroundReview"),
            ) {
                vm.account("me/consents", json(k to it), "PUT")
            }
        }
        Caption("联网还需每次规划单独勾选。撤销将中止计算。")
        if (consent.flag("memory")) {
            Caption("常用规划条件 · 只在本次授权且未填写时使用")
            fun rememberSetting(tag: String, value: String) {
                vm.account("me/preferences/$tag", json("content" to value), "PUT")
            }
            var limit by remember { mutableStateOf("") }
            var walking by remember { mutableStateOf("") }
            Field("常用总预算（整元）", limit) { limit = it.filter(Char::isDigit).take(7) }
            limit.toIntOrNull()?.let { amount ->
                SmallAction("记住总预算") { rememberSetting("defaultBudget", "总预算" + amount + "元") }
            }
            Field("常用单段步行上限（分钟）", walking) { walking = it.filter(Char::isDigit).take(3) }
            walking.toIntOrNull()?.takeIf { it <= 720 }?.let { minutes ->
                SmallAction("记住步行上限") { rememberSetting("defaultWalk", "单段步行上限" + minutes + "分钟") }
            }
            Choices(listOf("只步行", "步行和公交"), "") { rememberSetting("defaultModes", it) }
            SmallAction("记住只选室内") { rememberSetting("defaultIndoor", "只选室内") }
            Choices((1..6).map { "安排" + it + "站" }, "") { rememberSetting("defaultCount", it) }
            Caption("喜欢的活动")
            Choices(listOf("咖啡", "书店", "美食", "散步", "拍照", "看展"), "") {
                val tag = listOf("咖啡", "书店", "美食", "散步", "拍照", "看展").indexOf(it)
                vm.account("me/preferences/activity$tag", json("content" to it), "PUT")
            }
            Caption("尽量避开（本次明确要求优先）")
            Choices(listOf("咖啡", "书店", "美食", "散步", "拍照", "看展"), "") {
                val tag = listOf("咖啡", "书店", "美食", "散步", "拍照", "看展").indexOf(it)
                vm.account("me/preferences/activity$tag", json("content" to "尽量避开$it"), "PUT")
            }
            if (p.config.flag("semanticMemory")) {
                var preference by remember { mutableStateOf("") }
                Caption("可以用自己的话保存一项喜欢的活动，服务端本地匹配上面六类。不会自动记住行程备注。")
                Field("例如，我爱拿着相机记录风景", preference) { preference = it.take(120) }
                if (preference.isNotBlank())
                    SmallAction("保存我的偏好") {
                        vm.account(
                            "me/preferences/" + uid(),
                            json("content" to preference.trim()),
                            "PUT",
                        )
                        preference = ""
                    }
            }
            Caption("关闭记忆会清除语义索引，已保存的偏好可逐条删除。")
        }
        p.preferences.forEach {
            SmallAction("删除偏好 · " + it.text("content")) {
                vm.account("me/preferences/" + it.text("tag"), method = "DELETE")
            }
        }
    }
    Panel {
        Title("数据管理")
        SmallAction("导出云端个人数据") { export.launch("佳期个人数据.json") }
        Danger("导入旧版历史", "仅导入原凭证下的旧记录，作为未核实的活动参考。") {
            vm.account("legacy/import", json("confirm" to true))
        }
        Danger("注销并删除账号", "将删除云端行程及记忆。个人账号须在最近五分钟内验证邮箱。本地心愿单独保留。") { vm.account("me") }
    }
}
