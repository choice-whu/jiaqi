package com.example.dateapp.planner

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import com.example.dateapp.data.local.WishItem
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun ChoiceLine(title: String, value: String, icon: ImageVector, click: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = click)
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, null, tint = rose, modifier = Modifier.size(20.dp))
        Text(title, color = muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Text(value, color = ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = muted)
    }
}

@Composable
internal fun SelectLine(
    title: String,
    value: String,
    icon: ImageVector,
    values: List<String>,
    empty: String = "都可以",
    set: (String) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    ChoiceLine(title, value.ifBlank { empty }, icon) { open = true }
    if (open)
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            containerColor = paper,
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    values.forEach { item ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(role = Role.RadioButton) {
                                    set(item)
                                    open = false
                                }
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                item.ifBlank { empty },
                                Modifier.weight(1f),
                                color = ink,
                                fontSize = 16.sp,
                            )
                            if (item == value) Icon(Icons.Rounded.Check, null, tint = rose)
                        }
                    }
                }
            },
            confirmButton = { SmallAction("取消") { open = false } },
        )
}

@Composable
internal fun Option(
    title: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, role = Role.Switch) { onChange(!checked) }
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), fontSize = 14.sp, color = if (enabled) ink else muted)
        Switch(
            checked,
            null,
            enabled = enabled,
            colors = SwitchDefaults.colors(checkedTrackColor = rose, checkedThumbColor = paper),
        )
    }
}

@Composable
private fun DateAndTime(b: Brief, set: (Brief) -> Unit) {
    val context = LocalContext.current
    val day = LocalDate.parse(b.date)
    fun selectTime(start: Boolean) {
        val time = if (start) b.start else b.end
        TimePickerDialog(
                context,
                { _, hour, min ->
                    val value = hour * 60 + min
                    if (start)
                        set(
                            b.copy(
                                start = value,
                                end = minOf(1320, value + (b.end - b.start).coerceIn(60, 360)),
                            )
                        )
                    else set(b.copy(end = value))
                },
                time / 60,
                time % 60,
                true,
            )
            .show()
    }
    ChoiceLine("哪一天", dayLabel(b.date), Icons.Rounded.CalendarMonth) {
        val now = LocalDate.now(china)
        val zone = ZoneId.systemDefault()
        DatePickerDialog(
                context,
                { _, year, month, d ->
                    set(b.copy(date = LocalDate.of(year, month + 1, d).toString()))
                },
                day.year,
                day.monthValue - 1,
                day.dayOfMonth,
            )
            .apply {
                datePicker.minDate = now.atStartOfDay(zone).toInstant().toEpochMilli()
                datePicker.maxDate = now.plusDays(14).atStartOfDay(zone).toInstant().toEpochMilli()
            }
            .show()
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for (start in listOf(true, false)) {
            Row(
                Modifier.weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.background)
                    .clickable { selectTime(start) }
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Caption(if (start) "开始" else "结束")
                Text(
                    clock(if (start) b.start else b.end),
                    color = ink,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp,
                )
            }
        }
    }
}

