package com.example.dateapp.planner

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.dateapp.BuildConfig
import com.example.dateapp.data.local.WishItem

internal val rose: Color
    @Composable get() = if (isSystemInDarkTheme()) Color(0xFFFFB4C0) else Color(0xFFAA304B)
internal val blush: Color
    @Composable get() = if (isSystemInDarkTheme()) Color(0xFF482637) else Color(0xFFFCE9E5)
internal val ink: Color
    @Composable get() = MaterialTheme.colorScheme.onBackground
internal val muted: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val paper: Color
    @Composable get() = if (isSystemInDarkTheme()) Color(0xFF171D2D) else Color.White
internal val cardShape = RoundedCornerShape(20.dp)

@Composable
internal fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(paper, cardShape).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
internal fun Caption(text: String) {
    Text(text, color = muted, fontSize = 13.sp, lineHeight = 20.sp)
}

@Composable
internal fun Heading(text: String) {
    Text(text, color = ink, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 25.sp)
}

@Composable
internal fun Action(title: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick,
        Modifier.fillMaxWidth().heightIn(min = 52.dp),
        enabled = enabled,
        shape = RoundedCornerShape(16.dp),
        colors =
            ButtonDefaults.buttonColors(
                containerColor = Color(0xFFAC324E),
                contentColor = Color.White,
            ),
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(10.dp))
        Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(18.dp))
    }
}

@Composable
internal fun SmallAction(
    title: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    TextButton(
        action,
        enabled = enabled,
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        colors =
            ButtonDefaults.textButtonColors(
                containerColor = if (selected) blush else Color.Transparent,
                contentColor = rose,
            ),
    ) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun Confirm(
    title: String,
    text: String,
    yes: String,
    dismiss: () -> Unit,
    action: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(text) },
        containerColor = paper,
        confirmButton = {
            SmallAction(yes, true) {
                dismiss()
                action()
            }
        },
        dismissButton = { SmallAction("取消", action = dismiss) },
    )
}

@Composable
private fun Navigation(state: PlannerState, vm: PlannerViewModel, wish: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.page != Page.PLAN)
            IconButton(onClick = vm::back) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "返回", tint = ink)
            }
        else {
            Icon(
                Icons.Rounded.Favorite,
                null,
                Modifier.padding(start = 7.dp, end = 6.dp).size(23.dp),
                tint = rose,
            )
        }
        Text(
            when (state.page) {
                Page.PLAN -> "佳期"
                Page.DETAIL -> "约会行程"
                Page.SERVICE -> "服务与隐私"
                Page.HISTORY -> "我的行程"
                Page.INVITE -> "双人邀请"
            },
            fontWeight = FontWeight.ExtraBold,
            color = ink,
            fontSize = 20.sp,
            modifier = Modifier.weight(1f),
        )
        if (state.page == Page.PLAN) NavItem(Icons.Rounded.BookmarkBorder, "心愿池", wish)
        if (state.page == Page.PLAN || state.page == Page.DETAIL)
            NavItem(Icons.Rounded.History, "行程", vm::history)
        if (state.page != Page.SERVICE && state.page != Page.INVITE)
            IconButton(onClick = vm::settings) {
                Icon(Icons.Rounded.Tune, "服务设置", tint = ink, modifier = Modifier.size(21.dp))
            }
    }
}

@Composable
private fun NavItem(icon: ImageVector, title: String, action: () -> Unit) {
    Row(
        Modifier.clip(cardShape)
            .clickable(onClick = action)
            .heightIn(min = 48.dp)
            .padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = ink)
        Text(title, color = ink, fontSize = 14.sp)
    }
}

