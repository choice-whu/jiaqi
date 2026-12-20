package com.example.dateapp.planner

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import kotlinx.coroutines.*

internal fun copyText(ctx: Context, text: String) {
    val clipboard = ctx.getSystemService(ClipboardManager::class.java)
    clipboard.setPrimaryClip(ClipData.newPlainText("佳期", text))
    Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
}

private fun shareText(ctx: Context, text: String) {
    runCatching {
            val intent =
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            ctx.startActivity(Intent.createChooser(intent, "分享行程"))
        }
        .onFailure { Toast.makeText(ctx, "暂时无法分享，请重试", Toast.LENGTH_SHORT).show() }
}

@Composable
internal fun History(state: PlannerState, vm: PlannerViewModel) {
    var confirm by remember { mutableStateOf(false) }
    var openInvite by rememberSaveable { mutableStateOf(false) }
    if (state.origin == null) {
        Action("连接佳期服务", onClick = vm::settings)
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Caption("最近 30 天 · 最多 40 条")
        Spacer(Modifier.weight(1f))
        SmallAction("查看邀请", true) { openInvite = true }
        IconButton(onClick = vm::history, enabled = !state.pending) {
            Icon(Icons.Rounded.Refresh, "刷新", tint = ink)
        }
    }
    if (state.history.isEmpty() && !state.pending && state.error == null)
        Panel {
            Heading("还没有约会行程")
            Caption("每次修改都会保留一份新方案，方便回到最初的安排。")
            Action("开始第一次规划") { vm.home(Brief()) }
        }
    state.history.forEach { j ->
        Column(
            Modifier.fillMaxWidth()
                .clip(cardShape)
                .background(paper)
                .clickable(enabled = !state.pending) { vm.open(j.id) }
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Heading(j.brief.area)
                Spacer(Modifier.weight(1f))
                Text(dayLabel(j.brief.date), color = rose, fontSize = 14.sp)
                Icon(Icons.Rounded.ChevronRight, null, tint = rose)
            }
            if (!j.plan?.stops.isNullOrEmpty())
                Text(j.plan!!.stops.joinToString(" → ") { it.name }, color = ink, fontSize = 15.sp)
            Caption("${clock(j.brief.start)}  ·  ${j.status}" + if (j.shared) " · 已邀请" else "")
        }
    }
    if (state.history.isNotEmpty()) SmallAction("清空全部行程") { confirm = true }
    if (confirm)
        Confirm("清空所有行程？", "这会删除当前服务下的行程、心愿记录和评价，并让邀请失效。本机心愿池不会被删除。", "确认清空", { confirm = false }) {
            vm.remove(null)
        }
    if (openInvite) {
        var invitation by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { openInvite = false },
            containerColor = paper,
            title = { Text("朋友的约会邀请") },
            text = {
                OutlinedTextField(
                    invitation,
                    { invitation = it.take(1024) },
                    label = { Text("粘贴佳期邀请链接") },
                    maxLines = 4,
                )
            },
            confirmButton = {
                SmallAction("查看邀请", true, invitation.isNotBlank()) {
                    openInvite = false
                    vm.resolve(invitation)
                }
            },
            dismissButton = { SmallAction("取消") { openInvite = false } },
        )
    }
}