@Composable
private fun Budget(b: Brief, set: (Brief) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    ChoiceLine("双人预算", "¥${b.budget}", Icons.Rounded.AccountBalanceWallet) { editing = true }
    if (editing) {
        var amount by rememberSaveable { mutableStateOf(b.budget.toString()) }
        val number = amount.toIntOrNull()
        AlertDialog(
            onDismissRequest = { editing = false },
            title = { Text("两个人一共花多少？") },
            containerColor = paper,
            text = {
                Column {
                    OutlinedTextField(
                        amount,
                        { value ->
                            if (value.length <= 4 && value.all(Char::isDigit)) amount = value
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        label = { Text("总预算 0–5000 元") },
                        prefix = { Text("¥ ") },
                    )
                    Row {
                        listOf(0, 80, 160, 300).forEach { n ->
                            SmallAction("$n", n == number) { amount = n.toString() }
                        }
                    }
                    Caption("不含往返交通，实际票价和店内消费请提前确认。")
                }
            },
            confirmButton = {
                SmallAction("确定", true, number != null && number in 0..5000) {
                    number?.let { set(b.copy(budget = it)) }
                    editing = false
                }
            },
            dismissButton = { SmallAction("取消") { editing = false } },
        )
    }
}

@Composable
internal fun PlanForm(state: PlannerState, vm: PlannerViewModel, wishes: List<WishItem>) {
    val b = state.draft
    val caps = state.caps
    val set = vm::edit
    var advanced by rememberSaveable { mutableStateOf(false) }
    var pickWish by rememberSaveable { mutableStateOf(false) }
    val options = wishes.filterNot { it.isVisited }.map { it.title }.distinct()
    Hero(b.area, "${dayLabel(b.date)}  ·  双人 ¥${b.budget}")
    Panel {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Heading("想怎样度过这半天？")
            if (options.isNotEmpty()) SmallAction("选心愿") { pickWish = true }
        }
        OutlinedTextField(
            value = b.note,
            onValueChange = { if (it.length <= 240) set(b.copy(note = it)) },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            minLines = 2,
            maxLines = 5,
            placeholder = { Text("想先拍照，再找个安静的地方喝咖啡。", color = muted, fontSize = 15.sp) },
            colors =
                OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = rose,
                    unfocusedBorderColor = muted.copy(alpha = .28f),
                ),
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            SmallAction("江边散步", true) {
                set(
                    b.copy(
                        area = "江汉路",
                        me = "拍照",
                        partner = "散步",
                        note = "在江汉关拍照，然后沿街散步",
                        indoor = false,
                        nearby = false,
                        avoid = "",
                    )
                )
            }
            SmallAction("雨天看展", true) {
                val date = LocalDate.parse(b.date)
                set(
                    b.copy(
                        area = "东湖听涛",
                        me = "看展",
                        partner = "美食",
                        note = "想避雨看展，再一起吃饭",
                        indoor = true,
                        start = 600,
                        end = 810,
                        nearby = false,
                        avoid = "",
                        date =
                            if (
                                date.dayOfWeek.value == 1 &&
                                    date.isBefore(LocalDate.now(china).plusDays(14))
                            )
                                date.plusDays(1).toString()
                            else b.date,
                    )
                )
            }
            SmallAction("安静看书", true) {
                set(
                    b.copy(
                        area = "楚河汉街",
                        me = "书店",
                        partner = "咖啡",
                        note = "看书喝咖啡，少走路",
                        nearby = true,
                        indoor = true,
                        avoid = "",
                    )
                )
            }
        }
    }
    Panel {
        Heading("约会安排")
        Column {
            SelectLine("武汉片区", b.area, Icons.Rounded.Place, districts) { set(b.copy(area = it)) }
            DateAndTime(b, set)
            Budget(b, set)
        }
        Caption("北京时间 · 1–6 小时 · 第一站开始，不含往返")
        b.validation()?.let { Text(it, color = rose, fontSize = 13.sp) }
    }
    Panel {
        Heading("两个人的偏好")
        Column {
            val choices = listOf("") + interests
            SelectLine("我想去", b.me, Icons.Rounded.Face, choices) { set(b.copy(me = it)) }
            SelectLine("对方想去", b.partner, Icons.Rounded.FavoriteBorder, choices) {
                set(b.copy(partner = it))
            }
            SelectLine("排除活动", b.avoid, Icons.Rounded.Block, choices, "不排除") {
                set(b.copy(avoid = it))
            }
            Option("只选室内活动", b.indoor) { set(b.copy(indoor = it)) }
            Option("每段步行不超过 12 分钟", b.nearby) { set(b.copy(nearby = it)) }
        }
    }
    Panel {
        ChoiceLine("联网与个性化", if (advanced) "收起" else "展开", Icons.Rounded.AutoAwesome) {
            advanced = !advanced
        }
        Caption(
            when {
                caps == null -> "连接服务后即可规划。"
                b.ai -> "模型辅助筛选 · 时间与预算由程序复核"
                else -> "按关键词和地点库规划 · 费用为估算"
            }
        )
        if (advanced && caps != null) {
            Column {
                val sources =
                    listOfNotNull("天气".takeIf { caps.weather }, "高德".takeIf { caps.map })
                        .joinToString("、")
                Option(
                    "联网查询" + if (sources.isBlank()) "" else " · $sources",
                    b.online,
                    caps.online,
                ) {
                    set(b.copy(online = it, web = b.web && it))
                }
                Option("检索公开网页", b.web, b.online && caps.web) { set(b.copy(web = it)) }
                Option("允许将心愿发给模型", b.ai, caps.model) { set(b.copy(ai = it)) }
                Option("参考以前的行程评价", state.memory, onChange = vm::rememberVotes)
            }
            Caption("灰色选项需要服务端配置对应能力。网页检索还需开启联网。第三方服务只会收到所需的数据。")
        }
    }
    Caption("提交后，服务端保存本次心愿与行程 30 天，随时可以删除。请勿填写敏感信息。")
    if (pickWish)
        AlertDialog(
            onDismissRequest = { pickWish = false },
            title = { Text("从心愿池添加") },
            containerColor = paper,
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Caption("只有选中的心愿会填入表单，提交前可以修改。")
                    options.forEach { title ->
                        SmallAction(title) {
                            set(b.copy(note = (b.note + " " + title).trim().take(240)))
                            pickWish = false
                        }
                    }
                }
            },
            confirmButton = { SmallAction("取消") { pickWish = false } },
        )
}
