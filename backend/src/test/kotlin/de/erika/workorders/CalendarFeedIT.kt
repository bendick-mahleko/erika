package de.erika.workorders

import de.erika.support.ApiIntegrationTest
import de.erika.support.Phones
import org.junit.jupiter.api.Test
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** MARA Release 1.1: each user's read-only iCal feed of their work orders. */
class CalendarFeedIT : ApiIntegrationTest() {
    private val phones by lazy { Phones(this) }

    private fun key() = "Idempotency-Key" to UUID.randomUUID().toString()

    /** Fetches a feed URL as a calendar app does: no cookies, against the test server. */
    private fun fetch(url: String): HttpResponse<String> {
        val path = URI.create(url).path
        return HttpClient
            .newHttpClient()
            .send(HttpRequest.newBuilder(URI.create("http://localhost:$port$path")).build(), HttpResponse.BodyHandlers.ofString())
    }

    @Test
    fun `the feed shows the user's planned work orders only, a new URL replaces the old, and it can be switched off`() {
        val owner = client()
        val user = accounts.enrolled("calendar", owner)
        val tech = phones.technician(owner, "calendar-tech")
        val customer =
            owner
                .post(
                    "/api/v1/customers",
                    mapOf(
                        "name" to "Familie Winter",
                        "street" to "Am Hang 4",
                        "postalCode" to "01067",
                        "city" to "Dresden",
                        "countryCode" to "DE",
                        "vatTreatment" to "DOMESTIC",
                    ),
                    key(),
                ).tree
                .path("id")
                .asString()
        val start =
            OffsetDateTime
                .now(ZoneOffset.UTC)
                .plusDays(2)
                .withHour(8)
                .withMinute(0)
                .withSecond(0)
                .withNano(0)

        fun order(
            title: String,
            assignees: List<String>,
        ) = owner.post(
            "/api/v1/work-orders",
            mapOf(
                "customerId" to customer,
                "title" to title,
                "assigneeIds" to assignees,
                "plannedFrom" to start.toString(),
                "plannedTo" to start.plusHours(2).toString(),
            ),
            key(),
        )
        assertEquals(201, order("Heizung warten; Keller, Raum 2", listOf(user.userId.toString())).status)
        assertEquals(201, order("Auftrag des Technikers", listOf(tech.userId.toString())).status)

        assertEquals(
            false,
            owner
                .get("/api/v1/calendar-feed")
                .tree
                .path("active")
                .asBoolean(),
        )
        val renewed = owner.put("/api/v1/calendar-feed", null)
        assertEquals(200, renewed.status, renewed.toString())
        val url = renewed.tree.path("url").asString()
        assertTrue(url.contains("/api/v1/public/calendar/"), url)

        val ics = fetch(url)
        assertEquals(200, ics.statusCode())
        assertTrue(
            ics
                .headers()
                .firstValue("Content-Type")
                .get()
                .startsWith("text/calendar"),
        )
        val body = ics.body()
        assertTrue(body.startsWith("BEGIN:VCALENDAR\r\n") && body.trimEnd().endsWith("END:VCALENDAR"))
        assertTrue("SUMMARY:Heizung warten\\; Keller\\, Raum 2" in body, body)
        assertTrue("LOCATION:Am Hang 4\\, 01067 Dresden" in body, body)
        assertTrue(
            "DTSTART:${start.format(
                java.time.format.DateTimeFormatter
                    .ofPattern("yyyyMMdd'T'HHmmss'Z'"),
            )}" in body,
            body,
        )
        assertTrue("Auftrag des Technikers" !in body, "only the user's own work orders")
        assertTrue(
            owner
                .get("/api/v1/calendar-feed")
                .tree
                .path("lastUsedAt")
                .isString,
        )

        val newUrl =
            owner
                .put("/api/v1/calendar-feed", null)
                .tree
                .path("url")
                .asString()
        assertEquals(404, fetch(url).statusCode(), "the old URL stops working")
        assertEquals(200, fetch(newUrl).statusCode())
        assertEquals(204, owner.send("DELETE", "/api/v1/calendar-feed", null).status)
        assertEquals(404, fetch(newUrl).statusCode())
        assertEquals(404, fetch("http://x/api/v1/public/calendar/" + "a".repeat(43)).statusCode())

        // The technician gets the feed through the app.
        val (phone, _) = phones.signIn(tech)
        val techUrl = phone.send("PUT", "/api/v1/mobile/calendar-feed", null)
        assertEquals(200, techUrl.status, techUrl.toString())
        val techFeed = fetch(techUrl.tree.path("url").asString()).body()
        assertTrue("Auftrag des Technikers" in techFeed && "Heizung warten" !in techFeed, techFeed)

        // Leaving the workspace switches the feed off.
        val memberId =
            owner
                .get("/api/v1/members")
                .tree
                .path("items")
                .values()
                .single { it.path("email").asString() == tech.email }
                .path("id")
                .asString()
        assertTrue(owner.send("DELETE", "/api/v1/members/$memberId", null).status in 200..204)
        assertEquals(404, fetch(techUrl.tree.path("url").asString()).statusCode(), "a removed member's feed is gone")

        val (_, advisor) = accounts.invited(owner, "ADVISOR", "calendar-advisor")
        assertEquals(403, advisor.put("/api/v1/calendar-feed", null).status)
    }
}
