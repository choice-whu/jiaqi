package com.example.dateapp.planner

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.dateapp.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Isolated debug API and a disposable emulator. */
@RunWith(AndroidJUnit4::class)
class NativePlannerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun find(s: String, partial: Boolean = false): SemanticsNodeInteraction {
        val list = ui.onAllNodesWithText(s, substring = partial)
        ui.waitUntil(30000) { list.fetchSemanticsNodes().isNotEmpty() }
        return list.onFirst()
    }

    private fun tap(s: String) {
        val vm = androidx.lifecycle.ViewModelProvider(ui.activity)[PlannerViewModel::class.java]
        ui.waitUntil(15000) { !vm.ui.value.busy }
        val node = find(s)
        ui.waitUntil(15000) { runCatching { node.assertIsEnabled() }.isSuccess }
        node.performScrollTo().performClick()
    }

    @Test
    fun cannotCreateWithoutProvidersAndCanManageDefaults() {
        val vm = androidx.lifecycle.ViewModelProvider(ui.activity)[PlannerViewModel::class.java]
        ui.waitUntil(30000) { vm.ui.value.config.has("ownerId") && !vm.ui.value.busy }
        org.junit.Assume.assumeTrue(!vm.ui.value.config.child("providers").flag("web"))
        find("服务未配置", true).performScrollTo().assertIsDisplayed()
        find("生成行程").assertIsNotEnabled()
        find("我的").performClick()
        if (!vm.ui.value.config.child("consents").flag("memory")) tap("使用个人偏好")
        find("常用总预算", true).performScrollTo().performTextReplacement("280")
        tap("记住总预算")
        find("删除偏好 · 总预算280元")
        find("首页").performClick()
        tap("更多条件 · 站数、交通、预约与联网")
        tap("使用我的偏好")
        find("使用常用条件 · 总预算280元", true).performScrollTo().assertIsDisplayed()
        find("我的").performClick()
        tap("删除偏好 · 总预算280元")
        ui.waitUntil(10000) { !vm.ui.value.busy && vm.ui.value.preferences.none { it.text("tag") == "defaultBudget" } }
        tap("使用个人偏好")
        ui.waitUntil(10000) { !vm.ui.value.config.child("consents").flag("memory") }
    }

    @Test
    fun guestDraftVerifyAdoptReopenAndDelete() {
        org.junit.Assume.assumeTrue(
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("liveProviders") == "true"
        )
        val clock = java.time.LocalTime.now(china)
        val today = clock.hour in 8..18
        find("总预算", true)
        if (today) {
            val vm = androidx.lifecycle.ViewModelProvider(ui.activity)[PlannerViewModel::class.java]
            ui.waitUntil(30000) { vm.ui.value.config.has("ownerId") && !vm.ui.value.busy }
            ui.runOnIdle {
                vm.draft(
                    json(
                        "day" to java.time.LocalDate.now(china).toString(),
                        "start" to clock.plusMinutes(8).toString().take(5),
                        "end" to "21:55",
                    )
                )
            }
        }
        find("总预算", true).performTextReplacement("300")
        val ownerVm = androidx.lifecycle.ViewModelProvider(ui.activity)[PlannerViewModel::class.java]
        ui.runOnIdle {
            ownerVm.draft(ownerVm.ui.value.draft.deepCopy().apply {
                for (key in listOf("map","model","web")) addProperty(key,true)
            })
        }
        tap("生成行程")
        find("本人核实")
        val planner =
            androidx.lifecycle.ViewModelProvider(ui.activity)[PlannerViewModel::class.java]
        val stops = planner.ui.value.proposals.first().list("stops")
        org.junit.Assert.assertEquals(2, stops.size)
        for (stop in stops) find(stop.text("name") + "（元）")
            .performScrollTo()
            .performTextReplacement("0")
        find("含等待及缓冲的总分钟").performScrollTo().performTextReplacement("10")
        tap("已核对地点、时段、费用、班次与入场条件")
        tap("按核实结果重算")
        tap("采纳这个版本")
        find("执行版本", true)
        ui.activityRule.scenario.recreate()
        find("开始出行")
        if (today) {
            tap("开始出行")
            repeat(2) {
                tap("已到达")
                find("本站实付总额（元）").performScrollTo().performTextReplacement("0")
                tap("记账或更正")
                tap("已离开")
            }
            tap("完成行程")
            tap("4 分")
            find("已保存本次评价")
        }
        tap("删除记录")
        find("确认").performClick()
        find("还没有行程", true)
    }

    @Test
    fun liveOfficialResearch() {
        org.junit.Assume.assumeTrue(
            androidx.test.platform.app.InstrumentationRegistry.getArguments()
                .getString("liveAgent") == "true"
        )
        val vm = androidx.lifecycle.ViewModelProvider(ui.activity)[PlannerViewModel::class.java]
        ui.waitUntil(30000) { vm.ui.value.config.has("ownerId") && !vm.ui.value.busy }
        val providers = vm.ui.value.config.child("providers")
        org.junit.Assert.assertTrue(providers.flag("model") && providers.flag("web"))
        ui.runOnIdle {
            vm.draft(
                json(
                    "area" to "东湖听涛",
                    "note" to "想去湖北美术馆看展，核实营业及预约",
                    "start" to "10:00",
                    "end" to "17:00",
                    "budget" to "300",
                    "count" to "1",
                    "web" to true,
                    "model" to true,
                    "map" to true,
                )
            )
        }
        tap("生成行程")
        ui.waitUntil(58000) { vm.ui.value.proposals.isNotEmpty() }
        val result = vm.ui.value.detail.child("job").child("result")
        org.junit.Assert.assertTrue(result.list("trace").any { it.text("actor") == "MODEL" })
        org.junit.Assert.assertTrue(result.child("evidence").list("d4").isNotEmpty())
        if (
            result.child("evidence").list("d4").any {
                it.text("field") == "closureNotice" && it.flag("value") && it.flag("selected")
            }
        ) {
            find("查看闭馆公告", true)
            org.junit.Assert.assertTrue(
                vm.ui.value.proposals.none { p ->
                    p.list("stops").any { it.text("stopKey") == "d4" }
                }
            )
        }
        tap("查看时间轴和依据")
        find("模型选择", true).performScrollTo().assertIsDisplayed()
        tap("删除记录")
        find("确认").performClick()
        find("还没有行程", true)
    }

    @Test
    fun liveMapSearchAndMemory() {
        org.junit.Assume.assumeTrue(
            androidx.test.platform.app.InstrumentationRegistry.getArguments()
                .getString("liveProviders") == "true"
        )
        val vm = androidx.lifecycle.ViewModelProvider(ui.activity)[PlannerViewModel::class.java]
        ui.waitUntil(30000) { vm.ui.value.config.has("ownerId") && !vm.ui.value.busy }
        find("我的").performClick()
        if (!vm.ui.value.config.child("consents").flag("memory")) tap("使用个人偏好")
        val interest = "我爱拿着相机记录风景"
        find("例如，我爱拿着相机记录风景").performScrollTo().performTextReplacement(interest)
        tap("保存我的偏好")
        find("删除偏好 · $interest")
        find("首页").performClick()
        val day =
            java.time.LocalDate.now(china).plusDays(1).let {
                if (it.dayOfWeek == java.time.DayOfWeek.MONDAY) it.plusDays(1) else it
            }
        ui.runOnIdle {
            vm.draft(
                json(
                    "day" to day.toString(),
                    "area" to "东湖听涛",
                    "must" to "d3",
                    "mustName" to "湖北省博物馆",
                    "note" to "湖北省博物馆看展，查营业时间，附近喝咖啡",
                    "activity" to "咖啡",
                    "start" to "10:00",
                    "end" to "18:00",
                    "walk" to "60",
                    "budget" to "500",
                    "count" to "2",
                    "web" to true,
                    "model" to true,
                    "memory" to true,
                    "weather" to true,
                    "map" to true,
                )
            )
        }
        tap("生成行程")
        ui.waitUntil(58000) { vm.ui.value.proposals.isNotEmpty() }
        val result = vm.ui.value.detail.child("job").child("result")
        org.junit.Assert.assertTrue(
            result.list("tools").any {
                it.text("provider") == "BRAVE" &&
                    it.text("resultCount", "0").toInt() > 0
            }
        )
        org.junit.Assert.assertTrue(
            vm.ui.value.proposals.any { p ->
                p.list("legs").any { leg ->
                    leg.num("seconds") > 0 &&
                        leg.flag("verified") && !leg.flag("walkEstimated") && leg.text("source").contains("高德")
                } &&
                    p.list("stops").all { !it.flag("estimated") } &&
                    p.list("memoryMatches").any {
                        it.text("type") == "拍照" && it.text("retrieval") == "BGE"
                    }
            }
        )
        find("语义匹配", true).performScrollTo().assertIsDisplayed()
        // The top proposal is expanded by default. Exercise both transitions.
        tap("收起详情")
        tap("查看时间轴和依据")
        find("高德步行", true).performScrollTo().assertIsDisplayed()
        tap("删除记录")
        find("确认").performClick()
        find("还没有行程", true)
        find("我的").performClick()
        tap("删除偏好 · $interest")
        ui.waitUntil(10000) {
            !vm.ui.value.busy && vm.ui.value.preferences.none { it.text("content") == interest }
        }
        tap("使用个人偏好")
        ui.waitUntil(10000) { !vm.ui.value.config.child("consents").flag("memory") }
    }

    @Test
    fun localWish() {
        val vm = androidx.lifecycle.ViewModelProvider(ui.activity)[PlannerViewModel::class.java]
        ui.waitUntil(15000) { vm.ui.value.config.has("ownerId") && !vm.ui.value.busy }
        find("发现").performClick()
        find("添加一个想法").performTextReplacement("散步测试")
        tap("加入心愿")
        find("散步测试")
        tap("删除")
    }
}