@Composable
internal fun Details(state: PlannerState, job: Outing, vm: PlannerViewModel) {
    val plan = job.plan
    var remove by remember { mutableStateOf(false) }
    if (job.running) {
        Hero(job.brief.area, dayLabel(job.brief.date))
        Panel {
            Heading(job.status)
            Caption("可以先离开，在我的行程里查看进度。")
            if (!state.pending) Action("刷新进度") { vm.open(job.id) }
            SmallAction("查看所有行程", action = vm::history)
        }
    } else if (plan == null || plan.stops.isEmpty()) {
        Panel {
            Heading(if (plan == null) "规划暂时中断" else "这次需要调整一下")
            Text(plan?.tip ?: "没有成功生成行程，请检查条件或稍后重试。", color = ink)
            Caption(
                "${job.brief.area} · ${dayLabel(job.brief.date)} · ${clock(job.brief.start)}–${clock(job.brief.end)} · ¥${job.brief.budget}"
            )
            plan?.alternatives.orEmpty().forEach { alt ->
                SmallAction(alt.label(job.brief), true, !state.pending) {
                    vm.create(alt.applyTo(job.brief), change = alt.label(job.brief))
                }
            }
            if (plan == null) Action("再试一次", !state.pending) { vm.create(job.brief) }
            SmallAction("调整条件", enabled = !state.pending) { vm.home(job.brief) }
            SmallAction("查看原有行程", action = vm::history)
        }
    } else {
        Ticket(plan, job, vm, state.pending)
        Replan(job, plan, state, vm)
        Panel {
            Heading("安排依据")
            plan.checks.forEach { Caption("·  $it") }
            if (plan.links.isNotEmpty()) {
                val context = LocalContext.current
                Heading("公开网页参考")
                Caption("点标题复制来源链接。营业和预约状态请另行确认。")
                plan.links.forEach { source ->
                    Text(
                        source.title + " · " + source.url.toUri().host,
                        modifier =
                            Modifier.fillMaxWidth()
                                .clickable { copyText(context, source.url) }
                                .padding(vertical = 8.dp),
                        color = rose,
                        fontSize = 14.sp,
                    )
                }
            }
        }
        Sharing(state, job, plan, vm)
        Panel {
            Heading("下次还想这样安排吗？")
            Row {
                SmallAction("喜欢", job.reaction == 1, !state.pending) { vm.vote(1) }
                SmallAction("少推荐", job.reaction == -1, !state.pending) { vm.vote(-1) }
                SmallAction("重新编辑", enabled = !state.pending) { vm.home(job.brief) }
            }
        }
    }
    SmallAction(if (job.running) "取消本次规划" else "删除行程", enabled = job.running || !state.pending) {
        remove = true
    }
    if (remove)
        Confirm("删除本次行程？", "关联邀请也会失效，其他版本仍然保留。", "删除", { remove = false }) { vm.remove(job.id) }
}

@Composable
internal fun Ticket(plan: Plan, job: Outing?, vm: PlannerViewModel, busy: Boolean) {
    val ctx = LocalContext.current
    var replace by remember { mutableStateOf<Stop?>(null) }
    Hero(plan.area, dayLabel(plan.date) + " · " + plan.stops.size + " 站")
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Heading("${clock(plan.stops.first().start)} — ${clock(plan.stops.last().end)}")
            Spacer(Modifier.weight(1f))
            Text("双人约 ¥${plan.cost}", color = rose, fontWeight = FontWeight.Bold)
        }
        RouteMap(plan)
        if (job != null)
            Caption(
                "预算 ¥${plan.budget}  ·  预计余量 ¥${plan.budget-plan.cost}  ·  已复核 ${plan.rounds} 轮"
            )
        plan.stops.forEachIndexed { i, stop ->
            if (i > 0) {
                HorizontalDivider(color = blush)
                Caption(
                    "↓  " + (if (stop.measured) "高德步行" else "预计步行") + " ${stop.walk} 分钟，另留 10 分钟"
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${clock(stop.start)} — ${clock(stop.end)}",
                    color = rose,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                Caption((if (stop.indoor) "室内" else "户外") + " · 约 ¥${stop.cost}")
            }
            Heading(stop.name)
            Text(stop.idea, color = ink, fontSize = 15.sp, lineHeight = 23.sp)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                if (job != null) SmallAction("换这一站", true, !busy) { replace = stop }
                SmallAction("高德地图") { openVenue(ctx, stop.name) }
                SmallAction("小红书") { openVenue(ctx, stop.name, true) }
            }
        }
        Caption("按双人估价，往返另计。商圈地点、开放和预约情况请出发前确认。")
    }
    replace?.let { target ->
        Confirm(
            "更换「${target.name}」？",
            "保留其他站点和相对顺序，重新计算时间与费用。原行程仍可查看。",
            "重新规划",
            { replace = null },
        ) {
            vm.create(job!!.brief, target.id, "换掉 ${target.name}")
        }
    }
}

