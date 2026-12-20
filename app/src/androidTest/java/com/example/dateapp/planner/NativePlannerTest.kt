package com.example.dateapp.planner

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.dateapp.MainActivity
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run on a clean emulator against a disposable Jiaqi backend only. */
@RunWith(AndroidJUnit4::class)
class NativePlannerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun find(text: String, partial: Boolean = false): SemanticsNodeInteraction {
        val all = ui.onAllNodesWithText(text, substring = partial)
        ui.waitUntil(30000) { all.fetchSemanticsNodes().isNotEmpty() }
        return all.onFirst()
    }

    private fun tap(text: String) {
        find(text).performScrollTo().performClick()
    }

    @Test
    fun reconnectAfterUnreachableLocalService() {
        find("为我们安排这一天")
        ui.onNodeWithContentDescription("服务设置").performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("http://127.0.0.1:1/")
        tap("保存并连接")
        find("暂时连不上佳期", true)
        find("重试").performClick()
        find("重试")
        ui.onNodeWithContentDescription("服务设置").performClick()
        tap("模拟器地址")
        tap("保存并连接")
        find("为我们安排这一天").assertIsEnabled()
    }

    @Test
    fun noSolutionAlternativeAndDelete() {
        find("为我们安排这一天")
        tap("双人预算")
        find("0").performClick()
        find("确定").performClick()
        tap("只选室内活动")
        find("为我们安排这一天").performClick()
        find("这次需要调整一下")
        find("预算调到", true).performScrollTo().performClick()
        find("换这一站")
        tap("删除行程")
        find("删除").performClick()
        find("已删除行程和关联邀请")
    }

    @Test
    fun twoPeoplePlanSwapReviseVoteAndRevoke() {
        find("为我们安排这一天").performClick()
        find("约会行程")
        find("换这一站")
        tap("换这一站")
        find("重新规划").performClick()
        find("已调整 · 换掉", true)
        find("和佳期继续调整")
        ui.onAllNodes(hasSetTextAction())
            .onFirst()
            .performScrollTo()
            .performTextInput("下雨了，预算改成 150 元")
        ui.onNodeWithContentDescription("理解修改").performClick()
        find("将调整为 · 双人 ¥150 · 只选室内")
        tap("按新条件规划")
        find("预算 ¥150", true)
        ui.onAllNodesWithText("户外", substring = true).assertCountEquals(0)
        tap("喜欢")
        find("已记录", true)
        tap("生成邀请链接")
        find("复制邀请链接")
        tap("撤销邀请")
        find("邀请已撤销")
        ui.activityRule.scenario.recreate()
        find("约会行程")
        find("行程").performClick()
        find("我的行程")
        find("江汉路")
        ui.waitUntil(15000) { ui.onAllNodesWithText("江汉路").fetchSemanticsNodes().size >= 3 }
    }
}