@Composable
fun PlannerScreen(vm: PlannerViewModel, wishes: List<WishItem>, wish: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(state.page != Page.PLAN) { vm.back() }
    val bg = MaterialTheme.colorScheme.background
    Column(
        Modifier.fillMaxSize().background(bg).safeDrawingPadding().imePadding(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
            Navigation(state, vm, wish)
            if (state.error != null || state.info != null) {
                Row(
                    Modifier.padding(horizontal = 12.dp)
                        .fillMaxWidth()
                        .background(blush, cardShape)
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        state.error ?: state.info.orEmpty(),
                        color = ink,
                        fontSize = 14.sp,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.retry) SmallAction("重试", action = vm::retry)
                    else if (state.error != null && state.caps == null)
                        SmallAction("设置", action = vm::settings)
                    IconButton(onClick = { vm.message(null) }) {
                        Icon(Icons.Rounded.Close, "关闭提示", tint = ink)
                    }
                }
            }
            if (state.pending)
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = rose, trackColor = blush)
            key(state.page, state.outing?.id) {
                val scroll = rememberScrollState()
                val focus = LocalFocusManager.current
                Column(
                    Modifier.weight(1f)
                        .verticalScroll(scroll)
                        .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    when (state.page) {
                        Page.PLAN -> PlanForm(state, vm, wishes)
                        Page.HISTORY -> History(state, vm)
                        Page.DETAIL -> state.outing?.let { Details(state, it, vm) }
                        Page.SERVICE -> ServiceSettings(state, vm)
                        Page.INVITE ->
                            state.invitation?.let { Ticket(it.asPlan(), null, vm, false) }
                    }
                }
                if (state.page == Page.PLAN) {
                    Column(
                        Modifier.fillMaxWidth()
                            .background(paper)
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Action(
                            if (state.pending) (if (state.caps == null) "正在连接，首次唤醒约需一分钟…" else "正在提交…")
                            else if (state.caps == null) "连接佳期服务" else "为我们安排这一天",
                            !state.pending,
                        ) {
                            focus.clearFocus()
                            if (state.caps == null) vm.settings() else vm.create()
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun Hero(area: String, subtitle: String) {
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 126.dp)
            .clip(cardShape)
            .background(Brush.horizontalGradient(listOf(Color(0xFFFFEADB), Color(0xFFFFC7B2))))
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            fun pt(x: Float, y: Float) = Offset(w * x, h * y)
            val dark = Color(0xFF493552)
            drawCircle(Color(0xFFFFF3C6), h * .266f, pt(.795f, .37f))
            listOf(.57f, .615f, .665f, .73f, .785f, .83f, .9f, .96f).forEachIndexed { i, x ->
                val y = listOf(.53f, .43f, .51f, .58f, .55f, .50f, .44f, .52f)[i]
                drawRect(Color(0xFFC4747E), pt(x, y), Size(w * .052f, h * (.72f - y)))
            }
            drawLine(dark, pt(.913f, .19f), pt(.913f, .53f), 3.dp.toPx())
            drawCircle(dark, 5.dp.toPx(), pt(.913f, .35f))
            drawRect(Color(0xFFD97E82), pt(.48f, .71f), Size(w * .52f, h * .32f))
            for (i in 0..7) {
                val x = .49f + i * .073f
                drawLine(dark, pt(x, .605f), pt(x + .036f, .68f), 1.6.dp.toPx())
                drawLine(dark, pt(x + .036f, .68f), pt(x + .073f, .605f), 1.6.dp.toPx())
            }
            for (y in listOf(.6f, .68f)) drawLine(dark, pt(.49f, y), pt(1f, y), 3.dp.toPx())
            for (x in listOf(.63f, .82f, .99f)) drawLine(
                dark,
                pt(x, .69f),
                pt(x, .78f),
                8.dp.toPx(),
            )
            for (i in 0..4) {
                val x = .8f - .012f * i
                val y = .74f + i * .06f
                drawLine(Color(0xFFFFD3A5), pt(x - .048f, y), pt(x + .038f, y), 2.dp.toPx())
            }
            drawLine(dark, pt(.62f, .89f), pt(.715f, .89f), 4.dp.toPx(), StrokeCap.Round)
            drawLine(Color(0xFFFFF4DC), pt(.65f, .86f), pt(.69f, .86f), 5.dp.toPx())
            drawRect(
                Brush.horizontalGradient(
                    0f to Color(0xFFFFEADB),
                    .50f to Color(0xFFFFE2D0),
                    .72f to Color.Transparent,
                )
            )
        }
        Column(Modifier.align(Alignment.CenterStart).padding(18.dp).fillMaxWidth(.64f)) {
            Text(
                "武汉  /  $area",
                color = Color(0xFF933F50),
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "下一站，和你。",
                fontSize = 23.sp,
                fontWeight = FontWeight.ExtraBold,
                lineHeight = 30.sp,
                color = Color(0xFF302A47),
            )
            Text(subtitle, fontSize = 13.sp, color = Color(0xFF664858))
        }
    }
}

@Composable
private fun ServiceSettings(state: PlannerState, vm: PlannerViewModel) {
    var input by rememberSaveable {
        mutableStateOf(state.origin?.toString() ?: BuildConfig.PLANNER_URL)
    }
    val base = serviceUrl(input, BuildConfig.DEBUG)
    Panel {
        Heading("佳期服务")
        Caption(if (state.caps != null) "上次连接成功 · 行程只存于所连接的服务" else "请填写你信任的佳期服务地址")
        OutlinedTextField(
            input,
            { input = it },
            Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("服务地址") },
            placeholder = { Text("https://…") },
            isError = base == null && input.isNotBlank(),
            shape = RoundedCornerShape(14.dp),
        )
        val builtIn = serviceUrl(BuildConfig.PLANNER_URL, BuildConfig.DEBUG)
        if (builtIn != null && builtIn.isHttps && base != builtIn) {
            SmallAction("使用内置服务 · " + builtIn.host) { input = builtIn.toString() }
        }
        if (BuildConfig.DEBUG) {
            Caption("本机调试需先运行佳期后端。模拟器可用 10.0.2.2，USB 真机需要设置 adb reverse。")
            Row {
                SmallAction("模拟器地址") { input = "http://10.0.2.2:8080/" }
                SmallAction("USB 调试") { input = "http://127.0.0.1:8080/" }
            }
        }
        Caption("请使用 HTTPS 根地址。切换服务将清空当前草稿，切回原地址可找回有效期内的行程。")
        Action("保存并连接", base != null) { base?.let(vm::connect) }
    }
    Panel {
        Heading("你的数据")
        Caption("每个服务使用独立的匿名会话。行程保留 30 天，卸载或清除应用数据后无法找回。请在卸载前从我的行程中删除不想保留的记录。")
        Caption("每次提交会将填写的内容发给佳期服务。选用模型后，心愿和候选路线会交给模型服务。选用联网后，地点和时间可用于天气、高德与网页查询。")
        Caption("本机心愿不会自动上传。规划不需要定位权限。分享仅包含日期、地点、时间和花费估算。")
    }
}
