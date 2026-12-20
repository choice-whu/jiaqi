package com.example.dateapp.planner

import com.google.gson.Gson
import java.time.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class PlannerContractTest {
    private val today = LocalDate.of(2027, 1, 10)
    private val now = today.atTime(12, 0).atZone(china)
    private val draft = Brief(date = "2027-01-11")
    private val spots =
        listOf(
            Stop("j1", "江汉关大楼外景", "拍照", false, 0, 840, 865, 0, false, "第一站"),
            Stop("j3", "咖啡馆", "咖啡", true, 55, 885, 930, 10, true, "第二站"),
        )
    private val result =
        Plan("江汉路", draft.date, 55, 160, spots, emptyList(), "", emptyList(), 1, null, null)

    @Test
    fun releaseAllowsOnlyHttpsServiceOrigins() {
        listOf(
                "http://127.0.0.1:8080",
                "http://example.com",
                "https://user:pass@site.cn/",
                "javascript:alert(1)",
                "https://site.cn/a",
                "https://site.cn/?key=x",
                "https://site.cn/#key",
            )
            .forEach { assertNull(serviceUrl(it, false)) }
        assertNotNull(serviceUrl("https://service.example", false))
        assertNotNull(serviceUrl("http://10.0.2.2:8080", true))
        assertNull(serviceUrl("http://10.0.2.20:8080", true))
    }

    @Test
    fun invitationCannotSwitchHostOrPort() {
        val base = "https://server.example/".toHttpUrl()
        val token = "G".repeat(43)
        assertEquals(token, inviteKey("https://server.example/#invite/$token", base))
        assertNull(inviteKey("https://server.example:8080/#invite/$token", base))
        assertNull(inviteKey("https://server.example.attacker.net/#invite/$token", base))
        assertNull(inviteKey("https://server.example/#invite/short", base))
    }

    @Test
    fun budgetAndTimeLimitsMatchServer() {
        assertNull(draft.copy(budget = 0).validation(now))
        assertNull(draft.copy(budget = 5000, end = draft.start + 360).validation(now))
        assertNotNull(draft.copy(budget = 5001).validation(now))
        assertNotNull(draft.copy(end = draft.start + 59).validation(now))
        assertNotNull(draft.copy(date = "2027-01-10", start = 600).validation(now))
        assertNotNull(draft.copy(date = "2027-01-25").validation(now))
        assertNotNull(draft.copy(note = "甲".repeat(241)).validation(now))
    }

    @Test
    fun compoundRevisionPreservesUnmentionedConstraints() {
        val update =
            revise(result, draft, "后天 15:00 到 18:00，预算改成 100 元，下雨了，少走路", today) as Revision.Edit
        assertEquals(
            draft.copy(
                date = "2027-01-12",
                start = 900,
                end = 1080,
                budget = 100,
                indoor = true,
                nearby = true,
            ),
            update.brief,
        )
        assertEquals(160, draft.budget)
    }

    @Test
    fun swapAndClarifyInsteadOfGuessing() {
        assertEquals(spots.last(), (revise(result, draft, "换第二站") as Revision.Swap).stop)
        listOf("换第三站", "改一下", "换第一站再改到光谷", "25:68", "不去书店也不去咖啡馆").forEach {
            assertTrue(it, revise(result, draft, it) is Revision.Clarify)
        }
    }

    @Test
    fun toolConsentDoesNotEscalate() {
        val requested = draft.copy(web = true, online = true, ai = true)
        assertEquals(draft, requested.authorized(Capabilities()))
        assertFalse(draft.copy(web = true).authorized(Capabilities(web = true)).web)
        assertFalse(draft.authorized(Capabilities(true, true, true, true)).ai)
    }

    @Test
    fun requestHasExactApiFieldsAndKeepsIdOnRetry() {
        val original = CreatePlan(draft, true, "old", "j1")
        val encoded = Gson().toJson(original)
        val decoded = Gson().fromJson(encoded, CreatePlan::class.java)
        assertEquals(original, decoded)
        assertEquals(
            setOf("brief", "memory", "id", "parent", "replace"),
            Gson().toJsonTree(original).asJsonObject.keySet(),
        )
        assertNotEquals(original.id, CreatePlan(draft, true).id)
    }

    @Test
    fun calendarIsUtcAndRejectsInjectedProperties() {
        val special =
            result.copy(
                stops = listOf(spots.first().copy(name = "门口，".repeat(24) + "\r\nATTENDEE:example"))
            )
        val data = special.calendar("uuid", Instant.EPOCH)
        assertTrue(data.contains("DTSTART:20270111T060000Z"))
        assertTrue(data.contains("DTEND:20270111T062500Z"))
        assertFalse(data.contains("\r\nATTENDEE"))
        assertTrue(data.split("\r\n").all { it.toByteArray().size <= 75 })
        assertFalse(result.summary().contains("160"))
    }

    @Test
    fun oldServerAndGuestPayloadHaveNoMapRequirement() {
        val job = Outing("a", "done", draft, result, false, 0, null)
        assertEquals(job, Gson().fromJson(Gson().toJson(job), Outing::class.java))
        val invitation = SharedPlan(result.area, result.date, result.cost, spots).asPlan()
        assertNull(invitation.positions)
        assertEquals(result.cost, invitation.budget)
    }
}
