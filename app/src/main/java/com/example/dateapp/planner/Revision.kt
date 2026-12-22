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

@Composable
fun Discover(vm: PlannerViewModel, p: Page) {
    val wishes by vm.wishes.collectAsState()
    var title by rememberSaveable { mutableStateOf("") }
    val area = p.draft.text("area", "江汉路")
    Panel {
        Title("本机心愿")
        Caption("只在你加入规划并提交后上传。")
        Field("添加一个想法", title) { title = it }
        SmallAction("加入心愿", title.isNotBlank()) {
            vm.wish(title)
            title = ""
        }
        for (w in wishes) {
            Text(w.title)
            Row {
                SmallAction("用于本次") {
                    vm.draft(p.draft.deepCopy().apply { addProperty("note", w.title) })
                    vm.tab(0)
                }
                SmallAction("删除") { vm.removeWish(w) }
            }
        }
    }
    Choices(districts, area) { vm.draft(p.draft.deepCopy().apply { addProperty("area", it) }) }
    Caption("佳期编辑库 · 片区灵感，开放时间及门店待核实")
    val ctx = LocalContext.current
    for (item in p.discovery.filter { it.text("area") == area }) {
        Panel {
            Title(item.text("name"))
            Caption(
                item.text("type") +
                    "  /  " +
                    (if (item.flag("indoor")) "室内" else "户外") +
                    "  /  建议 " +
                    item.text("minutes") +
                    " 分钟"
            )
            Text(item.text("idea"))
            FlowRow {
                SmallAction("收藏") { vm.wish(item.text("name")) }
                for (k in listOf("must", "exclude")) SmallAction(
                    if (k == "must") "设为必去" else "排除"
                ) {
                    vm.draft(
                        p.draft.deepCopy().apply {
                            addProperty(k, item.text("id"))
                            addProperty(k + "Name", item.text("name"))
                        }
                    )
                    vm.tab(0)
                }
                SmallAction("看灵感") { openVenue(ctx, item.text("name"), true) }
            }
        }
    }
}