@Composable
private fun Replan(job: Outing, plan: Plan, state: PlannerState, vm: PlannerViewModel) {
    var text by rememberSaveable { mutableStateOf("") }
    var preview by remember { mutableStateOf<Revision?>(null) }
    val focus = LocalFocusManager.current
    Panel {
        Heading("和佳期继续调整")
        state.conversation.forEach { Caption("已调整 · $it") }
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            listOf("下雨了", "想少走路", "更省钱", "晚一小时").forEach { option ->
                SmallAction(option, true, !state.pending) {
                    text = option
                    preview = revise(plan, job.brief, text)
                }
            }
        }
        OutlinedTextField(
            text,
            {
                text = it.take(240)
                preview = null
            },
            Modifier.fillMaxWidth(),
            placeholder = { Text("比如，明天 15:00–18:00，预算 100 元", fontSize = 14.sp) },
            maxLines = 4,
            shape = RoundedCornerShape(14.dp),
            trailingIcon = {
                IconButton(
                    onClick = {
                        focus.clearFocus()
                        preview = revise(plan, job.brief, text)
                    },
                    enabled = text.isNotBlank() && !state.pending,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.Send, "理解修改", tint = rose)
                }
            },
        )
        when (val edit = preview) {
            is Revision.Clarify -> Caption(edit.question)
            is Revision.Swap ->
                Action("确认换掉 ${edit.stop.name}", !state.pending) {
                    vm.create(job.brief, edit.stop.id, "换掉 " + edit.stop.name)
                }
            is Revision.Edit -> {
                Text("将调整为 · " + edit.message, color = rose, fontWeight = FontWeight.Bold)
                val problem = edit.brief.validation()
                if (problem == null)
                    Action("按新条件规划", !state.pending) {
                        vm.create(edit.brief, change = edit.message)
                    }
                else {
                    Caption(problem)
                    SmallAction("编辑修改后的条件") { vm.home(edit.brief) }
                }
            }
            null -> Caption("先核对变化，再确认重排。每次调整都会保留原方案。")
        }
    }
}

@Composable
private fun Sharing(state: PlannerState, job: Outing, plan: Plan, vm: PlannerViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    val save =
        rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("text/calendar")
        ) { uri ->
            if (uri != null)
                scope.launch {
                    val success =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                    requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt"))
                                        .use { it.write(plan.calendar(job.id).toByteArray()) }
                                }
                                .isSuccess
                        }
                    Toast.makeText(
                            ctx,
                            if (success) "日历文件已保存" else "未能保存，请重新选择位置",
                            Toast.LENGTH_SHORT,
                        )
                        .show()
                }
        }
    Panel {
        Heading("发给一起出发的人")
        Caption("链接最多 7 天有效，仅展示日期、行程和预计花费。重新生成会让旧邀请立即失效。")
        if (state.origin?.host in localHosts) Caption("当前连接本机服务，外部设备无法访问本机链接。建议直接分享文字。")
        if (state.link == null) {
            Action(if (job.shared) "重新生成邀请" else "生成邀请链接", !state.pending) {
                if (job.shared) creating = true else vm.share()
            }
        } else {
            Action("分享邀请", !state.pending) { shareText(ctx, state.link) }
            SmallAction("复制邀请链接") { copyText(ctx, state.link) }
        }
        if (creating) Confirm("替换现有邀请？", "旧链接将立即失效。", "重新生成", { creating = false }) { vm.share() }
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            if (job.shared) SmallAction("撤销邀请", enabled = !state.pending) { vm.revoke() }
            SmallAction("分享文字") { shareText(ctx, plan.summary()) }
            SmallAction("导出日历") {
                runCatching { save.launch("佳期-${plan.date}.ics") }
                    .onFailure { vm.message("未找到可用的文件管理器") }
            }
        }
    }
}
