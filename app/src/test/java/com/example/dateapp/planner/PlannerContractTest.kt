package com.example.dateapp.planner

import java.time.*
import org.junit.Assert.*
import org.junit.Test

class PlannerContractTest {
    @Test
    fun currencyAndTime() {
        val d = LocalDate.of(2027, 1, 8)
        assertEquals("2027-01-09", dayHint("周六去拍照", d))
        assertEquals("2027-01-09", dayHint("明天", d))
        val b =
            makeRequest(
                    json(
                        "budget" to "300",
                        "round" to true,
                        "origin" to "江汉关",
                        "returnTo" to "江汉路",
                    ),
                    true,
                    d,
                )
                .child("brief")
        assertEquals(30000L, b.child("budget").num("amountFen"))
        assertEquals("2027-01-09T15:00+08:00", b.text("departAt"))
        assertEquals("ROUND_TRIP", b.text("scope"))
        assertFalse(b.has("ownerId"))
        assertTrue(runCatching { fen("0.001") }.isFailure)
    }

    @Test
    fun unknownAndZero() {
        val missing = makeRequest(Json(), true).child("brief").child("budget")
        assertFalse(missing.has("amountFen"))
        val zero = makeRequest(json("budget" to "0"), true).child("brief").child("budget")
        assertEquals("0", zero.text("amountFen"))
        val unlimited = makeRequest(json("unlimited" to true), true).child("brief").child("budget")
        assertTrue(unlimited.flag("unlimited"))
        assertFalse(unlimited.has("amountFen"))
    }

    @Test
    fun origins() {
        assertNull(serviceUrl("http://example.org", true))
        assertNull(serviceUrl("http://10.0.2.2:8080", false))
        assertNotNull(serviceUrl("http://10.0.2.2:8080", true))
        assertNull(serviceUrl("https://example.org/path", false))
    }

    @Test
    fun execution() {
        val o =
            json(
                "active" to json("stops" to listOf(json("stopKey" to "a"), json("stopKey" to "b"))),
                "events" to listOf(json("stopKey" to "a", "action" to "SKIPPED")),
            )
        assertEquals("b", o.nextStop()?.text("stopKey"))
    }
}
